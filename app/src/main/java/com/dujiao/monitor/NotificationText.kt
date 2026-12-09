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
        add(extras.getCharSequence(Notification.EXTRA_INFO_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))
        add(extras.getCharSequence(EXTRA_TICKER))

        return parts.joinToString(" ")
    }
}
