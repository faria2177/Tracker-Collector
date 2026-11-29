package com.trackercollector.app.update

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val tag: String,
    val apkUrl: String,
    val apkName: String,
    val notes: String
)

/** Reads the latest GitHub release and tells whether it is newer than the installed app. */
object UpdateChecker {

    private const val API = "https://api.github.com/repos/faria2177/Tracker-Collector/releases/latest"
    private const val PREFS = "updates"

    fun installedCode(c: Context): Long =
        PackageInfoCompat.getLongVersionCode(c.packageManager.getPackageInfo(c.packageName, 0))

    /** Latest release, or null on network error / no APK attached. */
    suspend fun latest(): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val con = (URL(API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "TrackerCollector-Android")
            }
            con.inputStream.bufferedReader().use { r ->
                val j = JSONObject(r.readText())
                val tag = j.optString("tag_name")                // e.g. v1.0.12
                val code = Regex("(\\d+)$").find(tag)?.value?.toLongOrNull() ?: return@withContext null
                val assets = j.optJSONArray("assets") ?: return@withContext null
                var url = ""; var name = ""
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) {
                        url = a.optString("browser_download_url"); name = a.optString("name"); break
                    }
                }
                if (url.isEmpty()) return@withContext null
                UpdateInfo(code, tag.removePrefix("v"), tag, url, name, j.optString("body").trim())
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Newer release than the installed one, or null. */
    suspend fun available(c: Context): UpdateInfo? {
        val u = latest() ?: return null
        return if (u.versionCode > installedCode(c)) u else null
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun wasNotified(c: Context, tag: String) = prefs(c).getString("notified_tag", null) == tag
    fun markNotified(c: Context, tag: String) = prefs(c).edit().putString("notified_tag", tag).apply()

    fun saveDownload(c: Context, id: Long, name: String) =
        prefs(c).edit().putLong("download_id", id).putString("download_name", name).apply()
    fun downloadId(c: Context) = prefs(c).getLong("download_id", -1L)
}
