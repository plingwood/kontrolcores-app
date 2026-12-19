package com.kontrolcore.mobile

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * How the phone keeps up (FD NFR-05, SYNC-04): either one live connection (a foreground service, the only way alerts can arrive at once without Google's push
 * service) or, with "Live alerts" off, a constrained periodic check by WorkManager about every 15 minutes (Android's minimum) plus a catch-up when the app opens.
 */
object Background {
    private const val WORK = "kontrolcore-sync"

    fun apply(context: Context) {
        if (Store.quiet) return
        val app = context.applicationContext
        val wm = WorkManager.getInstance(app)
        if (!Store.hasWorkspace()) { ListenService.stop(app); wm.cancelUniqueWork(WORK); return }
        if (Settings.liveListening) {
            wm.cancelUniqueWork(WORK)
            runCatching { ListenService.start(app) }
        } else {
            ListenService.stop(app)
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        Store.init(applicationContext)
        var ok = true
        for (w in Store.workspaces()) if (!Sync.refreshNow(applicationContext, w.id, true)) ok = false
        return if (ok) Result.success() else Result.retry()
    }
}
