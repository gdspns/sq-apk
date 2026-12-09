package com.dujiao.monitor

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.security.MessageDigest

class AlipayNotificationService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.eg.android.AlipayGphone") return
        val e = sbn.notification.extras
        val text = listOf(e.getCharSequence(Notification.EXTRA_TITLE), e.getCharSequence(Notification.EXTRA_TEXT), e.getCharSequence(Notification.EXTRA_BIG_TEXT)).filterNotNull().joinToString(" ")
        val amount = NotificationAmountParser.parse(text) ?: return
        val eventId = MessageDigest.getInstance("SHA-256").digest("${sbn.key}|${sbn.postTime}|$amount".toByteArray()).joinToString("") { "%02x".format(it) }
        ReceiptUploader(applicationContext).enqueue(eventId, amount, sbn.postTime)
    }
}
