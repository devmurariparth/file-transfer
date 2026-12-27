package com.filetransfer.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import java.security.SecureRandom

enum class AuthProvider(val displayLabel: String) {
    GOOGLE("Google"),
    FACEBOOK("Facebook"),
    APPLE("Apple"),
    DEVICE_LOCK("Encrypted Account"),
    GUEST("Guest")
}

enum class AvatarChoice(
    val id: String,
    val label: String,
    val isBoy: Boolean
) {
    BOY_BEARD("boy_beard", "Boy Style 1", true),
    BOY_TECH("boy_tech", "Boy Style 2", true),
    GIRL_BOB("girl_bob", "Girl Style 1", false),
    GIRL_STAR("girl_star", "Girl Style 2", false);

    companion object {
        fun fromId(raw: String?): AvatarChoice =
            entries.firstOrNull { it.id == raw } ?: BOY_BEARD
    }
}

data class UserAccountProfile(
    val uid: String,
    val displayName: String,
    val email: String,
    val provider: AuthProvider,
    val avatar: AvatarChoice,
    val verifiedBySystem: Boolean = false,
    val cloudSyncEnabled: Boolean = false,
    val pinVerifier: String? = null,
    val savedAtMs: Long = System.currentTimeMillis()
)

data class TransferActivityEntry(
    val id: String,
    val fileName: String,
    val peerName: String,
    val direction: String, // "send" | "receive"
    val fileCount: Int,
    val totalBytes: Long,
    val timestampMs: Long,
    val status: String,
    val accountUid: String
)

data class SavedFriendPeer(
    val id: String,
    val name: String,
    val avatar: AvatarChoice,
    val lastConnectedMs: Long = System.currentTimeMillis()
)

data class DeviceStorageStats(
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long,
    val usedPercent: Int
)

/**
 * Pure Kotlin + org.json serialization helpers (tested on JVM without Android Context) paired
 * with hardware AndroidKeyStore-encrypted SharedPreferences persistence.
 */
object VaultJsonCodec {

    fun encodeProfile(profile: UserAccountProfile): JSONObject = JSONObject().apply {
        put("uid", profile.uid)
        put("displayName", profile.displayName)
        put("email", profile.email)
        put("provider", profile.provider.name)
        put("avatar", profile.avatar.id)
        put("verifiedBySystem", profile.verifiedBySystem)
        put("cloudSyncEnabled", profile.cloudSyncEnabled)
        if (!profile.pinVerifier.isNullOrBlank()) {
            put("pinVerifier", profile.pinVerifier)
        }
        put("savedAtMs", profile.savedAtMs)
    }

    fun decodeProfile(obj: JSONObject): UserAccountProfile = UserAccountProfile(
        uid = obj.optString("uid", UUID.randomUUID().toString()),
        displayName = obj.optString("displayName", "User"),
        email = obj.optString("email", ""),
        provider = AuthProvider.entries.firstOrNull { it.name == obj.optString("provider") }
            ?: AuthProvider.DEVICE_LOCK,
        avatar = AvatarChoice.fromId(obj.optString("avatar")),
        verifiedBySystem = obj.optBoolean("verifiedBySystem", false),
        cloudSyncEnabled = obj.optBoolean("cloudSyncEnabled", false),
        pinVerifier = obj.optString("pinVerifier", "").ifBlank { null },
        savedAtMs = obj.optLong("savedAtMs", System.currentTimeMillis())
    )

    fun hashVaultPin(pin: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val spec = PBEKeySpec(pin.toCharArray(), salt, 60_000, 256)
        val hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        val sB64 = Base64.getEncoder().encodeToString(salt)
        val hB64 = Base64.getEncoder().encodeToString(hash)
        return "pbkdf2:$sB64:$hB64"
    }

    fun verifyVaultPin(pin: String, storedVerifier: String?): Boolean {
        if (storedVerifier.isNullOrBlank()) return true
        val parts = storedVerifier.split(':')
        if (parts.size != 3 || parts[0] != "pbkdf2") return false
        return try {
            val salt = Base64.getDecoder().decode(parts[1])
            val expected = Base64.getDecoder().decode(parts[2])
            val spec = PBEKeySpec(pin.toCharArray(), salt, 60_000, 256)
            val actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            spec.clearPassword()
            MessageDigest.isEqual(expected, actual)
        } catch (_: Exception) {
            false
        }
    }

