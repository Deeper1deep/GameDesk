package com.deeper.gamedesk.data.migration

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.GameDeskDatabase
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * TEMPORARY probe: 9.json currently carries the v8 identity hash as a
 * placeholder. This test builds the real v9 database, reads the hash Room
 * computed for the v9 entities, and fails with it in the message so CI
 * reveals the value. Put it in 9.json (identityHash + setupQueries INSERT),
 * then delete this test.
 */
@RunWith(RobolectricTestRunner::class)
class IdentityHashProbeTest {

    @Test
    fun probeV9IdentityHash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, GameDeskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val hash = db.openHelper.writableDatabase
            .query("SELECT identity_hash FROM room_master_table WHERE id = 42", emptyArray())
            .use { cursor ->
                check(cursor.moveToFirst()) { "room_master_table has no identity row" }
                cursor.getString(0)
            }
        db.close()
        throw AssertionError("PROBE v9 identity hash: $hash — put it in 9.json, then delete this test")
    }
}
