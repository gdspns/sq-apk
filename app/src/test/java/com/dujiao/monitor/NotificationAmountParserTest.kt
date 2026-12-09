package com.dujiao.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Alipay cases mirror the v1.2.2 rule set (known-good on device), WeChat cases
 * mirror v1.2.4, plus platform isolation checks.
 */
class NotificationAmountParserTest {
    @Test fun parsesCommonAlipayReceiptFormats() {
        assertEquals("10.00", NotificationAmountParser.parse("支付宝到账 10 元", platform = "alipay"))
        assertEquals("18.88", NotificationAmountParser.parse("成功收款￥18.88", platform = "alipay"))
        assertEquals("0.01", NotificationAmountParser.parse("你有一笔 0.01 元的收款", platform = "alipay"))
        assertEquals("66.60", NotificationAmountParser.parse("人民币66.60已到账", platform = "alipay"))
    }

    @Test fun parsesRealAlipayNotificationWithBalanceTail() {
        val kw = "成功收款,支付宝到账,收款到账,你有一笔"
        val real = "你已成功收款0.18元（老顾客消费）已转入余额 查看今天有多少新老顾客>>"
        assertEquals("0.18", NotificationAmountParser.parse(real, kw, "alipay"))
        assertEquals("0.18", NotificationAmountParser.parse(real, platform = "alipay"))
        assertEquals("0.18", NotificationAmountParser.parse("你已成功收款0.18元 老顾客消费 已转入余额", kw, "alipay"))
        // custom prompt words must not block a clear receipt (the v1.2.2 hard gate did)
        assertEquals("0.18", NotificationAmountParser.parse(real, "支付宝到账通知", "alipay"))
    }

    @Test fun parsesGroupedAlipayNotifications() {
        val grouped = "支付宝 现在 你已成功收款0.10元（老顾客消费）已转入余额 你已成功收款0.18元（老顾客消费）已转入余额"
        assertEquals("0.10", NotificationAmountParser.parse(grouped, platform = "alipay"))
    }

    @Test fun ignoresUnrelatedAndOutgoingMessages() {
        assertNull(NotificationAmountParser.parse("付款成功 10.00 元", platform = "alipay"))
        assertNull(NotificationAmountParser.parse("账户余额 888.00 元", platform = "alipay"))
        assertNull(NotificationAmountParser.parse("微信 你有一条新的收款码待付款 12.00元", platform = "alipay"))
        assertNull(NotificationAmountParser.parse("已成功付款0.18元", platform = "alipay"))
    }

    @Test fun parsesCommonWechatReceiptFormats() {
        assertEquals("8.88", NotificationAmountParser.parse("微信支付 收款到账 8.88 元", platform = "wechat"))
        assertEquals("20.00", NotificationAmountParser.parse("微信收款助手 成功收款¥20.00", platform = "wechat"))
        assertEquals("18.88", NotificationAmountParser.parse("微信收款助手：微信支付收款18.88元", "微信支付收款,微信收款助手", "wechat"))
        assertEquals("18.88", NotificationAmountParser.parse("微信收款助手 9条消息 微信支付收款18.88元", "微信支付收款,收款到账,成功收款", "wechat"))
        assertEquals("18.88", NotificationAmountParser.parse("微信收款助手 9条消息：微信收款18.88元", "微信收款,微信收款助手", "wechat"))
        assertEquals("0.19", NotificationAmountParser.parse("[21条]微信收款助手: 微信支付收款0.19元(老顾客到店[朋友])", "微信支付收款,收款到账,成功收款", "wechat"))
    }

    @Test fun wechatNeverMistakesCountersForMoney() {
        assertNull(NotificationAmountParser.parse("微信收款助手 9条消息", platform = "wechat"))
        assertNull(NotificationAmountParser.parse("微信收款助手 9条消息", "微信收款,微信支付收款", "wechat"))
        assertNull(NotificationAmountParser.parse("微信 你有一条新的收款码待付款 12.00元", platform = "wechat"))
        // Whole numbers without 元 are not accepted on the WeChat channel.
        assertNull(NotificationAmountParser.parse("微信收款助手 9", platform = "wechat"))
    }

    @Test fun platformIsolationHoldsBothWays() {
        // Alipay accepts whole yuan without 元 (v1.2.2 behaviour) ...
        assertEquals("12.00", NotificationAmountParser.parse("支付宝到账12", platform = "alipay"))
        // ... while the same loose shape stays rejected on WeChat.
        assertNull(NotificationAmountParser.parse("支付宝到账12", platform = "wechat"))
        // A WeChat counter string is never money on either channel.
        assertNull(NotificationAmountParser.parse("微信收款助手 9条消息", platform = "alipay"))
    }

    @Test fun oneDecimalAmountIsNotDropped() {
        assertEquals("12.50", NotificationAmountParser.parse("支付宝到账12.5元", platform = "alipay"))
        assertEquals("0.30", NotificationAmountParser.parse("成功收款 0.3 元", platform = "alipay"))
    }

    @Test fun headlineKeepsOnlyTheReceiptSentence() {
        assertEquals("你已成功收款0.18元", NotificationAmountParser.headline(
            "你已成功收款0.18元（老顾客消费）已转入余额 查看今天有多少新老顾客>>", "alipay"))
        assertEquals("支付宝到账0.23元", NotificationAmountParser.headline("支付宝到账 0.23 元 本笔收款已入账", "alipay"))
        assertEquals("微信支付收款0.19元", NotificationAmountParser.headline(
            "[21条]微信收款助手: 微信支付收款0.19元(老顾客到店[朋友])", "wechat"))
        // A promo push has no receipt sentence, so a short prefix is shown instead.
        assertEquals("已转入余额查看今天有多少新老顾客>>", NotificationAmountParser.headline("已转入余额 查看今天有多少新老顾客>>", "alipay"))
    }

    @Test fun strongAmountIgnoresPaymentWordingOnTheSameScreen() {
        // An Alipay result page also shows "付款方", which the outgoing guard must not
        // treat as money leaving the account.
        assertEquals("0.19", NotificationAmountParser.strongAmount(
            "收款成功 你已成功收款0.19元 付款方 张三 收款时间 03:36"))
        assertEquals("0.19", NotificationAmountParser.strongAmount(
            NotificationAmountParser.headline("[24条]微信收款助手: 微信支付收款0.19元(老顾客到店[朋友])", "wechat")))
        assertNull(NotificationAmountParser.strongAmount("账户余额 888.00 元 付款方 张三"))
    }
}
