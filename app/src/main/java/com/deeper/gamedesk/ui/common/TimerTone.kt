package com.deeper.gamedesk.ui.common

/** The last stretch of a planned session, in which its timer turns amber. */
const val TIMER_WARNING_MILLIS = 5 * 60_000L

/** The look of a session timer. Pure data so the rules can be unit tested without a screen. */
enum class TimerTone { NORMAL, WARNING, PAUSED, DONE, OVERTIME, IDLE }

/**
 * [remainingMillis] is null for an open-ended session (it only counts up) and zero or negative
 * once a planned session is over. A running session past its end is OVERTIME; one that sits at
 * or past its end without running is DONE.
 */
fun timerTone(
    remainingMillis: Long?,
    paused: Boolean,
    warningMillis: Long = TIMER_WARNING_MILLIS,
): TimerTone = when {
    remainingMillis == null -> if (paused) TimerTone.PAUSED else TimerTone.NORMAL
    remainingMillis < 0 && !paused -> TimerTone.OVERTIME
    remainingMillis <= 0 -> TimerTone.DONE
    paused -> TimerTone.PAUSED
    remainingMillis <= warningMillis -> TimerTone.WARNING
    else -> TimerTone.NORMAL
}
