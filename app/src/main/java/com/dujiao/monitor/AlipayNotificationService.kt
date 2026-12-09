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
        val bindings = BindingStore.load(applicationContext, platform)
        val keywords = (bindings.map { it.keywords }.filter { it.isNotBlank() } + BindingStore.defaultKeywords(platform)).joinToString(",")
        val prefs = getSharedPreferences("monitor", MODE_PRIVATE)
        prefs.edit().putLong("last_notification_at", System.currentTimeMillis()).putString("last_notification_platform", platform).apply()
        val amount = NotificationAmountParser.parse(text, keywords)
        if (amount == null) {
            prefs.edit().putString("last_parse_result", "已收到${if (platform == "wechat") "微信" else "支付宝"}通知，但未识别到金额").apply()
            return
        }
        prefs.edit().putString("last_parse_result", "已识别金额 ¥$amount，正在查找匹配网站").apply()
        val eventId = MessageDigest.getInstance("SHA-256").digest("${sbn.key}|${sbn.postTime}|$amount".toByteArray()).joinToString("") { "%02x".format(it) }
        ReceiptUploader(applicationContext).enqueue(platform, eventId, amount, sbn.postTime)
    }
}
