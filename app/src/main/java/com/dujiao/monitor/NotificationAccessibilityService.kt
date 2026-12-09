package com.dujiao.monitor

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Fallback source for receipts the notification listener cannot read.
 *
 * Two paths, both limited to the two payment apps:
 *  - notification events: Android builds them from what the notification actually
 *    renders, so they carry the text even when the app (Alipay) uses a custom
 *    RemoteViews layout and leaves the standard extras empty;
 *  - window events: while the buyer stays inside Alipay/WeChat after paying, the
 *    system often does not post a receipt notification at all, and the result is only
 *    drawn on the in-app page. Reading that page is the only way to see the money.
 *
 * Only text that literally contains a receipt sentence is forwarded; everything else is
 * discarded without being stored.
 */
class NotificationAccessibilityService : AccessibilityService() {
    private val paymentPackages = mapOf(
        "com.eg.android.AlipayGphone" to "alipay",
        "com.eg.android.AlipayGphoneAlipay" to "alipay",
        "com.tencent.mm" to "wechat"
    )
    private var lastWindowScan = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val platform = paymentPackages[event.packageName?.toString() ?: return] ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                val text = buildString {
                    event.text.forEach { part -> if (!part.isNullOrBlank()) append(part).append(' ') }
                    event.contentDescription?.let { if (it.isNotBlank()) append(it) }
                }.trim()
                if (text.isBlank()) return
                dispatch(platform, text, "无障碍")
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val now = System.currentTimeMillis()
                if (now - lastWindowScan < 700) return
                lastWindowScan = now
                val screen = readScreenText() ?: return
                // An Alipay result page also says "付款方…", so only a literal receipt
                // sentence counts; anything else is thrown away immediately.
                val headline = NotificationAmountParser.headline(screen, platform)
                if (NotificationAmountParser.strongAmount(headline) == null) return
                dispatch(platform, headline, "无障碍界面")
            }
        }
    }

    private fun dispatch(platform: String, text: String, source: String) {
        try {
            NotificationDispatcher.dispatch(
                applicationContext, platform, text, System.currentTimeMillis(), "a11y:$platform", source
            )
        } catch (t: Throwable) {
            NotificationDispatcher.recordError(applicationContext, platform, t)
        }
    }

    /** Bounded walk over the visible page, so a deep list cannot stall the listener. */
    private fun readScreenText(): String? {
        val root: AccessibilityNodeInfo = rootInActiveWindow ?: return null
        val builder = StringBuilder()
        var budget = 120
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 12 || budget <= 0) return
            budget--
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let { builder.append(it).append(' ') }
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { builder.append(it).append(' ') }
            for (index in 0 until node.childCount) {
                if (budget <= 0) return
                walk(node.getChild(index), depth + 1)
            }
        }
        walk(root, 0)
        return builder.toString().trim().ifBlank { null }
    }

    override fun onInterrupt() = Unit
}
