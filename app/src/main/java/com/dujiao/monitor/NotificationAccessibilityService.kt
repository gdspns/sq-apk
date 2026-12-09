package com.dujiao.monitor

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Fallback source for receipts the notification listener cannot read.
 *
 * Android builds the accessibility event for a notification from whatever the
 * notification actually renders, so it still carries the text when the app (Alipay)
 * uses a custom RemoteViews layout and leaves the standard extras empty.
 * Only notification events from the two payment apps are consumed.
 */
class NotificationAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) return
        val platform = when (event.packageName?.toString()) {
            "com.eg.android.AlipayGphone", "com.eg.android.AlipayGphoneAlipay" -> "alipay"
            "com.tencent.mm" -> "wechat"
            else -> return
        }
        val text = buildString {
            event.text.forEach { part -> if (!part.isNullOrBlank()) append(part).append(' ') }
            event.contentDescription?.let { if (it.isNotBlank()) append(it) }
        }.trim()
        if (text.isBlank()) return
        try {
            NotificationDispatcher.dispatch(applicationContext, platform, text, System.currentTimeMillis(), "a11y:$platform", "无障碍")
        } catch (t: Throwable) {
            NotificationDispatcher.recordError(applicationContext, platform, t)
        }
    }

    override fun onInterrupt() = Unit
}
