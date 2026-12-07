package com.deeper.gamedesk.testutil

import com.deeper.gamedesk.billing.TimeSource

/** A clock the test moves by hand. Both clocks advance together unless a test says otherwise. */
class FakeTimeSource(
    var wall: Long = 1_800_000_000_000L,
    var elapsed: Long = 10_000_000L,
    var boot: Long = 1L,
) : TimeSource {
    override fun wallMillis(): Long = wall

    override fun elapsedMillis(): Long = elapsed

    override fun bootId(): Long = boot

    fun advanceMinutes(minutes: Long) = advanceMillis(minutes * 60_000L)

    fun advanceMillis(ms: Long) {
        wall += ms
        elapsed += ms
    }
}
