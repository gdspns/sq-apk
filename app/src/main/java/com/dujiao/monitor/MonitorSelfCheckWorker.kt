package com.dujiao.monitor

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import androidx.work.Worker
import androidx.work.WorkerParameters

class MonitorSelfCheckWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        applicationContext.getSharedPreferences("monitor", Context.MODE_PRIVATE)
            .edit().putLong("last_self_check", System.currentTimeMillis()).apply()
        if (NotificationManagerCompat.getEnabledListenerPackages(applicationContext).contains(applicationContext.packageName)) {
            NotificationListenerService.requestRebind(ComponentName(applicationContext, AlipayNotificationService::class.java))
        }
        return Result.success()
    }
}
