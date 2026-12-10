package com.ivy.sms.parser

import io.kotest.matchers.shouldBe
import org.junit.Test
import java.time.Instant

/** SMS dates are Addis Ababa wall-clock time (UTC+3) and must keep the time of day. */
class SmsDateTest {

    private fun parse(text: String) = SmsParseUtils.extractDateTime(text)

    @Test
    fun `telebirr dd-MM-yyyy keeps the time`() {
        parse("on 15/07/2026 17:22:47. Your") shouldBe Instant.parse("2026-07-15T14:22:47Z")
    }

    @Test
    fun `ISO style keeps the time`() {
        parse("on 2026-07-28 19:48:52 from") shouldBe Instant.parse("2026-07-28T16:48:52Z")
    }

    @Test
    fun `Dashen 12h clock`() {
        parse("on 15/07/2026 at 05:18:19 PM.") shouldBe Instant.parse("2026-07-15T14:18:19Z")
        parse("on 15/07/2026 at 05:18:19 AM.") shouldBe Instant.parse("2026-07-15T02:18:19Z")
    }

    @Test
    fun `single digit day and month`() {
        parse("on 5/8/2026 09:05:00.") shouldBe Instant.parse("2026-08-05T06:05:00Z")
    }

    @Test
    fun `M-PESA short year with Amharic separator`() {
        parse("በ18/7/26 በ9:39 PM ላይ") shouldBe Instant.parse("2026-07-18T18:39:00Z")
    }

    @Test
    fun `two SMS on the same day stay in order`() {
        val morning = parse("on 03/08/2026 08:00:00.")!!
        val evening = parse("on 03/08/2026 20:00:00.")!!
        (morning < evening) shouldBe true
    }

    @Test
    fun `impossible date gives null instead of a wrong date`() {
        parse("on 99/99/9999 99:99:99.") shouldBe null
    }
}