    fun encodeActivities(items: List<TransferActivityEntry>): JSONArray = JSONArray().apply {
        items.forEach { entry ->
            put(JSONObject().apply {
                put("id", entry.id)
                put("fileName", entry.fileName)
                put("peerName", entry.peerName)
                put("direction", entry.direction)
                put("fileCount", entry.fileCount)
                put("totalBytes", entry.totalBytes)
                put("timestampMs", entry.timestampMs)
                put("status", entry.status)
                put("accountUid", entry.accountUid)
            })
        }
    }

    fun decodeActivities(arr: JSONArray): List<TransferActivityEntry> {
        val list = mutableListOf<TransferActivityEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                TransferActivityEntry(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    fileName = obj.optString("fileName", "Transfer"),
                    peerName = obj.optString("peerName", "Device"),
                    direction = obj.optString("direction", "send"),
                    fileCount = obj.optInt("fileCount", 1),
                    totalBytes = obj.optLong("totalBytes", 0L),
                    timestampMs = obj.optLong("timestampMs", 0L),
                    status = obj.optString("status", "Completed"),
                    accountUid = obj.optString("accountUid", "guest")
                )
            )
        }
        return list
    }

    fun encodeFriends(items: List<SavedFriendPeer>): JSONArray = JSONArray().apply {
        items.forEach { friend ->
            put(JSONObject().apply {
                put("id", friend.id)
                put("name", friend.name)
                put("avatar", friend.avatar.id)
                put("lastConnectedMs", friend.lastConnectedMs)
            })
        }
    }

    fun decodeFriends(arr: JSONArray): List<SavedFriendPeer> {
        val list = mutableListOf<SavedFriendPeer>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                SavedFriendPeer(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    name = obj.optString("name", "Device"),
                    avatar = AvatarChoice.fromId(obj.optString("avatar")),
                    lastConnectedMs = obj.optLong("lastConnectedMs", 0L)
                )
            )
        }
        return list
    }

    fun deterministicAccountUid(provider: AuthProvider, email: String, name: String): String {
        val key = "${provider.name}:${email.trim().lowercase().ifEmpty { name.trim().lowercase() }}"
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
}

