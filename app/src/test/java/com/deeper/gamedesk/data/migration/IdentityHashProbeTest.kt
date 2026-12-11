package com.deeper.gamedesk.data.migration

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.GameDeskDatabase
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * TEMPORARY probe: 10.json currently carries the v9 identity hash as a
 * placeholder. This test builds the real v10 database, reads the hash Room
 * computed for the v10 entities, and fails with it in the message so CI
 * reveals the value. Put it in 10.json (identityHash + setupQueries INSERT),
 * then delete this test.
 */
@RunWith(RobolectricTestRunner::class)
class IdentityHashProbeTest {

    @Test
    fun probeV10IdentityHash() {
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
        throw AssertionError("PROBE v10 identity hash: $hash — put it in 10.json, then delete this test")
    }
}
