package de.kinderalltag.ui

import de.kinderalltag.domain.FAMILY_ZONE
import de.kinderalltag.domain.Occurrence
import de.kinderalltag.text.TextKey
import de.kinderalltag.text.text
import java.text.DateFormat
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Presentation only: database values remain ISO dates and minute-precision local times. */
internal class DateTimeFormats(val locale: Locale, clockFormat: DateFormat) {
    private val dates = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    private val fullDates = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)
    private val clock =
        (clockFormat.clone() as DateFormat).apply { timeZone = TimeZone.getTimeZone(FAMILY_ZONE) }

    fun date(value: LocalDate): String = dates.format(value)

    fun fullDate(value: LocalDate): String = fullDates.format(value)

    fun time(value: LocalTime): String =
        clock.format(
            Date.from(LocalDate.of(2000, 1, 1).atTime(value).atZone(FAMILY_ZONE).toInstant())
        )

    fun taskTime(occurrence: Occurrence): String =
        if (occurrence.allDay) text(TextKey.ALL_DAY) else time(occurrence.time)

    fun times(times: List<LocalTime>, allDay: Boolean, separator: String = " · "): String =
        (listOfNotNull(if (allDay) text(TextKey.ALL_DAY) else null) + times.map(::time))
            .joinToString(separator)

    fun timestamp(value: Instant): String =
        "${date(value.atZone(FAMILY_ZONE).toLocalDate())}, ${clock.format(Date.from(value))}"

    fun timeRange(start: LocalTime, end: LocalTime): String = "${time(start)}–${time(end)}"
}

internal fun resolveAppLocale(candidates: List<Locale>): Locale {
    val locale = candidates.firstOrNull { it.language in setOf("de", "en") } ?: Locale.GERMANY
    return if (locale.country.isNotEmpty()) locale
    else if (locale.language == "en") Locale.UK else Locale.GERMANY
}
