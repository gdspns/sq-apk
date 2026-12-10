package com.dujiao.monitor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/**
 * 开机 / 应用升级后的自恢复。只做三件事，全部是幂等操作：
 *  1. 重绑通知监听服务（部分 ROM 重启后不会自动恢复绑定）
 *  2. 记录一次自检时间，供界面显示
 *  3. 如果用户此前开启了「常驻通知」，重新拉起前台服务
 *
 * 不解析通知、不匹配金额、不签名上报 —— 收到钱的那条链路完全在原有类里，本类不碰。
 * 首次安装后必须先手动打开一次 App（Android 3.1+ 的 stopped 状态限制），否则收不到广播。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val prefs = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)
        prefs.edit().putLong("last_self_check", System.currentTimeMillis()).apply()

        // requestRebind 与 MonitorSelfCheckWorker 里做的是同一件事，重复调用是安全的。
        if (NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)) {
            runCatching {
                NotificationListenerService.requestRebind(
                    ComponentName(context, AlipayNotificationService::class.java)
                )
            }
        }

        // 常驻通知开关是用户显式打开的，开机时按持久化状态恢复。
        // BOOT_COMPLETED / MY_PACKAGE_REPLACED 都属于 Android 后台启动前台服务的豁免场景；
        // 仍用 runCatching 兜底，个别 ROM 拒绝时不影响重绑与监听。
        if (prefs.getBoolean("keepalive_enabled", false)) {
            runCatching { KeepAliveService.start(context) }
        }
    }
}
