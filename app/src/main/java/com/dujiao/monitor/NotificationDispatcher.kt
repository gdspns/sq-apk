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
    /**
     * Merge window for the *same* notice only.
     *
     * Amounts are not compared at all: every order carries a random fen tail, so two
     * receipts with the same value are still two different payments and both must go
     * out. What does need merging is one physical notification seen twice — the
     * listener and the accessibility service both observe it, and WeChat re-posts its
     * grouped notice with an updated unread counter. Those are identified by the text
     * itself (counter prefix stripped), and only while the previous delivery is still
     * pending or has already matched an order.
     */
    private const val MERGE_WINDOW_MS = 3_000L

    private fun fingerprint(text: String): String = text
        .replace(Regex("\\[\\s*\\d+\\s*条\\s*]"), "")
        .replace(Regex("\\s+"), "")
        .lowercase()

    private fun rememberRecent(prefs: android.content.SharedPreferences, platform: String, preview: String, source: String) {
        if (preview.isBlank()) return
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        val kept = (prefs.getString("${platform}_recent_texts", "").orEmpty().split('\n')
            .filter { it.isNotBlank() } + "[$stamp $source] " + preview.take(90)).takeLast(6)
        prefs.edit().putString("${platform}_recent_texts", kept.joinToString("\n")).apply()
    }

    fun dispatch(context: Context, platform: String, text: String, occurredAt: Long, eventKey: String, source: String) {
        val prefs = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)
        // Full text is kept for the "最近通知" list (copied on long-press); the panel
        // itself only shows the one sentence that carries the money.
        val raw = text.replace(Regex("\\s+"), " ").trim()
        val preview = NotificationAmountParser.headline(raw, platform)
        val count = prefs.getInt("${platform}_notification_count", 0) + 1
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        prefs.edit()
            .putLong("${platform}_last_notification_at", System.currentTimeMillis())
            .putInt("${platform}_notification_count", count)
            .putString("${platform}_last_source", source)
            .remove("${platform}_last_error")
            .apply()
        // Keeps the last few notices so a promo push swallowing the real receipt is visible.
        rememberRecent(prefs, platform, raw.ifBlank { "（无文本）" }, source)

        val bindings = BindingStore.load(context, platform)
        val unsafeWechatKeywords = setOf("微信收款助手", "微信收款", "微信支付", "微信")
        val keywords = (bindings.flatMap { it.keywords.split(',', '，', '\n') } + BindingStore.defaultKeywords(platform).split(','))
            .map { it.trim() }.filter { it.isNotBlank() && (platform != "wechat" || it !in unsafeWechatKeywords) }
            .distinct().joinToString(",")

        val amount = NotificationAmountParser.parse(text, keywords, platform)
        if (amount == null) {
            // Alipay follows every receipt with promo pushes ("已转入余额…") and every
            // QR scan with reminders. Letting those overwrite 通知内容 / 解析结果 made a
            // successful receipt look unrecognised, so non-receipt notices are parked in
            // their own field and the receipt lines stay on screen.
            prefs.edit()
                .putString("${platform}_last_ignored_notice", "$stamp $preview（无金额，已忽略）".take(90))
                .apply()
            return
        }
        prefs.edit()
            .putString("${platform}_last_notification_preview", preview.ifBlank { "（系统未提供可读文本，仅收到通知）" })
            .apply()

        val now = System.currentTimeMillis()
        val current = fingerprint(text)
        val lastFingerprint = prefs.getString("${platform}_last_dispatch_fingerprint", "").orEmpty()
        val lastAt = prefs.getLong("${platform}_last_dispatch_at", 0L)
        // "true" also covers "still in flight", which keeps a double delivery off the wire.
        val lastMatched = prefs.getBoolean("${platform}_last_dispatch_matched", true)
        val gap = now - lastAt

        val sameNotice = lastAt > 0 && current == lastFingerprint
        // A previous miss may simply mean the order did not exist yet: let the re-post
        // through immediately instead of swallowing the retry.
        if (sameNotice && lastMatched && gap < MERGE_WINDOW_MS) {
            prefs.edit().putString("${platform}_last_parse_result",
                "已识别金额 ¥$amount（同一条通知重复推送，已合并）").apply()
            return
        }
        prefs.edit().putString("${platform}_last_dispatch_fingerprint", current)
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
