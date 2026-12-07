package com.deeper.gamedesk.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.deeper.gamedesk.billing.TimeSource

/** The real clocks of the phone. */
class SystemTimeSource(context: Context) : TimeSource {
    private val resolver = context.applicationContext.contentResolver

    override fun wallMillis(): Long = System.currentTimeMillis()

    override fun elapsedMillis(): Long = SystemClock.elapsedRealtime()

    /** The phone's boot counter changes on every restart. -1 if the system does not expose it. */
    override fun bootId(): Long =
        Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1).toLong()
}
