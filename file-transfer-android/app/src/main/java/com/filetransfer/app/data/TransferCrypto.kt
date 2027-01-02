package com.filetransfer.app.data

import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End Encryption (ECDH P-256 + HKDF-SHA256 + AES-256-GCM) for peer transfers.
 * Ensures files, filenames, and transfer control frames remain confidential and tamper-proof
 * across both local Wi-Fi/Hotspot sockets and remote relay servers.
 */
class PeerE2eeSession(private val roomCode: String) {
    private val keyPair: KeyPair
    private val localNonceB64: String
    private val localPubB64: String

    @Volatile
    private var aesKey: SecretKey? = null

    @Volatile
    private var sendPrefix: ByteArray? = null

    @Volatile
    private var recvPrefix: ByteArray? = null

    @Volatile
    var safetyCode: String? = null
        private set

    private val binarySendSeq = AtomicLong(1L)
    private val controlSendSeq = AtomicLong(1L)
    private val binaryRecvLock = Any()
    private val controlRecvLock = Any()
    @Volatile
    private var lastBinaryRecvSeq: Long = 0L
    @Volatile
    private var lastControlRecvSeq: Long = 0L
    private val threadCipher = ThreadLocal.withInitial {
        Cipher.getInstance("AES/GCM/NoPadding")
    }

