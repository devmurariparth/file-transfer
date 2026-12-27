package com.filetransfer.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File

data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val apkPath: String,
    val apkSizeBytes: Long,
    val isSystemApp: Boolean,
    val icon: ImageBitmap?
) {
    val suggestedApkFileName: String
        get() {
            val safe = appName.replace(Regex("[^a-zA-Z0-9._ -]"), "_").trim().ifEmpty { packageName }
            val ver = versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(16)
            return if (ver.isNotBlank()) "${safe}_v${ver}.apk" else "$safe.apk"
        }
}

object InstalledAppsRepository {

    fun loadInstalledApps(context: Context): List<InstalledAppInfo> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val activities = pm.queryIntentActivities(mainIntent, 0)
        val seenPackages = HashSet<String>()
        val results = mutableListOf<InstalledAppInfo>()

        for (resolve in activities) {
            val appInfo = resolve.activityInfo?.applicationInfo ?: continue
            val pkg = appInfo.packageName ?: continue
            if (!seenPackages.add(pkg)) continue
            if (pkg == context.packageName) continue

            val apkPath = appInfo.sourceDir ?: continue
            val apkFile = File(apkPath)
            if (!apkFile.exists() || !apkFile.canRead()) continue

            val label = resolve.loadLabel(pm).toString().trim().ifEmpty { pkg }
            val version = try {
                pm.getPackageInfo(pkg, 0).versionName ?: ""
            } catch (_: Exception) {
                ""
            }
            val isSys = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val iconBitmap = try {
                drawableToImageBitmap(resolve.loadIcon(pm))
            } catch (_: Exception) {
                null
            }

            results.add(
                InstalledAppInfo(
                    packageName = pkg,
                    appName = label,
                    versionName = version,
                    apkPath = apkPath,
                    apkSizeBytes = apkFile.length(),
                    isSystemApp = isSys,
                    icon = iconBitmap
                )
            )
        }

        return results.sortedWith(compareBy<InstalledAppInfo> { it.isSystemApp }.thenBy { it.appName.lowercase() })
    }

    private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap.asImageBitmap()
        }
        val w = drawable.intrinsicWidth.coerceIn(48, 128)
        val h = drawable.intrinsicHeight.coerceIn(48, 128)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        return bitmap.asImageBitmap()
    }
}
