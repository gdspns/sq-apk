package com.dujiao.monitor

import android.app.Notification
import android.os.Bundle

/**
 * Collects every readable text field a notification may carry.
 *
 * The amount is not always in EXTRA_TEXT: Alipay switches between plain text,
 * BigText and InboxStyle (EXTRA_TEXT_LINES) depending on version and ROM, and
 * WeChat folded receipts are often MessagingStyle. Reading only title/text/bigText
 * makes a perfectly normal receipt look like an empty notification.
 */
object NotificationText {
    private const val EXTRA_TICKER = "android.tickerText"

    fun extract(extras: Bundle): String {
        val parts = LinkedHashSet<String>()
        fun add(value: CharSequence?) {
            val text = value?.toString()?.replace('\u00a0', ' ')?.trim().orEmpty()
            if (text.isNotEmpty()) parts += text
        }

        add(extras.getCharSequence(Notification.EXTRA_TITLE))
        add(extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
        add(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        runCatching { extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { add(it) } }
        messagingTexts(extras).forEach { add(it) }
        add(extras.getCharSequence(Notification.EXTRA_INFO_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))
        add(extras.getCharSequence(EXTRA_TICKER))

        return parts.joinToString(" ")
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
     * Raw key/value dump of a notification's extras. When Alipay uses a custom
     * RemoteViews layout the text is not in any standard field, and this dump is
     * the only way to see what the device actually delivered.
     */
    fun dump(extras: Bundle): String {
        if (extras.isEmpty) return "（extras 为空）"
        return extras.keySet().sorted().joinToString("\n") { key ->
            val value = runCatching { extras.get(key)?.toString() }.getOrNull().orEmpty()
                .replace(Regex("\\s+"), " ").trim()
            "$key = ${value.take(160)}"
        }.take(2000)
    }
}
