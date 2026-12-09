package com.deeper.gamedesk.ui.reports

import com.deeper.gamedesk.billing.BusinessDay
import java.time.LocalDate
import java.time.ZoneId

enum class PeriodMode { DAY, LAST_7_DAYS, MONTH, CUSTOM }

/**
 * Which period the reports screen shows. Every mode ends up as a day range [startDate, endDate],
 * so one report function serves them all. Pure logic (no Android) so it is unit tested.
 */
data class PeriodSelection(
    val mode: PeriodMode,
    /** The day the period is built around: the day itself, the last of the 7 days, or a day of the month. */
    val anchor: LocalDate,
    val customStart: LocalDate? = null,
    val customEnd: LocalDate? = null,
) {
    val startDate: LocalDate
        get() = when (mode) {
            PeriodMode.DAY -> anchor
            PeriodMode.LAST_7_DAYS -> anchor.minusDays(6)
            PeriodMode.MONTH -> anchor.withDayOfMonth(1)
            PeriodMode.CUSTOM -> customStart ?: anchor
        }

    val endDate: LocalDate
        get() = when (mode) {
            PeriodMode.DAY, PeriodMode.LAST_7_DAYS -> anchor
            PeriodMode.MONTH -> anchor.withDayOfMonth(1).plusMonths(1).minusDays(1)
            PeriodMode.CUSTOM -> customEnd ?: anchor
        }

    /** Start (inclusive) and end (exclusive) in epoch milliseconds, in the shop's time zone. */
    fun range(zone: ZoneId): Pair<Long, Long> =
        BusinessDay.startOf(startDate, zone) to BusinessDay.endExclusiveOf(endDate, zone)

    /** One step back (-1) or forward (+1). Never moves past [today]. A custom range does not move. */
    fun shifted(direction: Int, today: LocalDate): PeriodSelection {
        val moved = when (mode) {
            PeriodMode.DAY -> anchor.plusDays(direction.toLong())
            PeriodMode.LAST_7_DAYS -> anchor.plusDays(7L * direction)
            PeriodMode.MONTH -> anchor.plusMonths(direction.toLong())
            PeriodMode.CUSTOM -> return this
        }
        return copy(anchor = if (moved.isAfter(today)) today else moved)
    }

    /** True while the period has not yet reached [today], so there is a later one to show. */
    fun canGoForward(today: LocalDate): Boolean = mode != PeriodMode.CUSTOM && endDate.isBefore(today)

    fun withCustomRange(start: LocalDate, end: LocalDate): PeriodSelection {
        val first = if (end.isBefore(start)) end else start
        val last = if (end.isBefore(start)) start else end
        return copy(mode = PeriodMode.CUSTOM, customStart = first, customEnd = last)
    }
}
