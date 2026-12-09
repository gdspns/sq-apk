package com.dujiao.monitor

import java.math.BigDecimal

object NotificationAmountParser {
    private val patterns = listOf(
        Regex("(?:到账|收款到账|成功收款)[^0-9]{0,16}(?:人民币|RMB|￥|¥)?\\s*([0-9]+(?:\\.[0-9]{1,2})?)"),
        Regex("(?:人民币|RMB|￥|¥)\\s*([0-9]+(?:\\.[0-9]{1,2})?)[^。；;]{0,16}(?:到账|收款成功)"),
        Regex("(?:一笔|收到)[^0-9]{0,8}(?:人民币|RMB|￥|¥)?\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*元?[^。；;]{0,12}(?:收款|到账)"),
    )

    fun parse(text: String, keywords: String = ""): String? {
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
