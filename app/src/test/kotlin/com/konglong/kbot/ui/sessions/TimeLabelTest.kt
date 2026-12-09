package com.konglong.kbot.ui.sessions

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class TimeLabelTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()
    private val now = at(2026, 12, 9, 15, 30)

    @Test fun `一分钟内是刚刚`() = assertEquals("刚刚", formatSessionTime(now, now - 30_000, zone))

    @Test fun `时钟回拨时也显示刚刚`() = assertEquals("刚刚", formatSessionTime(now, now + 5_000, zone))

    @Test fun `一小时内显示分钟`() = assertEquals("12分钟前", formatSessionTime(now, now - 12 * 60_000, zone))

    @Test fun `当天显示时分`() = assertEquals("09:05", formatSessionTime(now, at(2026, 12, 9, 9, 5), zone))

    @Test fun `昨天`() = assertEquals("昨天", formatSessionTime(now, at(2026, 12, 8, 23, 59), zone))

    @Test fun `今年更早显示月日`() = assertEquals("3月2日", formatSessionTime(now, at(2026, 3, 2, 8, 0), zone))

    @Test fun `跨年显示年份`() = assertEquals("2025年12月31日", formatSessionTime(now, at(2025, 12, 31, 8, 0), zone))

    @Test fun `过了零点但不足一天算昨天`() = assertEquals("昨天", formatSessionTime(at(2026, 12, 9, 0, 10), at(2026, 12, 8, 22, 0), zone))
}
