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

    @Test fun ignoresUnrelatedAndOutgoingMessages() {
        assertNull(NotificationAmountParser.parse("付款成功 10.00 元"))
        assertNull(NotificationAmountParser.parse("账户余额 888.00 元"))
    }
}
