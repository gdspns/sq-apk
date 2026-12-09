package com.dujiao.monitor

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.security.MessageDigest

class AlipayNotificationService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        getSharedPreferences("monitor", MODE_PRIVATE).edit().putLong("listener_connected_at", System.currentTimeMillis()).apply()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        getSharedPreferences("monitor", MODE_PRIVATE).edit().remove("listener_connected_at").apply()
        requestRebind(ComponentName(this, AlipayNotificationService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val platform = when (sbn.packageName) {
            "com.eg.android.AlipayGphone" -> "alipay"
            "com.tencent.mm" -> "wechat"
            else -> return
        }
        val e = sbn.notification.extras
        val text = listOf(e.getCharSequence(Notification.EXTRA_TITLE), e.getCharSequence(Notification.EXTRA_TEXT), e.getCharSequence(Notification.EXTRA_BIG_TEXT)).filterNotNull().joinToString(" ")
        val amount = NotificationAmountParser.parse(text) ?: return
        val eventId = MessageDigest.getInstance("SHA-256").digest("${sbn.key}|${sbn.postTime}|$amount".toByteArray()).joinToString("") { "%02x".format(it) }
        ReceiptUploader(applicationContext).enqueue(platform, eventId, amount, sbn.postTime)
    }
}
