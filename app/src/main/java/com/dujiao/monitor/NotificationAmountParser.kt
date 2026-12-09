package com.dujiao.monitor

import java.math.BigDecimal

object NotificationAmountParser {
    private val patterns = listOf(
        Regex("(?:到账|收款到账|成功收款)[^0-9]{0,16}(?:人民币|RMB|￥|¥)?\\s*([0-9]+(?:\\.[0-9]{1,2})?)"),
        Regex("(?:人民币|RMB|￥|¥)\\s*([0-9]+(?:\\.[0-9]{1,2})?)[^。；;]{0,16}(?:到账|收款成功)"),
        Regex("(?:一笔|收到)[^0-9]{0,8}(?:人民币|RMB|￥|¥)?\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*元?[^。；;]{0,12}(?:收款|到账)"),
    )

    private fun normalize(value: String): String? =
        runCatching { BigDecimal(value).setScale(2).toPlainString() }.getOrNull()

    fun parse(text: String, keywords: String = ""): String? {
        // WeChat: require a decimal and exclude the "微信收款助手" title so unread
        // counts such as "9条消息" can never become a receipt amount.
        val safeWechat = Regex("微信收款(?!助手)[^0-9]{0,6}([0-9]+\\.[0-9]{1,2})\\s*元").find(text)?.groupValues?.getOrNull(1)
        if (safeWechat != null) return normalize(safeWechat)

        // Strong receipt phrasing: match the amount right after an explicit receipt
        // verb, before any keyword gate, so custom prompt words and title/body
        // spacing cannot block it.
        val strongReceipt = Regex("(?:成功收款|支付宝到账|收款到账|已收款)[^0-9]{0,20}(?:人民币|RMB|￥|¥)?\\s*([0-9]+\\.[0-9]{1,2})\\s*元?")
            .find(text)?.groupValues?.getOrNull(1)
        if (strongReceipt != null) return normalize(strongReceipt)

        // Outgoing payments must never be treated as a receipt (check before the
        // loose fallback below).
        if (text.contains("付款") || text.contains("转出") || text.contains("支出")) return null

        // Loose fallback: if the notification looks like a receipt, take the first
        // decimal amount regardless of exact wording / configured keywords.
        val looksLikeReceipt = text.contains("收款") || text.contains("到账") || text.contains("已收") || text.contains("收到")
        if (looksLikeReceipt) {
            val first = Regex("([0-9]+\\.[0-9]{1,2})\\s*元?").find(text)?.groupValues?.getOrNull(1)
            if (first != null) return normalize(first)
        }

        // Original keyword-based logic from v1.2.2 (kept as a last resort).
        val configured = keywords.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (configured.isNotEmpty() && configured.none { text.contains(it, ignoreCase = true) }) return null
        if (configured.isEmpty() && !text.contains("到账") && !text.contains("收款")) return null
        val keywordPattern = configured.takeIf { it.isNotEmpty() }?.joinToString("|") { Regex.escape(it) }
        val configuredPattern = keywordPattern?.let {
            Regex("(?:$it)[^0-9]{0,20}(?:人民币|RMB|￥|¥)?\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*元?", RegexOption.IGNORE_CASE)
        }
        val value = configuredPattern?.find(text)?.groupValues?.getOrNull(1)
            ?: patterns.firstNotNullOfOrNull { it.find(text)?.groupValues?.getOrNull(1) } ?: return null
        return normalize(value)
    }
}
