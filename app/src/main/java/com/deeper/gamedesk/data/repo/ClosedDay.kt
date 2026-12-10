package com.deeper.gamedesk.data.repo

import com.deeper.gamedesk.billing.BusinessDay
import com.deeper.gamedesk.data.db.GameDeskDatabase
import java.time.LocalDate
import java.time.ZoneId

/**
 * The business day a wall-clock instant falls on, in the device zone — the same zone the
 * reports screen closes days in. A posting is always dated by the instant it happened.
 */
internal fun businessDateOf(wallMillis: Long): LocalDate =
    BusinessDay.dateOf(wallMillis, ZoneId.systemDefault())

/** True when [date] already has a final closing. A closed day takes no new postings. */
internal suspend fun GameDeskDatabase.isClosedDay(date: LocalDate): Boolean =
    closingDao().forDate(date.toString()) != null
