package com.filetransfer.app.data

import android.Manifest
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import java.util.UUID

data class MediaCategoryStat(
    val count: Int = 0,
    val totalBytes: Long = 0L
)

data class MediaStorageBreakdown(
    val photos: MediaCategoryStat = MediaCategoryStat(),
    val videos: MediaCategoryStat = MediaCategoryStat(),
    val audio: MediaCategoryStat = MediaCategoryStat(),
    val docs: MediaCategoryStat = MediaCategoryStat(),
    val appCacheBytes: Long = 0L,
    val hasMediaPermission: Boolean = false,
    val hasScanned: Boolean = false
)

/**
 * Reads exact OS-level internal/removable device storage via StorageStatsManager (API 26+, matches
 * Android Settings -> Storage physical total & free space), MediaStore file counts/sizes, and
 * app-local temporary cache cleanup.
 */
object DeviceStorageRepository {

    fun requiredMediaPermissions(): Array<String> {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    fun hasMediaReadPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val img = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            val vid = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            val aud = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            val partial = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            img || vid || aud || partial
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun readExactDeviceStorage(context: Context): DeviceStorageStats {
        try {
            val ssm = context.getSystemService(Context.STORAGE_STATS_SERVICE) as? StorageStatsManager
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            if (ssm != null && sm != null) {
                var total = 0L
                var free = 0L
                val seenUuids = HashSet<UUID>()

                val volumes = sm.storageVolumes
                for (vol in volumes) {
                    if (vol.state != Environment.MEDIA_MOUNTED && vol.state != Environment.MEDIA_MOUNTED_READ_ONLY) {
                        continue
                    }
                    val uuid = if (vol.isPrimary) {
                        StorageManager.UUID_DEFAULT
                    } else {
                        val rawUuid = vol.uuid ?: continue
                        try {
                            UUID.fromString(rawUuid)
                        } catch (_: Exception) {
                            continue
                        }
                    }
                    if (!seenUuids.add(uuid)) continue
                    try {
                        total += ssm.getTotalBytes(uuid).coerceAtLeast(0L)
                        free += ssm.getFreeBytes(uuid).coerceAtLeast(0L)
                    } catch (_: Exception) {}
                }

                if (total <= 0L) {
                    total = ssm.getTotalBytes(StorageManager.UUID_DEFAULT)
                    free = ssm.getFreeBytes(StorageManager.UUID_DEFAULT)
                }

                if (total > 0L) {
                    val clampedFree = free.coerceIn(0L, total)
                    val used = (total - clampedFree).coerceAtLeast(0L)
                    val pct = ((used.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                    return DeviceStorageStats(total, used, clampedFree, pct)
                }
            }
        } catch (_: Throwable) {}

        return readStatFsFallback()
    }

    fun readStatFsFallback(): DeviceStorageStats {
        return try {
            val dataStat = StatFs(Environment.getDataDirectory().path)
            val total = dataStat.totalBytes.coerceAtLeast(1L)
            val free = dataStat.availableBytes.coerceIn(0L, total)
            val used = (total - free).coerceAtLeast(0L)
            val pct = ((used.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            DeviceStorageStats(total, used, free, pct)
        } catch (_: Throwable) {
            DeviceStorageStats(0L, 0L, 0L, 0)
        }
    }

    fun scanMediaBreakdown(context: Context): MediaStorageBreakdown {
        val granted = hasMediaReadPermission(context)
        val cacheBytes = measureDirSize(context.cacheDir) + measureDirSize(context.externalCacheDir)

        if (!granted) {
            return MediaStorageBreakdown(
                appCacheBytes = cacheBytes,
                hasMediaPermission = false,
                hasScanned = true
            )
        }

        val photos = queryMediaCollection(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Images.Media.SIZE)
        val videos = queryMediaCollection(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.SIZE)
        val audio = queryMediaCollection(context, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.SIZE)
        val docs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            queryMediaCollection(context, MediaStore.Downloads.EXTERNAL_CONTENT_URI, MediaStore.Downloads.SIZE)
        } else {
            queryMediaCollection(
                context,
                MediaStore.Files.getContentUri("external"),
                MediaStore.MediaColumns.SIZE,
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?",
                arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_NONE.toString())
            )
        }

        return MediaStorageBreakdown(
            photos = photos,
            videos = videos,
            audio = audio,
            docs = docs,
            appCacheBytes = cacheBytes,
            hasMediaPermission = true,
            hasScanned = true
        )
    }

    private fun queryMediaCollection(
        context: Context,
        uri: Uri,
        sizeColumn: String,
        selection: String? = null,
        selectionArgs: Array<String>? = null
    ): MediaCategoryStat {
        var count = 0
        var totalBytes = 0L
        try {
            val projection = arrayOf(sizeColumn)
            context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                val sizeIdx = cursor.getColumnIndex(sizeColumn)
                while (cursor.moveToNext()) {
                    count++
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        totalBytes += cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    }
                }
            }
        } catch (_: Exception) {}
        return MediaCategoryStat(count = count, totalBytes = totalBytes)
    }

    fun clearAppCache(context: Context): Long {
        val before = measureDirSize(context.cacheDir) + measureDirSize(context.externalCacheDir)
        deleteChildren(context.cacheDir)
        deleteChildren(context.externalCacheDir)
        val after = measureDirSize(context.cacheDir) + measureDirSize(context.externalCacheDir)
        return (before - after).coerceAtLeast(0L)
    }

    private fun measureDirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var sum = 0L
        dir.listFiles()?.forEach { child ->
            sum += if (child.isDirectory) measureDirSize(child) else child.length()
        }
        return sum
    }

    private fun deleteChildren(dir: File?) {
        if (dir == null || !dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                deleteChildren(child)
            }
            child.delete()
        }
    }

    /**
     * Decimal SI units (1000-based) matching Android OS Storage Settings (e.g., 128 GB, 48.2 GB).
     */
    fun formatDeviceStorageBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var idx = 0
        while (value >= 1000.0 && idx < units.lastIndex) {
            value /= 1000.0
            idx++
        }
        return if (idx == 0) {
            "$bytes B"
        } else {
            String.format(Locale.US, "%.1f %s", value, units[idx])
        }
    }
}
