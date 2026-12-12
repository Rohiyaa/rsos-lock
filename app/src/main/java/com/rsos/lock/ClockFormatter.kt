package com.rsos.lock

import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Formats lock-screen clock and date strings in 12-hour or 24-hour mode.
 */
object ClockFormatter {

    fun formatClockText(
        date: Date,
        use24Hour: Boolean,
        locale: Locale = Locale.getDefault()
    ): String {
        if (use24Hour) {
            return SimpleDateFormat("HH:mm", locale).format(date)
        }
        val raw = SimpleDateFormat("h:mm a", locale).format(date)
        val spaceIndex = raw.indexOf(' ')
        return if (spaceIndex in 1 until raw.length - 1) {
            raw.substring(0, spaceIndex + 1) + raw.substring(spaceIndex + 1).uppercase(locale)
        } else {
            raw
        }
    }

    fun formatDateText(
        date: Date,
        locale: Locale = Locale.getDefault()
    ): String {
        return SimpleDateFormat("EEEE, MMM d", locale).format(date)
    }

    fun formatStyledClock(
        date: Date,
        use24Hour: Boolean,
        locale: Locale = Locale.getDefault()
    ): CharSequence {
        val text = formatClockText(date, use24Hour, locale)
        if (use24Hour) return text

        val spaceIndex = text.indexOf(' ')
        if (spaceIndex <= 0 || spaceIndex >= text.length - 1) return text

        return SpannableString(text).apply {
            setSpan(
                RelativeSizeSpan(0.36f),
                spaceIndex,
                text.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }
}
