package com.deeper.gamedesk.billing

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Date logic for reports and closing. A session's revenue belongs to the day it ENDED,
 * so a session that crosses midnight is reported on the following day.
 */
object BusinessDay {

    fun dateOf(epochMillis: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()

    /** Revenue date of a completed session. */
    fun revenueDate(endedAtWallMillis: Long, zone: ZoneId): LocalDate = dateOf(endedAtWallMillis, zone)

    /** First millisecond of [date] (inclusive). DST-safe: uses the zone rules, not 24h arithmetic. */
    fun startOf(date: LocalDate, zone: ZoneId): Long =
        date.atStartOfDay(zone).toInstant().toEpochMilli()

    /** First millisecond of the day after [date] (exclusive end of [date]). */
    fun endExclusiveOf(date: LocalDate, zone: ZoneId): Long = startOf(date.plusDays(1), zone)
}
