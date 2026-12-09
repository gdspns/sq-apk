package com.dujiao.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationAmountParserTest {
    @Test fun parsesCommonAlipayReceiptFormats() {
        assertEquals("10.00", NotificationAmountParser.parse("支付宝到账 10 元"))
        assertEquals("18.88", NotificationAmountParser.parse("成功收款￥18.88"))
        assertEquals("0.01", NotificationAmountParser.parse("你有一笔 0.01 元的收款"))
        assertEquals("66.60", NotificationAmountParser.parse("人民币66.60已到账"))
    }

    @Test fun parsesRealAlipayNotificationWithBalanceTail() {
        val kw = "成功收款,支付宝到账,收款到账,你有一笔"
        val real = "你已成功收款0.18元（老顾客消费）已转入余额 查看今天有多少新老顾客>>"
        assertEquals("0.18", NotificationAmountParser.parse(real, kw))
        assertEquals("0.18", NotificationAmountParser.parse(real))
        // with title/body joined by the listener (extra spacing)
        assertEquals("0.18", NotificationAmountParser.parse("你已成功收款0.18元 老顾客消费 已转入余额", kw))
        // even if admin configured a non-matching prompt word
        assertEquals("0.18", NotificationAmountParser.parse(real, "支付宝到账通知"))
    }

    @Test fun parsesGroupedAlipayNotifications() {
        val grouped = "支付宝 现在 你已成功收款0.10元（老顾客消费）已转入余额 你已成功收款0.18元（老顾客消费）已转入余额 你已成功收款0.15元（老顾客消费）已转入余额"
        // grouped notification takes the first receipt; order matching still guards against wrong delivery
        assertEquals("0.10", NotificationAmountParser.parse(grouped))
    }

    @Test fun ignoresUnrelatedAndOutgoingMessages() {
        assertNull(NotificationAmountParser.parse("付款成功 10.00 元"))
        assertNull(NotificationAmountParser.parse("账户余额 888.00 元"))
        // WeChat non-receipt messages must never be turned into an amount
        assertNull(NotificationAmountParser.parse("微信收款助手 9条消息"))
        assertNull(NotificationAmountParser.parse("微信 你有一条新的收款码待付款 12.00元"))
    }

    @Test fun fallbackStillNeedsReceiptContext() {
        // "付款" (outgoing) is excluded even if it contains a decimal amount
        assertNull(NotificationAmountParser.parse("已成功付款0.18元"))
        // generic receipt wording without configured keywords still resolves
        assertEquals("0.18", NotificationAmountParser.parse("收到一笔0.18元"))
    }

    @Test fun parsesCommonWechatReceiptFormats() {
        assertEquals("8.88", NotificationAmountParser.parse("微信支付 收款到账 8.88 元"))
        assertEquals("20.00", NotificationAmountParser.parse("微信收款助手 成功收款¥20.00"))
        assertEquals("18.88", NotificationAmountParser.parse("微信收款助手：微信支付收款18.88元", "微信支付收款,微信收款助手"))
        assertEquals("18.88", NotificationAmountParser.parse("微信收款助手 9条消息 微信支付收款18.88元", "微信支付收款,收款到账,成功收款"))
        assertEquals("18.88", NotificationAmountParser.parse("微信收款助手 9条消息：微信收款18.88元", "微信收款,微信收款助手"))
        assertEquals("0.17", NotificationAmountParser.parse("[13条]微信收款助手：微信支付收款0.17元（老顾客到店[朋友]）", "微信收款,微信支付收款,收款到账,成功收款"))
    }

    @Test fun wholeYuanIsAcceptedOnlyWithYuanSuffix() {
        // A real receipt may omit decimals; unread counters must never qualify.
        assertEquals("12.00", NotificationAmountParser.parse("支付宝到账12元"))
        assertEquals("12.00", NotificationAmountParser.parse("支付宝到账 12 元"))
        assertNull(NotificationAmountParser.parse("微信收款助手 9条消息"))
        assertNull(NotificationAmountParser.parse("微信收款助手 9条消息", "微信收款,微信支付收款"))
    }

    @Test fun oneDecimalAmountIsNotDropped() {
        // BigDecimal.setScale(2) without a rounding mode used to throw here.
        assertEquals("12.50", NotificationAmountParser.parse("支付宝到账12.5元"))
        assertEquals("0.30", NotificationAmountParser.parse("成功收款 0.3 元"))
    }
}