private object VaultKeystoreCipher {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "ft_vault_master_key_v1"
    private const val PREFIX = "enc:v1:"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        kg.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun encrypt(plain: String): String? {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = Base64.getEncoder().encodeToString(cipher.iv)
            val ct = Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
            "$PREFIX$iv:$ct"
        } catch (_: Throwable) {
            null
        }
    }

    fun decrypt(stored: String): String? {
        if (stored.startsWith("b64:v0:")) {
            return try {
                Base64.getDecoder().decode(stored.removePrefix("b64:v0:")).toString(Charsets.UTF_8)
            } catch (_: Throwable) {
                null
            }
        }
        if (!stored.startsWith(PREFIX)) return stored // seamless migration of legacy plaintext entry
        return try {
            val parts = stored.removePrefix(PREFIX).split(':')
            if (parts.size != 2) return null
            val iv = Base64.getDecoder().decode(parts[0])
            val ct = Base64.getDecoder().decode(parts[1])
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(ct).toString(Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }
}

class AccountVaultRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_VAULT, Context.MODE_PRIVATE)

    val isHardwareEncrypted: Boolean
        get() = try {
            val probe = VaultKeystoreCipher.encrypt("ok")
            probe != null && VaultKeystoreCipher.decrypt(probe) == "ok"
        } catch (_: Throwable) {
            false
        }

    private fun putEncrypted(key: String, plain: String) {
        val sealed = VaultKeystoreCipher.encrypt(plain)
            ?: ("b64:v0:" + Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8)))
        prefs.edit().putString(key, sealed).apply()
    }

    private fun getDecrypted(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        val plain = VaultKeystoreCipher.decrypt(raw)
        if (plain != null && !raw.startsWith("enc:v1:")) {
            // Re-seal legacy plaintext entry immediately under AndroidKeyStore
            putEncrypted(key, plain)
        }
        return plain
    }

    fun loadActiveProfile(): UserAccountProfile? {
        val raw = getDecrypted(KEY_ACTIVE_PROFILE) ?: return null
        return try {
            VaultJsonCodec.decodeProfile(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    fun saveActiveProfile(profile: UserAccountProfile?) {
        if (profile == null) {
            prefs.edit().remove(KEY_ACTIVE_PROFILE).apply()
        } else {
            putEncrypted(KEY_ACTIVE_PROFILE, VaultJsonCodec.encodeProfile(profile).toString())
        }
    }

    fun loadActivities(accountUid: String?): List<TransferActivityEntry> {
        val raw = getDecrypted(KEY_ACTIVITIES) ?: return emptyList()
        return try {
            val all = VaultJsonCodec.decodeActivities(JSONArray(raw))
            if (accountUid == null) {
                all
            } else {
                all.filter { it.accountUid == accountUid || it.accountUid == "guest" }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun appendActivity(entry: TransferActivityEntry) {
        val current = try {
            val raw = getDecrypted(KEY_ACTIVITIES)
            if (raw != null) VaultJsonCodec.decodeActivities(JSONArray(raw)) else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val updated = (listOf(entry) + current.filterNot { it.id == entry.id }).take(40)
        putEncrypted(KEY_ACTIVITIES, VaultJsonCodec.encodeActivities(updated).toString())
    }

    fun loadFriends(): List<SavedFriendPeer> {
        val raw = getDecrypted(KEY_FRIENDS) ?: return emptyList()
        return try {
            VaultJsonCodec.decodeFriends(JSONArray(raw))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun upsertFriend(peerName: String) {
        val cleaned = peerName.trim().ifEmpty { return }
        val existing = loadFriends().filterNot { it.name.equals(cleaned, ignoreCase = true) }
        val hash = kotlin.math.abs(cleaned.hashCode()) % AvatarChoice.entries.size
        val peer = SavedFriendPeer(
            id = "peer_${hash}_$cleaned",
            name = cleaned,
            avatar = AvatarChoice.entries[hash],
            lastConnectedMs = System.currentTimeMillis()
        )
        val updated = (listOf(peer) + existing).take(12)
        putEncrypted(KEY_FRIENDS, VaultJsonCodec.encodeFriends(updated).toString())
    }

    fun exportVaultBackupToDownloads(
        profile: UserAccountProfile?,
        activities: List<TransferActivityEntry>
    ): String? {
        val json = JSONObject().apply {
            put("app", "FILE TRANSFER")
            put("exportedAtMs", System.currentTimeMillis())
            if (profile != null) put("profile", VaultJsonCodec.encodeProfile(profile))
            put("activities", VaultJsonCodec.encodeActivities(activities))
            put("friends", VaultJsonCodec.encodeFriends(loadFriends()))
        }.toString(2)

        val fileName = "FILE_TRANSFER_Backup_${profile?.provider?.name ?: "LOCAL"}.json"
        val bytes = json.toByteArray(Charsets.UTF_8)

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = appContext.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FILE_TRANSFER")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                "Downloads/FILE_TRANSFER/$fileName"
            } else {
                val dir = File(
                    appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir,
                    "FILE_TRANSFER"
                ).apply { mkdirs() }
                File(dir, fileName).writeBytes(bytes)
                "Downloads/FILE_TRANSFER/$fileName"
            }
        } catch (_: Exception) {
            null
        }
    }

    fun importVaultBackup(uri: Uri): Pair<UserAccountProfile?, List<TransferActivityEntry>> {
        val text = appContext.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: return null to emptyList()
        val root = JSONObject(text)
        val restoredProfile = root.optJSONObject("profile")?.let { VaultJsonCodec.decodeProfile(it) }
        val restoredActivities = root.optJSONArray("activities")?.let { VaultJsonCodec.decodeActivities(it) }
            ?: emptyList()
        if (restoredProfile != null) {
            saveActiveProfile(restoredProfile)
        }
        if (restoredActivities.isNotEmpty()) {
            putEncrypted(KEY_ACTIVITIES, VaultJsonCodec.encodeActivities(restoredActivities).toString())
        }
        root.optJSONArray("friends")?.let { arr ->
            putEncrypted(KEY_FRIENDS, arr.toString())
        }
        return restoredProfile to restoredActivities
    }

    fun clearAllVaultData() {
        prefs.edit().clear().apply()
    }

    fun isAppLockEnabled(): Boolean = prefs.getBoolean(KEY_APP_LOCK, false)

    fun setAppLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_APP_LOCK, enabled).apply()
    }

    companion object {
        private const val PREFS_VAULT = "file_transfer_account_vault"
        private const val KEY_ACTIVE_PROFILE = "active_profile_json"
        private const val KEY_ACTIVITIES = "transfer_activities_json"
        private const val KEY_FRIENDS = "saved_friends_json"
        private const val KEY_APP_LOCK = "security_app_lock_enabled"
    }
}
