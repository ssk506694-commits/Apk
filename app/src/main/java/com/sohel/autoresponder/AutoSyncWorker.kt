package com.sohel.autoresponder

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class AutoSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("bot_prefs", Context.MODE_PRIVATE)
        val urls = prefs.getString("sheet_url", "") ?: ""
        if (urls.isBlank()) return Result.success()

        val res = SheetSyncManager.syncFromGoogleSheets(applicationContext, urls)
        return if (res.isSuccess) Result.success() else Result.retry()
    }
}
