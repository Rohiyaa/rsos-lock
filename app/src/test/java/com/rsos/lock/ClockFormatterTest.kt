package com.rsos.lock

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.Locale

class ClockFormatterTest {

    @Test
    fun `formats 24-hour and 12-hour clock strings accurately`() {
        val cal = Calendar.getInstance(Locale.US).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.DECEMBER)
            set(Calendar.DAY_OF_MONTH, 10)
            set(Calendar.HOUR_OF_DAY, 14)
            set(Calendar.MINUTE, 9)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        assertEquals("14:09", ClockFormatter.formatClockText(cal.time, use24Hour = true, locale = Locale.US))
        assertEquals("2:09 PM", ClockFormatter.formatClockText(cal.time, use24Hour = false, locale = Locale.US))

        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 5)
        assertEquals("00:05", ClockFormatter.formatClockText(cal.time, use24Hour = true, locale = Locale.US))
        assertEquals("12:05 AM", ClockFormatter.formatClockText(cal.time, use24Hour = false, locale = Locale.US))
    }
}
