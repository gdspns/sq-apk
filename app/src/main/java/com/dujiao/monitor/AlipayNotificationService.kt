package com.dujiao.monitor

import android.content.ComponentName
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.security.MessageDigest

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

            val extras: Bundle = sbn.notification.extras ?: Bundle()
            val text = NotificationText.extract(extras)
            val preview = text.replace(Regex("\\s+"), " ").trim().take(200)
            val count = prefs.getInt("${platform}_notification_count", 0) + 1
            prefs.edit().putLong("${platform}_last_notification_at", System.currentTimeMillis())
                .putInt("${platform}_notification_count", count)
                .putString("${platform}_last_notification_preview", preview.ifBlank { "（系统未提供可读文本，仅收到通知）" })
                .putString("${platform}_last_extras_dump", NotificationText.dump(extras))
                .remove("${platform}_last_error")
                .apply()

            val bindings = BindingStore.load(applicationContext, platform)
            val unsafeWechatKeywords = setOf("微信收款助手", "微信收款", "微信支付", "微信")
            val keywords = (bindings.flatMap { it.keywords.split(',', '，', '\n') } + BindingStore.defaultKeywords(platform).split(','))
                .map { it.trim() }.filter { it.isNotBlank() && (platform != "wechat" || it !in unsafeWechatKeywords) }.distinct().joinToString(",")

            val amount = NotificationAmountParser.parse(text, keywords)
            if (amount == null) {
                prefs.edit().putString("${platform}_last_parse_result",
                    "已收到${if (platform == "wechat") "微信" else "支付宝"}通知，但未识别到金额（原文见通知内容）").apply()
                return
            }
            prefs.edit().putString("${platform}_last_parse_result", "已识别金额 ¥$amount，正在查找匹配网站").apply()
            val eventId = MessageDigest.getInstance("SHA-256").digest("${sbn.key}|${sbn.postTime}|$amount".toByteArray())
                .joinToString("") { "%02x".format(it) }
            ReceiptUploader(applicationContext).enqueue(platform, eventId, amount, sbn.postTime)
        } catch (t: Throwable) {
            // A single bad notification must never take the listener down.
            prefs.edit().putString("${platform}_last_error",
                "处理通知异常：${t.javaClass.simpleName} ${t.message.orEmpty()}".trim()).apply()
        }
    }
}
