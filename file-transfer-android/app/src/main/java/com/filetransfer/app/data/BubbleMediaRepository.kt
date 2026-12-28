package com.filetransfer.app.data

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.LruCache
import android.util.Size
import java.io.ByteArrayOutputStream

/**
 * Loads real device Photos/Videos/Files via MediaStore and SAF Folders, plus cached <12KB
 * WebP/JPEG thumbnails off the main thread for instant Bubble Share previews.
 */
object BubbleMediaRepository {
    private val thumbDataUrlCache = LruCache<String, String>(96)
    private val thumbBitmapCache = LruCache<String, Bitmap>(64)

    fun loadRecentPhotos(context: Context, limit: Int = 60): List<BubbleMediaItem> {
        if (!DeviceStorageRepository.hasMediaReadPermission(context)) return emptyList()
        val results = mutableListOf<BubbleMediaItem>()

        queryMedia(
            context = context,
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            isVideo = false,
            limit = limit
        ).let { results.addAll(it) }

        queryMedia(
            context = context,
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            isVideo = true,
            limit = (limit / 2).coerceAtLeast(12)
        ).let { results.addAll(it) }

        return results.take(limit)
    }

    fun loadRecentFiles(context: Context, limit: Int = 50): List<BubbleMediaItem> {
        if (!DeviceStorageRepository.hasMediaReadPermission(context)) return emptyList()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) null else {
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?"
        }
        val args = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) null else {
            arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_NONE.toString())
        }
        return queryMedia(context, collection, isVideo = false, limit = limit, category = BubbleMediaCategory.FILES, selection = selection, selectionArgs = args)
    }

    fun loadTreeFolderItems(context: Context, treeUri: Uri, limit: Int = 80): List<BubbleMediaItem> {
        val out = mutableListOf<BubbleMediaItem>()
        try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (c.moveToNext() && out.size < limit) {
                    val childId = if (idIdx >= 0) c.getString(idIdx) else continue
                    val mime = if (mimeIdx >= 0) (c.getString(mimeIdx) ?: "application/octet-stream") else "application/octet-stream"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val name = if (nameIdx >= 0) (c.getString(nameIdx) ?: "file") else "file"
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    out.add(
                        BubbleMediaItem(
                            id = "dir_${childId.hashCode()}",
                            uri = docUri,
                            name = name,
                            size = size,
                            mimeType = mime,
                            category = BubbleMediaCategory.FOLDERS,
                            isVideo = mime.startsWith("video/")
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun inspectUriToItem(context: Context, uri: Uri, categoryHint: BubbleMediaCategory): BubbleMediaItem? {
        return try {
            val cr = context.contentResolver
            var name = "Shared file"
            var size = 0L
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0 && !c.isNull(nIdx)) name = c.getString(nIdx) ?: name
                    if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx).coerceAtLeast(0L)
                }
            }
            val mime = cr.getType(uri) ?: "application/octet-stream"
            val cat = if (categoryHint == BubbleMediaCategory.FOLDERS) {
                BubbleMediaCategory.FOLDERS
            } else if (mime.startsWith("image/") || mime.startsWith("video/")) {
                BubbleMediaCategory.PHOTOS
            } else {
                BubbleMediaCategory.FILES
            }
            BubbleMediaItem(
                id = "pick_${uri.toString().hashCode()}_${size}",
                uri = uri,
                name = name,
                size = size,
                mimeType = mime,
                category = cat,
                isVideo = mime.startsWith("video/")
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun queryMedia(
        context: Context,
        collection: Uri,
        isVideo: Boolean,
        limit: Int,
        category: BubbleMediaCategory = BubbleMediaCategory.PHOTOS,
        selection: String? = null,
        selectionArgs: Array<String>? = null
    ): List<BubbleMediaItem> {
        val out = mutableListOf<BubbleMediaItem>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        val sort = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        try {
            context.contentResolver.query(collection, projection, selection, selectionArgs, sort)?.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID)
                val nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val mimeIdx = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                while (c.moveToNext() && out.size < limit) {
                    val id = if (idIdx >= 0) c.getLong(idIdx) else continue
                    val name = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx) else "item_$id"
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                    val mime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else {
                        if (isVideo) "video/mp4" else "application/octet-stream"
                    }
                    val contentUri = ContentUris.withAppendedId(collection, id)
                    out.add(
                        BubbleMediaItem(
                            id = "${if (isVideo) "vid" else category.name.lowercase()}_$id",
                            uri = contentUri,
                            name = name,
                            size = size,
                            mimeType = mime,
                            category = category,
                            isVideo = isVideo || mime.startsWith("video/")
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun getOrLoadThumbnailBitmap(context: Context, item: BubbleMediaItem, maxPx: Int = 220): Bitmap? {
        if (!item.mimeType.startsWith("image/") && !item.mimeType.startsWith("video/")) return null
        val key = "${item.id}_$maxPx"
        thumbBitmapCache.get(key)?.let { return it }

        val bmp = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(item.uri, Size(maxPx, maxPx), null)
            } else if (item.mimeType.startsWith("image/")) {
                context.contentResolver.openInputStream(item.uri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
        if (bmp != null) {
            thumbBitmapCache.put(key, bmp)
        }
        return bmp
    }

    /**
     * Generates a cached <12KB JPEG Base64 data URL preview for signaling over Cloudflare Worker WS.
     */
    fun getOrBuildTinyPreviewDataUrl(context: Context, item: BubbleMediaItem): String {
        thumbDataUrlCache.get(item.id)?.let { return it }
        val bmp = getOrLoadThumbnailBitmap(context, item, 180) ?: return ""
        val qualities = intArrayOf(64, 52, 40, 30)
        val widths = intArrayOf(160, 128, 96, 72)

        for (w in widths) {
            val scale = minOf(1f, w.toFloat() / maxOf(bmp.width, bmp.height).coerceAtLeast(1))
            val tw = (bmp.width * scale).toInt().coerceAtLeast(16)
            val th = (bmp.height * scale).toInt().coerceAtLeast(16)
            val scaled = if (tw != bmp.width || th != bmp.height) {
                Bitmap.createScaledBitmap(bmp, tw, th, true)
            } else {
                bmp
            }
            for (q in qualities) {
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, q, baos)
                val dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                if (dataUrl.length <= BubbleStateEngine.MAX_PREVIEW_CHARS) {
                    if (scaled !== bmp) scaled.recycle()
                    thumbDataUrlCache.put(item.id, dataUrl)
                    return dataUrl
                }
            }
            if (scaled !== bmp) scaled.recycle()
        }
        return ""
    }

    fun decodePreviewDataUrl(dataUrl: String): Bitmap? {
        if (dataUrl.isBlank() || dataUrl.length > 16_000) return null
        val prefix = Regex("^data:image/(jpeg|png|webp);base64,")
        val match = prefix.find(dataUrl) ?: return null
        return try {
            val raw = Base64.decode(dataUrl.substring(match.value.length), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(raw, 0, raw.size)
        } catch (_: Throwable) {
            null
        }
    }
}
