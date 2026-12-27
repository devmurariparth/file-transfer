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

    fun parsePayload(raw: String): ParsedQrPayload? {
        val text = raw.trim()
        ServerlessRtcCodec.extractPayloadToken(text)?.let { rtcToken ->
            val decoded = ServerlessRtcCodec.decodeToken(rtcToken)
            return ParsedQrPayload(
                code = decoded?.code ?: "000000",
                serverlessRtcPayload = rtcToken
            )
        }
        if (text.startsWith("FTQR|")) {
            val parts = text.split("|")
            val code = parts.getOrNull(2)?.filter { it.isDigit() }.orEmpty()
            if (code.length != 6) return null
            val ep = parts.getOrNull(3)?.trim()?.ifEmpty { null }
            val srv = parts.getOrNull(4)?.trim()?.ifEmpty { null }
            return ParsedQrPayload(code = code, directEndpoint = ep, serverUrl = srv)
        }
        // Also support web URL share links like https://host/?code=123456
        val codeParam = Regex("[?&]code=(\\d{6})").find(text)?.groupValues?.getOrNull(1)
        if (codeParam != null) {
            val urlBase = text.substringBefore("?").trimEnd('/')
            val srv = if (urlBase.startsWith("http", ignoreCase = true)) urlBase else null
            return ParsedQrPayload(code = codeParam, serverUrl = srv)
        }
        // Or bare 6 digits
        val digits = text.filter { it.isDigit() }
        if (digits.length == 6 && text.trim() == digits) {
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
        } catch (_: Exception) {
            null
        }
    }

    fun decodeFromYuvPlane(
        yData: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width
    ): String? {
        return try {
            val tightY = if (rowStride == width) {
                yData
            } else {
                val out = ByteArray(width * height)
                var srcPos = 0
                var dstPos = 0
                for (row in 0 until height) {
                    val avail = (yData.size - srcPos).coerceAtLeast(0)
                    val copyLen = minOf(width, avail)
                    if (copyLen > 0) System.arraycopy(yData, srcPos, out, dstPos, copyLen)
                    srcPos += rowStride
                    dstPos += width
                }
                out
            }
            val source = PlanarYUVLuminanceSource(
                tightY,
                width,
                height,
                0,
                0,
                width,
                height,
                false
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
            reader.decode(bitmap).text
        } catch (_: Exception) {
            null
        }
    }

    fun decodeFromImageUri(context: Context, uri: Uri): String? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            if (maxDim > 1200) {
                while ((maxDim / sample) > 1200) {
                    sample *= 2
                }
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
            val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            bmp.recycle()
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
            reader.decode(binary).text
        } catch (_: Exception) {
            null
        }
    }
}
