package com.dujiao.monitor

import android.app.Notification
import android.os.Bundle
import android.widget.RemoteViews

/**
 * Collects every readable text field a notification may carry.
 *
 * Alipay no longer puts the amount in EXTRA_TEXT: current builds render the
 * receipt with a custom RemoteViews layout, so extras may contain nothing but
 * android.appInfo. The text then only exists inside the layout's actions, which
 * this object reads reflectively. WeChat keeps using standard text fields.
 */
object NotificationText {
    private const val EXTRA_TICKER = "android.tickerText"

    fun extract(extras: Bundle): String {
        val parts = LinkedHashSet<String>()
        collectFromExtras(extras, parts)
        return parts.joinToString(" ")
    }

    /** Full extraction from a live notification: extras + ticker + custom layout. */
    fun extract(notification: Notification): String {
        val parts = LinkedHashSet<String>()
        runCatching { notification.extras?.let { collectFromExtras(it, parts) } }
        add(parts, notification.tickerText)
        remoteViewTexts(notification).forEach { add(parts, it) }
        return parts.joinToString(" ")
    }

    private fun add(parts: MutableSet<String>, value: CharSequence?) {
        val text = value?.toString()?.replace('\u00a0', ' ')?.trim().orEmpty()
        if (text.isNotEmpty()) parts += text
    }

    private fun collectFromExtras(extras: Bundle, parts: MutableSet<String>) {
        add(parts, extras.getCharSequence(Notification.EXTRA_TITLE))
        add(parts, extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
        add(parts, extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        add(parts, extras.getCharSequence(Notification.EXTRA_TEXT))
        add(parts, extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        runCatching { extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { add(parts, it) } }
        messagingTexts(extras).forEach { add(parts, it) }
        add(parts, extras.getCharSequence(Notification.EXTRA_INFO_TEXT))
        add(parts, extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))
        add(parts, extras.getCharSequence(EXTRA_TICKER))
    }

    /** MessagingStyle notifications (folded chats, some receipts) keep text per message. */
    @Suppress("DEPRECATION")
    private fun messagingTexts(extras: Bundle): List<CharSequence> {
        val out = mutableListOf<CharSequence>()
        runCatching {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.forEach { item ->
                if (item is Bundle) {
                    item.getCharSequence("text")?.let { out += it }
                    item.getCharSequence("sender")?.let { out += it }
                }
            }
        }
        runCatching { extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.let { out += it } }
        return out
    }

    /**
     * Reads text out of the notification's custom layout. RemoteViews stores every
     * setText(...) call as a ReflectionAction holding the literal value, so the
     * layout can be read without inflating it (which would need Alipay's context).
     */
    @Suppress("UNCHECKED_CAST")
    fun remoteViewTexts(notification: Notification): List<CharSequence> {
        val out = mutableListOf<CharSequence>()
        val layouts = mutableListOf<RemoteViews>()
        runCatching { notification.contentView?.let { layouts += it } }
        runCatching { notification.bigContentView?.let { layouts += it } }
        for (layout in layouts) {
            runCatching {
                val actionsField = RemoteViews::class.java.getDeclaredField("mActions")
                actionsField.isAccessible = true
                val actions = actionsField.get(layout) as? List<Any?> ?: return@runCatching
                for (action in actions) {
                    if (action == null) continue
                    runCatching {
                        if (!action.javaClass.name.contains("ReflectionAction")) return@runCatching
                        val methodField = action.javaClass.getDeclaredField("mMethodName").apply { isAccessible = true }
                        val valueField = action.javaClass.getDeclaredField("mValue").apply { isAccessible = true }
                        val method = methodField.get(action) as? String
                        val value = valueField.get(action)
                        if (method != null && method.contains("setText") && value is CharSequence) {
                            val text = value.toString().trim()
                            if (text.isNotEmpty()) out += text
                        }
                    }
                }
            }
        }
        return out
    }

    /** Raw dump of everything a notification carries, for on-device diagnosis. */
    fun dump(notification: Notification): String {
        val extras = notification.extras ?: Bundle()
        val builder = StringBuilder(dump(extras))
        val ticker = notification.tickerText?.toString().orEmpty().trim()
        if (ticker.isNotEmpty()) builder.append("\ntickerText = ${ticker.take(160)}")
        val layoutTexts = remoteViewTexts(notification)
        builder.append("\nremoteViews = ").append(
            if (layoutTexts.isEmpty()) "（未取到文本）" else layoutTexts.joinToString(" | ").take(800)
        )
        return builder.toString().take(2400)
    }

    fun dump(extras: Bundle): String {
        if (extras.isEmpty) return "（extras 为空）"
        return extras.keySet().sorted().joinToString("\n") { key ->
            val value = runCatching { extras.get(key)?.toString() }.getOrNull().orEmpty()
                .replace(Regex("\\s+"), " ").trim()
            "$key = ${value.take(160)}"
        }.take(2000)
    }
}
