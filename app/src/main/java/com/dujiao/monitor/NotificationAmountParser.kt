package com.dujiao.monitor

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Amount parser built from the two rule sets that are known to work on real devices:
 *
 *  - Alipay: the v1.2.2 patterns, kept verbatim (whole yuan allowed, 元 optional).
 *    v1.2.2 additionally required a configured keyword to be present ("hard gate");
 *    that gate is what broke once a site used custom prompt words, so here the
 *    keyword match is promoted to "try first" and the v1.2.2 patterns run
 *    regardless. That keeps the working behaviour without the blocking condition.
 *
 *  - WeChat: the v1.2.4 rule ("微信收款" but not "微信收款助手", decimal + 元), which
 *    is what keeps unread counters such as "9条消息" from becoming an amount.
 *
 * The two sets are isolated by platform, so an Alipay-style loose match can never
 * turn a WeChat chat notification into money.
 */
object NotificationAmountParser {
    private val decimalAmount = "([0-9]{1,9}\\.[0-9]{1,2})"
    // v1.2.2 accepted whole amounts and did not require 元.
    private val looseAmount = "([0-9]{1,9}(?:\\.[0-9]{1,2})?)"

    private val outgoingWords = listOf("付款", "转出", "支出", "已支付", "付款成功")
    private val notReceiptWords = listOf("收款码", "收款二维码", "二维码收款")
    private val looseWords = listOf("收款", "到账", "已收", "收到")

    // v1.2.2 — Alipay, verbatim.
    private val alipayLegacyPatterns = listOf(
        Regex("(?:到账|收款到账|成功收款)[^0-9]{0,16}(?:人民币|RMB|￥|¥)?\\s*$looseAmount"),
        Regex("(?:人民币|RMB|￥|¥)\\s*$looseAmount[^。；;]{0,16}(?:到账|收款成功)"),
        Regex("(?:一笔|收到)[^0-9]{0,8}(?:人民币|RMB|￥|¥)?\\s*$looseAmount\\s*元?[^。；;]{0,12}(?:收款|到账)"),
    )

    // v1.2.4 — WeChat, verbatim: decimal amount followed by 元, title excluded.
    private val wechatRule = Regex("微信收款(?!助手)[^0-9]{0,6}$decimalAmount\\s*元")
    private val wechatVerbs = listOf("微信支付收款", "收款到账", "成功收款", "已收款", "到账")

    private fun normalize(value: String?): String? {
        if (value.isNullOrBlank()) return null
        // setScale(2) without a rounding mode throws on one-decimal amounts ("12.5").
        return runCatching { BigDecimal(value).setScale(2, RoundingMode.HALF_UP).toPlainString() }.getOrNull()
    }

    private fun normalizeText(text: String) = text.replace('\u00a0', ' ').replace(Regex("\\s+"), " ").trim()

    fun parse(text: String, keywords: String = "", platform: String = "alipay"): String? {
        if (text.isBlank()) return null
        val t = normalizeText(text)

        // Money leaving the account, or a payment QR request, is never a receipt.
        if (notReceiptWords.any { t.contains(it) }) return null
        if (outgoingWords.any { t.contains(it) }) return null

        if (platform == "wechat") return parseWechat(t)

        // ---------- Alipay ----------
        // v1.2.2 keyword pattern, tried first but never used as a hard gate.
        val configured = keywords.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (configured.isNotEmpty()) {
            val group = configured.joinToString("|") { Regex.escape(it) }
            val found = Regex("(?:$group)[^0-9]{0,20}(?:人民币|RMB|￥|¥)?\\s*$looseAmount\\s*元?", RegexOption.IGNORE_CASE)
                .find(t)?.groupValues?.getOrNull(1)
            normalize(found)?.let { return it }
        }
        for (pattern in alipayLegacyPatterns) {
            normalize(pattern.find(t)?.groupValues?.getOrNull(1))?.let { return it }
        }
        // Last resort: receipt wording present, take the first decimal amount.
        if (looseWords.any { t.contains(it) }) {
            normalize(Regex(decimalAmount).find(t)?.groupValues?.getOrNull(1))?.let { return it }
        }
        return null
    }

    private fun parseWechat(t: String): String? {
        normalize(wechatRule.find(t)?.groupValues?.getOrNull(1))?.let { return it }
        for (verb in wechatVerbs) {
            val found = Regex(Regex.escape(verb) + "[^0-9]{0,16}(?:人民币|RMB|￥|¥)?\\s*$decimalAmount")
                .find(t)?.groupValues?.getOrNull(1)
            normalize(found)?.let { return it }
        }
        if (looseWords.any { t.contains(it) }) {
            normalize(Regex(decimalAmount).find(t)?.groupValues?.getOrNull(1))?.let { return it }
        }
        return null
    }

    // The one sentence that actually carries the money. Everything else Alipay/WeChat
    // append (promo lines, "老顾客到店[朋友]", credit-limit tips) is noise on a phone screen.
    private val alipayHeadline = Regex(
        "(?:你已|已)?\\s*(?:成功收款|收款到账|支付宝到账|已收款|到账|收到一笔)" +
            "[^0-9]{0,10}(?:人民币|RMB|￥|¥)?\\s*[0-9]{1,9}(?:\\.[0-9]{1,2})?\\s*元?"
    )
    private val wechatHeadline = Regex(
        "微信(?:支付)?收款(?!助手)[^0-9]{0,6}[0-9]{1,9}(?:\\.[0-9]{1,2})?\\s*元"
    )

    /**
     * Panel preview: the receipt sentence only, e.g. "你已成功收款0.23元".
     * Falls back to the first part of the raw text so a promo push is still readable.
     */
    fun headline(text: String, platform: String = "alipay"): String {
        val t = normalizeText(text)
        if (t.isBlank()) return ""
        val match = (if (platform == "wechat") wechatHeadline else alipayHeadline).find(t)?.value
        return (match ?: t.take(60)).replace(" ", "").trim()
    }

    // A receipt sentence with its amount, ignoring every other word on the screen.
    // Used for the on-screen path, where an Alipay result page also contains "付款方"
    // and "付款" — the outgoing guard would otherwise reject a genuine receipt.
    private val strongSentence = Regex(
        "(?:你已|已)?\\s*(?:成功收款|收款到账|支付宝到账|已收款|微信支付收款)" +
            "[^0-9]{0,10}(?:人民币|RMB|￥|¥)?\\s*$looseAmount\\s*元?"
    )

    fun strongAmount(text: String): String? {
        val t = normalizeText(text)
        return normalize(strongSentence.find(t)?.groupValues?.getOrNull(1))
    }
}
