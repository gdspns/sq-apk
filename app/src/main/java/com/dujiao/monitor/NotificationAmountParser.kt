package com.dujiao.monitor

import java.math.BigDecimal
import java.math.RoundingMode

object NotificationAmountParser {
    // Amounts with a decimal part; the loose stage requires it so unread counters
    // ("9条消息") can never be mistaken for money.
    private val decimalAmount = "([0-9]{1,9}\\.[0-9]{1,2})"
    // Strong phrasing may accept a whole number, but only when it is followed by
    // 元 — otherwise "微信收款助手 9条消息" becomes 9.00.
    private val strongAmount = "([0-9]{1,9}\\.[0-9]{1,2}|[0-9]{1,9}(?=\\s*元))"

    private val outgoingWords = listOf("付款", "转出", "支出", "已支付", "付款成功")
    private val notReceiptWords = listOf("收款码", "收款二维码", "二维码收款")

    private val strongVerbs = listOf(
        "成功收款", "收款成功", "支付宝到账", "收款到账", "已收款", "微信收款", "到账", "收款",
    )
    private val looseWords = listOf("收款", "到账", "已收", "收到")

    private fun normalize(value: String?): String? {
        if (value.isNullOrBlank()) return null
        // setScale(2) without a rounding mode throws on one-decimal amounts such as
        // "12.5", which silently turned valid receipts into "未识别".
        return runCatching { BigDecimal(value).setScale(2, RoundingMode.HALF_UP).toPlainString() }.getOrNull()
    }

    fun parse(text: String, keywords: String = ""): String? {
        if (text.isBlank()) return null
        val t = text.replace('\u00a0', ' ').replace(Regex("\\s+"), " ").trim()

        // Money leaving the account, or a payment QR request, is never a receipt.
        if (notReceiptWords.any { t.contains(it) }) return null
        if (outgoingWords.any { t.contains(it) }) return null

        // Stage 1 — explicit receipt phrasing. Runs before any keyword gate so a
        // customized prompt word or title/body spacing cannot block a clear receipt.
        for (verb in strongVerbs) {
            val found = Regex(Regex.escape(verb) + "[^0-9]{0,16}(?:人民币|RMB|￥|¥)?\\s*" + strongAmount)
                .find(t)?.groupValues?.getOrNull(1)
            val amount = normalize(found)
            if (amount != null) return amount
        }

        // Stage 2 — loose fallback: looks like a receipt, take the first decimal amount.
        if (looseWords.any { t.contains(it) }) {
            val found = Regex(decimalAmount).find(t)?.groupValues?.getOrNull(1)
            val amount = normalize(found)
            if (amount != null) return amount
        }

        // Stage 3 — configured keywords from the site backend (v1.2.2 behaviour).
        val configured = keywords.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (configured.isNotEmpty() && configured.none { t.contains(it, ignoreCase = true) }) return null
        if (configured.isEmpty() && !t.contains("到账") && !t.contains("收款")) return null
        if (configured.isNotEmpty()) {
            val group = configured.joinToString("|") { Regex.escape(it) }
            val found = Regex("(?:$group)[^0-9]{0,20}(?:人民币|RMB|￥|¥)?\\s*" + strongAmount, RegexOption.IGNORE_CASE)
                .find(t)?.groupValues?.getOrNull(1)
            val amount = normalize(found)
            if (amount != null) return amount
        }
        for (pattern in legacyPatterns) {
            val amount = normalize(pattern.find(t)?.groupValues?.getOrNull(1))
            if (amount != null) return amount
        }
        return null
    }

    private val legacyPatterns = listOf(
        Regex("(?:到账|收款到账|成功收款)[^0-9]{0,16}(?:人民币|RMB|￥|¥)?\\s*$strongAmount"),
        Regex("(?:人民币|RMB|￥|¥)\\s*$strongAmount[^。；;]{0,16}(?:到账|收款成功)"),
        Regex("(?:一笔|收到)[^0-9]{0,8}(?:人民币|RMB|￥|¥)?\\s*$strongAmount\\s*元?[^。；;]{0,12}(?:收款|到账)"),
    )
}