    init {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        keyPair = gen.generateKeyPair()
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        localNonceB64 = Base64.getEncoder().encodeToString(nonce)
        localPubB64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)
    }

    val isEstablished: Boolean
        get() = aesKey != null && sendPrefix != null && recvPrefix != null

    fun createHelloPayload(): Pair<String, String> = localPubB64 to localNonceB64

    @Synchronized
    fun establishWithPeer(peerPubB64: String, peerNonceB64: String): String {
        val peerPubBytes = Base64.getDecoder().decode(peerPubB64)
        val kf = KeyFactory.getInstance("EC")
        val peerPubKey = kf.generatePublic(X509EncodedKeySpec(peerPubBytes))

        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(keyPair.private)
        ka.doPhase(peerPubKey, true)
        val sharedSecret = ka.generateSecret()

        val localTag = "$localNonceB64:$localPubB64"
        val peerTag = "$peerNonceB64:$peerPubB64"
        val localIsFirst = localTag <= peerTag
        val ordered = if (localIsFirst) listOf(localTag, peerTag) else listOf(peerTag, localTag)

        val saltInput = "$roomCode|${ordered[0]}|${ordered[1]}".toByteArray(Charsets.UTF_8)
        val salt = MessageDigest.getInstance("SHA-256").digest(saltInput)
        val okm = hkdfSha256(
            ikm = sharedSecret,
            salt = salt,
            info = HKDF_INFO.toByteArray(Charsets.UTF_8),
            length = 48
        )

        aesKey = SecretKeySpec(okm.copyOfRange(0, 32), "AES")
        val firstPrefix = okm.copyOfRange(32, 36)
        val secondPrefix = okm.copyOfRange(36, 40)
        if (localIsFirst) {
            sendPrefix = firstPrefix
            recvPrefix = secondPrefix
        } else {
            sendPrefix = secondPrefix
            recvPrefix = firstPrefix
        }

        val sasBytes = okm.copyOfRange(40, 44)
        val hex = sasBytes.joinToString("") { "%02X".format(it) }.take(6)
        val code = "${hex.substring(0, 3)}-${hex.substring(3, 6)}"
        safetyCode = code
        return code
    }

    fun encryptBinaryChunk(plain: ByteArray, offset: Int, length: Int, fileId: String): ByteArray {
        val key = aesKey ?: error("E2EE key not established")
        val prefix = sendPrefix ?: error("E2EE prefix missing")
        val seq = binarySendSeq.getAndIncrement()
        val iv = buildIv(prefix, DOMAIN_BINARY, seq)
        val aad = "$fileId:$seq".toByteArray(Charsets.UTF_8)

        val cipher = threadCipher.get() ?: Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val encLen = cipher.getOutputSize(length)
        val out = ByteArray(HEADER_BYTES + encLen)
        out[0] = MAGIC[0]
        out[1] = MAGIC[1]
        out[2] = MAGIC[2]
        out[3] = MAGIC[3]
        for (i in 0..7) {
            out[4 + i] = ((seq ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        val written = cipher.doFinal(plain, offset, length, out, HEADER_BYTES)
        return if (HEADER_BYTES + written == out.size) out else out.copyOf(HEADER_BYTES + written)
    }

    fun decryptBinaryChunk(frame: ByteArray, fileId: String): ByteArray? {
        if (!isEncryptedFrame(frame)) return null
        val key = aesKey ?: error("E2EE key not established for encrypted frame")
        val prefix = recvPrefix ?: error("E2EE prefix missing")

        var seq = 0L
        for (i in 0..7) {
            seq = (seq shl 8) or (frame[4 + i].toLong() and 0xFFL)
        }

        synchronized(binaryRecvLock) {
            if (seq <= lastBinaryRecvSeq) {
                throw SecurityException("Replayed binary frame sequence $seq rejected")
            }
            val iv = buildIv(prefix, DOMAIN_BINARY, seq)
            val aad = "$fileId:$seq".toByteArray(Charsets.UTF_8)
            val cipher = threadCipher.get() ?: Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            val plain = cipher.doFinal(frame, HEADER_BYTES, frame.size - HEADER_BYTES)
            lastBinaryRecvSeq = seq
            return plain
        }
    }

    fun encryptControlJson(plainJson: String): Pair<Long, String> {
        val key = aesKey ?: error("E2EE key not established")
        val prefix = sendPrefix ?: error("E2EE prefix missing")
        val seq = controlSendSeq.getAndIncrement()
        val iv = buildIv(prefix, DOMAIN_CONTROL, seq)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD("CTRL:$seq".toByteArray(Charsets.UTF_8))
        val ct = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        return seq to Base64.getEncoder().encodeToString(ct)
    }

    fun decryptControlJson(seq: Long, ctB64: String): String {
        val key = aesKey ?: error("E2EE key not established")
        val prefix = recvPrefix ?: error("E2EE prefix missing")
        val ct = Base64.getDecoder().decode(ctB64)

        synchronized(controlRecvLock) {
            if (seq <= lastControlRecvSeq) {
                throw SecurityException("Replayed control frame sequence $seq rejected")
            }
            val iv = buildIv(prefix, DOMAIN_CONTROL, seq)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD("CTRL:$seq".toByteArray(Charsets.UTF_8))
            val plain = cipher.doFinal(ct).toString(Charsets.UTF_8)
            lastControlRecvSeq = seq
            return plain
        }
    }

    companion object {
        private val MAGIC = byteArrayOf('F'.code.toByte(), 'T'.code.toByte(), 'E'.code.toByte(), '1'.code.toByte())
        private const val HEADER_BYTES = 12 // 4 magic + 8 seq
        private const val DOMAIN_BINARY: Byte = 0x01
        private const val DOMAIN_CONTROL: Byte = 0x02
        private const val HKDF_INFO = "FILE_TRANSFER_E2EE_V1"

        fun isEncryptedFrame(bytes: ByteArray): Boolean {
            return bytes.size > HEADER_BYTES + 16 &&
                bytes[0] == MAGIC[0] &&
                bytes[1] == MAGIC[1] &&
                bytes[2] == MAGIC[2] &&
                bytes[3] == MAGIC[3]
        }

        private fun buildIv(prefix4: ByteArray, domain: Byte, seq: Long): ByteArray {
            return ByteArray(12).apply {
                this[0] = prefix4[0]
                this[1] = prefix4[1]
                this[2] = prefix4[2]
                this[3] = prefix4[3]
                this[4] = domain
                // Lower 7 bytes of seq written directly (zero ByteBuffer allocation per chunk!)
                for (i in 0..6) {
                    this[11 - i] = ((seq ushr (i * 8)) and 0xFFL).toByte()
                }
            }
        }

        fun generateTrustTokenHex(): String {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun computeTrustProofHex(trustToken: String, nonce: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(trustToken.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal(nonce.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }

        fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
            val extractMac = Mac.getInstance("HmacSHA256")
            extractMac.init(SecretKeySpec(salt, "HmacSHA256"))
            val prk = extractMac.doFinal(ikm)

            val out = ByteArray(length)
            var t = ByteArray(0)
            var pos = 0
            var counter = 1
            while (pos < length) {
                val expandMac = Mac.getInstance("HmacSHA256")
                expandMac.init(SecretKeySpec(prk, "HmacSHA256"))
                expandMac.update(t)
                expandMac.update(info)
                expandMac.update(counter.toByte())
                t = expandMac.doFinal()
                val copyLen = minOf(t.size, length - pos)
                System.arraycopy(t, 0, out, pos, copyLen)
                pos += copyLen
                counter++
            }
            return out
        }

        fun sha256Hex(digest: MessageDigest): String {
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
