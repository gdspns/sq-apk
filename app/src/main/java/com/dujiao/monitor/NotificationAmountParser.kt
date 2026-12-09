package com.dujiao.monitor

import java.math.BigDecimal

object NotificationAmountParser {
    private val patterns = listOf(
        Regex("(?:到账|收款到账|成功收款)[^0-9]{0,16}(?:人民币|RMB|￥|¥)?\\s*([0-9]+(?:\\.[0-9]{1,2})?)"),
        Regex("(?:人民币|RMB|￥|¥)\\s*([0-9]+(?:\\.[0-9]{1,2})?)[^。；;]{0,16}(?:到账|收款成功)"),
        Regex("(?:一笔|收到)[^0-9]{0,8}(?:人民币|RMB|￥|¥)?\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*元?[^。；;]{0,12}(?:收款|到账)"),
    )

    fun parse(text: String, keywords: String = ""): String? {
        // WeChat commonly uses "微信收款 18.88元" while the notification title is
        // "微信收款助手". Exclude the title and require a decimal amount so unread
        // counts such as "9条消息" can never become a receipt amount.
        val safeWechatAmount = Regex("微信收款(?!助手)[^0-9]{0,6}([0-9]+\\.[0-9]{1,2})\\s*元").find(text)?.groupValues?.getOrNull(1)
        if (safeWechatAmount != null) {
            return runCatching { BigDecimal(safeWechatAmount).setScale(2).toPlainString() }.getOrNull()
        }
        // Alipay real notifications: "支付宝到账0.18元" or
        // "你已成功收款0.18元（老顾客消费）已转入余额...".
        // Match the verb-adjacent amount before the keyword gate so custom prompt
        // words and title/body spacing cannot block a clearly-phrased receipt.
        // Require "元" and a decimal to avoid matching "已转入余额" or unread counts.
        val safeAlipayAmount = Regex("(?:成功收款|支付宝到账|收款到账)[^0-9]{0,8}([0-9]+\\.[0-9]{1,2})\\s*元").find(text)?.groupValues?.getOrNull(1)
        if (safeAlipayAmount != null) {
            return runCatching { BigDecimal(safeAlipayAmount).setScale(2).toPlainString() }.getOrNull()
        }
        val configured = keywords.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (configured.isNotEmpty() && configured.none { text.contains(it, ignoreCase = true) }) return null
        if (configured.isEmpty() && !text.contains("到账") && !text.contains("收款")) return null
        val keywordPattern = configured.takeIf { it.isNotEmpty() }?.joinToString("|") { Regex.escape(it) }
        val configuredPattern = keywordPattern?.let {
            Regex("(?:$it)[^0-9]{0,20}(?:人民币|RMB|￥|¥)?\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*元?", RegexOption.IGNORE_CASE)
        }
        val value = configuredPattern?.find(text)?.groupValues?.getOrNull(1)
            ?: patterns.firstNotNullOfOrNull { it.find(text)?.groupValues?.getOrNull(1) } ?: return null
        return runCatching { BigDecimal(value).setScale(2).toPlainString() }.getOrNull()
    }
}
