package com.trackercollector.app.update

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** When our update download finishes, show "tap to install". */
class DownloadReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id == -1L || id != UpdateChecker.downloadId(c)) return
        val uri = UpdateDownloader.finishedUri(c, id) ?: return
        val name = c.getSharedPreferences("updates", Context.MODE_PRIVATE).getString("download_name", "Update") ?: "Update"
        UpdateNotifier.notifyReady(c, uri, name)
    }
}
