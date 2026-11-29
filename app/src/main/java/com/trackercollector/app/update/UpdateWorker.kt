package com.trackercollector.app.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Checks GitHub for a new version every hour, even when the app is closed. */
class UpdateWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {

    override suspend fun doWork(): Result {
        val u = UpdateChecker.available(applicationContext) ?: return Result.success()
        if (!UpdateChecker.wasNotified(applicationContext, u.tag) &&
            UpdateNotifier.notifyAvailable(applicationContext, u)
        ) UpdateChecker.markNotified(applicationContext, u.tag)
        return Result.success()
    }

    companion object {
        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("update_check_1h", ExistingPeriodicWorkPolicy.UPDATE, req)
            WorkManager.getInstance(c).cancelUniqueWork("update_check")   // old 6-hour job
        }
    }
}
