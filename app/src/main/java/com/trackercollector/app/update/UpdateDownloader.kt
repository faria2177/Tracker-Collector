package com.trackercollector.app.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment

/** Downloads the new APK into Download/TrackerCollector/ and opens the installer. */
object UpdateDownloader {

    const val FOLDER = "TrackerCollector"
    private const val APK_MIME = "application/vnd.android.package-archive"

    fun start(c: Context, u: UpdateInfo): Long {
        val req = DownloadManager.Request(Uri.parse(u.apkUrl))
            .setTitle("Tracker Collector v${u.versionName}")
            .setDescription("Downloading update…")
            .setMimeType(APK_MIME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "$FOLDER/${u.apkName}")
        val id = (c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
        UpdateChecker.saveDownload(c, id, u.apkName)
        return id
    }

    /** content:// URI of a finished download, or null if it failed. */
    fun finishedUri(c: Context, id: Long): Uri? {
        val dm = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.query(DownloadManager.Query().setFilterById(id)).use { cur ->
            if (!cur.moveToFirst()) return null
            val status = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            if (status != DownloadManager.STATUS_SUCCESSFUL) return null
        }
        return dm.getUriForDownloadedFile(id)
    }

    fun installIntent(apk: Uri) = Intent(Intent.ACTION_VIEW)
        .setDataAndType(apk, APK_MIME)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}
