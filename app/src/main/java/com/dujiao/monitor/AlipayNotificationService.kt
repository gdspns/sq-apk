package com.dujiao.monitor

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class AlipayNotificationService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        getSharedPreferences("monitor", MODE_PRIVATE).edit()
            .putLong("listener_connected_at", System.currentTimeMillis()).apply()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        getSharedPreferences("monitor", MODE_PRIVATE).edit().remove("listener_connected_at").apply()
        requestRebind(ComponentName(this, AlipayNotificationService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = getSharedPreferences("monitor", MODE_PRIVATE)
        // Proof of life for the listener itself: if this counter moves but the
        // per-platform counter does not, the service is fine and the problem is
        // the package name / notification settings of that app.
        val allCount = prefs.getInt("all_notification_count", 0) + 1
        prefs.edit().putInt("all_notification_count", allCount)
            .putLong("all_last_notification_at", System.currentTimeMillis()).apply()

        val platform = when (sbn.packageName) {
            "com.eg.android.AlipayGphone", "com.eg.android.AlipayGphoneAlipay" -> "alipay"
            "com.tencent.mm" -> "wechat"
            else -> {
                // Only the package name is stored, never other apps' content.
                prefs.edit().putString("other_last_package", sbn.packageName).apply()
                return
            }
        }

        try {
            // Self-heal: some ROMs drop onListenerConnected after a reboot or after
            // an update, which used to leave the UI stuck on "正在连接".
            if (prefs.getLong("listener_connected_at", 0L) == 0L) {
                prefs.edit().putLong("listener_connected_at", System.currentTimeMillis()).apply()
            }
            val notification = sbn.notification
            // Alipay ships a custom RemoteViews layout, so the text may exist only in
            // the layout actions; NotificationText reads those as well.
            var text = NotificationText.extract(notification)
            // Alipay frequently posts a promo push ("已转入余额 查看…") while the real
            // receipt is a *separate* live notification of the same package. When this
            // one carries no amount, borrow the text of its siblings in the shade.
            if (platform == "alipay" && NotificationAmountParser.parse(text, "", platform) == null) {
                val siblings = runCatching {
                    activeNotifications.orEmpty()
                        .filter { it.packageName == sbn.packageName && it.key != sbn.key }
                        .map { NotificationText.extract(it.notification) }
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                }.getOrDefault("")
                if (siblings.isNotBlank()) text = (text + " " + siblings).trim()
            }
            prefs.edit().putString("${platform}_last_extras_dump", NotificationText.dump(notification)).apply()
            NotificationDispatcher.dispatch(applicationContext, platform, text, sbn.postTime, sbn.key, "通知监听")
        } catch (t: Throwable) {
            // A single bad notification must never take the listener down.
            NotificationDispatcher.recordError(applicationContext, platform, t)
        }
    }
}
