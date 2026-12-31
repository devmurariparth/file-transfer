package com.filetransfer.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.URI

data class ParsedQrPayload(
    val code: String,
    val directEndpoint: String? = null,
    val serverUrl: String? = null,
    val serverlessRtcPayload: String? = null
)

object QrCodeHelper {

    fun buildPayload(code: String, endpointHint: String?, serverUrl: String): String {
        val cleanCode = code.filter { it.isDigit() }.take(6)
        val ep = endpointHint?.trim().orEmpty()
        val srv = serverUrl.trim()
        return "FTQR|1|$cleanCode|$ep|$srv"
    }

    /**
     * Validates that a QR endpoint/server URL is strictly safe (never javascript:, file:, content:,
     * or arbitrary plaintext HTTP to public hosts). Allows:
     * - wss:// / https:// public or LAN hosts
     * - ws:// / http:// ONLY on private RFC-1918 LAN IPv4 addresses or localhost
     */
    fun isValidEndpointUrl(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 256) return false
        return try {
            val normalized = if (!trimmed.contains("://")) "ws://$trimmed" else trimmed
            val uri = URI(normalized)
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
            when (scheme) {
                "wss", "https" -> true
                "ws", "http" -> isPrivateLanHost(host)
                else -> false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isPrivateLanHost(host: String): Boolean {
        if (host == "localhost" || host == "127.0.0.1" || host.endsWith(".local")) return true
        val parts = host.split(".")
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (listOf(a, b, c, d).any { it !in 0..255 }) return false
        return (a == 192 && b == 168) || a == 10 || (a == 172 && b in 16..31)
    }

    fun parsePayload(raw: String?): ParsedQrPayload? {
        if (raw.isNullOrBlank()) return null
        val text = raw.trim()
        if (text.length > 16_384) return null

        ServerlessRtcCodec.extractPayloadToken(text)?.let { rtcToken ->
            val decoded = try { ServerlessRtcCodec.decodeToken(rtcToken) } catch (_: Throwable) { null }
            val safeCode = decoded?.code?.filter { it.isDigit() }?.take(6)
            if (safeCode != null && safeCode.length == 6) {
                return ParsedQrPayload(
                    code = safeCode,
                    serverlessRtcPayload = rtcToken
                )
            }
            return null
        }

        if (text.startsWith("FTQR|")) {
            val parts = text.split("|")
            val code = parts.getOrNull(2)?.filter { it.isDigit() }.orEmpty()
            if (code.length != 6) return null
            val ep = parts.getOrNull(3)?.trim()?.takeIf { it.isNotEmpty() && isValidEndpointUrl(it) }
            val srv = parts.getOrNull(4)?.trim()?.takeIf { it.isNotEmpty() && isValidEndpointUrl(it) }
            return ParsedQrPayload(code = code, directEndpoint = ep, serverUrl = srv)
        }

        if (text.startsWith("FILETRANSFER:", ignoreCase = true)) {
            val code = text.substringAfter(":").filter { it.isDigit() }
            return if (code.length == 6) ParsedQrPayload(code = code) else null
        }

        // Support web URL share links like https://host/?code=123456 or http://192.168.x.x:38450/?code=123456
        val codeParam = Regex("[?&]code=(\\d{6})(?:&|$)").find(text)?.groupValues?.getOrNull(1)
        if (codeParam != null) {
            val urlBase = text.substringBefore("?").trimEnd('/')
            val srv = if (isValidEndpointUrl(urlBase)) urlBase else null
            return ParsedQrPayload(code = codeParam, serverUrl = srv)
        }

        // Bare 6-digit pairing code
        val digits = text.filter { it.isDigit() }
        if (digits.length == 6 && text == digits) {
            return ParsedQrPayload(code = digits)
        }
        return null
    }

    fun generateQrBitmap(content: String, sizePx: Int = 512): ImageBitmap? {
        return try {
            val hints = mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 1
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            val dark = 0xFF111827.toInt()
            val light = 0xFFFFFFFF.toInt()
            for (y in 0 until h) {
                val rowOffset = y * w
                for (x in 0 until w) {
                    pixels[rowOffset + x] = if (matrix.get(x, y)) dark else light
                }
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
            bmp.asImageBitmap()
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Crash-safe YUV luminance decoder handling arbitrary OEM rowStride and pixelStride
     * (OnePlus/Samsung/Xiaomi Camera2 HALs) with full bounds and OOM protection.
     */
    fun decodeFromYuvPlane(
        yData: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width,
        pixelStride: Int = 1
    ): String? {
        if (width <= 0 || height <= 0 || yData.isEmpty() || rowStride <= 0 || pixelStride <= 0) {
            return null
        }
        return try {
            val tightY = if (rowStride == width && pixelStride == 1 && yData.size >= width * height) {
                yData
            } else {
                val out = ByteArray(width * height)
                var dstIdx = 0
                for (row in 0 until height) {
                    val rowStart = row * rowStride
                    if (rowStart >= yData.size) break
                    if (pixelStride == 1) {
                        val copyLen = minOf(width, yData.size - rowStart)
                        if (copyLen > 0) System.arraycopy(yData, rowStart, out, dstIdx, copyLen)
                    } else {
                        for (col in 0 until width) {
                            val srcIdx = rowStart + col * pixelStride
                            if (srcIdx >= yData.size) break
                            out[dstIdx + col] = yData[srcIdx]
                        }
                    }
                    dstIdx += width
                }
                out
            }

            val source = PlanarYUVLuminanceSource(
                tightY, width, height, 0, 0, width, height, false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val reader = MultiFormatReader().apply {
                setHints(
                    mapOf(
                        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                        DecodeHintType.TRY_HARDER to true
                    )
                )
            }
            reader.decode(bitmap)?.text
        } catch (_: Throwable) {
            null
        }
    }

    fun decodeFromImageUri(context: Context, uri: Uri): String? {
        var bmp: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > 1024) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample.coerceAtLeast(1)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return null
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            val binary = BinaryBitmap(HybridBinarizer(source))
            val reader = MultiFormatReader().apply {
                setHints(
                    mapOf(
                        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                        DecodeHintType.TRY_HARDER to true
                    )
                )
            }
            reader.decode(binary)?.text
        } catch (_: Throwable) {
            null
        } finally {
            try { bmp?.recycle() } catch (_: Throwable) {}
        }
    }
}
