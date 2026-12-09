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
    // A receipt must be delivered once, but the guard has to stay narrow:
    //  - the listener and the accessibility service both see the same notification,
    //    so a short cross-source window merges them into one delivery;
    //  - WeChat keeps rewriting its grouped notification ("[23条]" -> "[24条]"), and
    //    that rewrite is frequently the *first* notice that can match an order placed
    //    a moment ago. A 60s window on amount alone silently swallowed those, which
    //    looked exactly like "WeChat stopped working".
    private const val SAME_SOURCE_WINDOW_MS = 1_500L
    private const val CROSS_SOURCE_WINDOW_MS = 8_000L
    // After a miss the order may simply not exist yet, so allow a quick re-delivery.
    private const val RETRY_AFTER_MISS_WINDOW_MS = 3_000L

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
        val lastSource = prefs.getString("${platform}_last_dispatch_source", "").orEmpty()
        // Unknown means "assume it matched", which keeps the stricter guard.
        val lastMatched = prefs.getBoolean("${platform}_last_dispatch_matched", true)
        val gap = now - lastAt
        val sameAmount = lastAt > 0 && lastAmount == amount
        val duplicate = sameAmount && when {
            !lastMatched -> gap < RETRY_AFTER_MISS_WINDOW_MS
            source == lastSource -> gap < SAME_SOURCE_WINDOW_MS
            else -> gap < CROSS_SOURCE_WINDOW_MS
        }
        if (duplicate) {
            prefs.edit().putString("${platform}_last_parse_result",
                "已识别金额 ¥$amount（上一条同金额：${if (lastMatched) "已发货" else "未匹配到订单"}，${gap / 1000} 秒前，本次合并未重复发货）").apply()
            return
        }
        prefs.edit().putString("${platform}_last_dispatch_amount", amount)
            .putLong("${platform}_last_dispatch_at", now)
            .putString("${platform}_last_dispatch_source", source)
            .putBoolean("${platform}_last_dispatch_matched", true)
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
