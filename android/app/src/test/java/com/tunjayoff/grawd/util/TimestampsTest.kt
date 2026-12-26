package com.tunjayoff.grawd.util

import com.tunjayoff.grawd.ui.screens.formatRelativeTime
import com.tunjayoff.grawd.ui.theme.EnglishStrings
import com.tunjayoff.grawd.ui.theme.TurkishStrings
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimestampsTest {
    private val now = Instant.parse("2026-12-26T12:00:00Z")

    private fun age(raw: String) = formatRelativeTime(raw, now, EnglishStrings)

    @Test
    fun `reads what the workstation writes`() {
        val expected = Instant.parse("2025-01-31T10:00:00Z")
        for (raw in listOf("2025-01-31T10:00:00Z", "2025-01-31 10:00:00+00:00")) assertEquals(raw, expected, parseInstant(raw))
        assertEquals(Instant.parse("2000-01-01T00:00:00Z"), parseInstant("2000-01-01T00:00:00Z"))
    }

    @Test
    fun `a time before there was agy means never`() {
        for (raw in listOf("0001-01-01T00:00:00Z", "0001-01-01 00:00:00+00:00", "1970-01-01T00:00:00Z", "1999-12-31T23:59:59Z", "", " ", "soon")) {
            assertNull(raw, parseInstant(raw))
        }
    }

    @Test
    fun `ages are told up to days, and not at all without a time`() {
        assertEquals("now", age("2026-12-26T11:59:30Z"))
        assertEquals("now", age("2026-12-26T12:03:00Z")) // The clock of the PC is ahead
        assertEquals("16m", age("2026-12-26 11:43:59.123456789+00:00"))
        assertEquals("3h", age("2026-12-26T09:00:00Z"))
        assertEquals("2d", age("2026-12-24T09:00:00Z"))
        assertEquals("2g", formatRelativeTime("2026-12-24T09:00:00Z", now, TurkishStrings))
        for (raw in listOf("0001-01-01T00:00:00Z", "0001-01-01 00:00:00+00:00", "0001-01-01 00:00:00", "1970-01-01T00:00:00Z", "")) assertEquals(raw, "", age(raw))
        assertEquals("a form that nobody knows yet", "2026-12-26", age("2026-12-26 at noon"))
    }
}
