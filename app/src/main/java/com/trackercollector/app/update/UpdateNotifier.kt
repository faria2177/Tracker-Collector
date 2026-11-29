package com.trackercollector.app.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.trackercollector.app.MainActivity
import com.trackercollector.app.R

object UpdateNotifier {

    private const val CHANNEL = "updates"
    private const val ID_AVAILABLE = 1001
    private const val ID_READY = 1002
    const val EXTRA_SHOW_UPDATE = "show_update"

    private fun channel(c: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT)
                        .apply { description = "New version of Tracker Collector" }
                )
            }
        }
    }

    private fun canPost(c: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun notifyAvailable(c: Context, u: UpdateInfo) {
        if (!canPost(c)) return
        channel(c)
        val open = Intent(c, MainActivity::class.java)
            .putExtra(EXTRA_SHOW_UPDATE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_update)
            .setContentTitle("Update available: v${u.versionName}")
            .setContentText("Tap to download the new Tracker Collector")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try { NotificationManagerCompat.from(c).notify(ID_AVAILABLE, n) } catch (_: SecurityException) {}
    }

    fun notifyReady(c: Context, apk: Uri, name: String) {
        if (!canPost(c)) return
        channel(c)
        val pi = PendingIntent.getActivity(
            c, 2, UpdateDownloader.installIntent(apk),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle("Update downloaded")
            .setContentText("$name saved in Download/TrackerCollector. Tap to install.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(c).cancel(ID_AVAILABLE)
        try { NotificationManagerCompat.from(c).notify(ID_READY, n) } catch (_: SecurityException) {}
    }
}
