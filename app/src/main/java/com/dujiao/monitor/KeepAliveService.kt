package com.dujiao.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * 前台常驻通知服务。唯一职责：在通知栏保持一条常驻通知，抬高进程优先级，
 * 降低国产 ROM 待机杀进程导致漏单的概率。
 *
 * 不读取任何通知内容、不做金额匹配、不签名、不联网上报 —— 收到钱的那条链路
 * 完全在 AlipayNotificationService / NotificationAccessibilityService /
 * NotificationDispatcher / ReceiptUploader 里，本服务一概不碰。
 *
 * 前台服务类型选 specialUse：
 *  - Android 14+ 前台服务必须声明类型与对应权限；
 *  - Android 15 禁止 BOOT_COMPLETED 拉起 dataSync / camera / mediaPlayback 等类型，
 *    specialUse 不在禁止列表；
 *  - dataSync 在 24 小时跑满 6 小时后会被系统强停，specialUse 无此时限，
 *    不会在静默几小时后自己消失。
 */
class KeepAliveService : Service() {
    companion object {
        private const val CHANNEL_ID = "monitor_keepalive"
        private const val NOTIFICATION_ID = 20261210

        fun start(context: Context) {
            val intent = Intent(context, KeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, KeepAliveService::class.java)) }
        }

        /** 仅用于界面显示；getRunningServices 只能看到本应用自己的服务，足够用。 */
        fun isRunning(context: Context): Boolean {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE)
                as? android.app.ActivityManager ?: return false
            @Suppress("DEPRECATION")
            return runCatching {
                manager.getRunningServices(Int.MAX_VALUE)
                    .any { it.service.className == KeepAliveService::class.java.name }
            }.getOrDefault(false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            @Suppress("DEPRECATION")
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 被系统回收后自动重建，维持常驻。
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID, "SQ收款监听常驻", NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "保持到账监听在后台常驻，避免待机后被系统清理"
                    setSound(null, null)
                    enableVibration(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setContentTitle("SQ收款监听运行中")
            .setContentText("到账监听常驻中，点击打开设置")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }
}
