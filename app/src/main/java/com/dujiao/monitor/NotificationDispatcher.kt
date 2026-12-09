package com.dujiao.monitor

import android.content.Context
import java.security.MessageDigest

/**
 * Shared receipt pipeline: text -> amount -> duplicate guard -> upload.
 *
 * Both the notification listener and the accessibility fallback feed this, because
 * Alipay renders receipts with a custom layout: the listener can read it only via
 * RemoteViews reflection, and the accessibility event carries it as plain text.
 * Whichever path sees it first wins; the duplicate guard stops a double delivery.
 */
object NotificationDispatcher {
    private const val DEDUPE_WINDOW_MS = 60_000L

    fun dispatch(context: Context, platform: String, text: String, occurredAt: Long, eventKey: String, source: String) {
        val prefs = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)
        val preview = text.replace(Regex("\\s+"), " ").trim().take(200)
        val count = prefs.getInt("${platform}_notification_count", 0) + 1
        prefs.edit()
            .putLong("${platform}_last_notification_at", System.currentTimeMillis())
            .putInt("${platform}_notification_count", count)
            .putString("${platform}_last_notification_preview", preview.ifBlank { "（系统未提供可读文本，仅收到通知）" })
            .putString("${platform}_last_source", source)
            .remove("${platform}_last_error")
            .apply()

        val bindings = BindingStore.load(context, platform)
        val unsafeWechatKeywords = setOf("微信收款助手", "微信收款", "微信支付", "微信")
        val keywords = (bindings.flatMap { it.keywords.split(',', '，', '\n') } + BindingStore.defaultKeywords(platform).split(','))
            .map { it.trim() }.filter { it.isNotBlank() && (platform != "wechat" || it !in unsafeWechatKeywords) }
            .distinct().joinToString(",")

        val amount = NotificationAmountParser.parse(text, keywords, platform)
        if (amount == null) {
            prefs.edit().putString("${platform}_last_parse_result",
                "已收到${if (platform == "wechat") "微信" else "支付宝"}通知，但未识别到金额（原文见通知内容）").apply()
            return
        }

        val now = System.currentTimeMillis()
        val lastAmount = prefs.getString("${platform}_last_dispatch_amount", "").orEmpty()
        val lastAt = prefs.getLong("${platform}_last_dispatch_at", 0L)
        if (lastAmount == amount && now - lastAt < DEDUPE_WINDOW_MS) {
            prefs.edit().putString("${platform}_last_parse_result", "已识别金额 ¥$amount（与 60 秒内上一条重复，已忽略）").apply()
            return
        }
        prefs.edit().putString("${platform}_last_dispatch_amount", amount)
            .putLong("${platform}_last_dispatch_at", now)
            .putString("${platform}_last_parse_result", "已识别金额 ¥$amount，正在查找匹配网站").apply()

        val eventId = MessageDigest.getInstance("SHA-256")
            .digest("$eventKey|$occurredAt|$amount".toByteArray())
            .joinToString("") { "%02x".format(it) }
        ReceiptUploader(context).enqueue(platform, eventId, amount, occurredAt)
    }

    fun recordError(context: Context, platform: String, throwable: Throwable) {
        context.getSharedPreferences("monitor", Context.MODE_PRIVATE).edit()
            .putString("${platform}_last_error", "处理通知异常：${throwable.javaClass.simpleName} ${throwable.message.orEmpty()}".trim())
            .apply()
    }
}
