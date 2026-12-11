package com.deeper.gamedesk.data.migration

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.GameDeskDatabase
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * TEMPORARY probe — delete before merging. 8.json carries the v7 identity hash as a
 * placeholder, so the migration tests fail identity verification until it carries
 * the real compiled v8 hash. This test prints that hash in its failure message —
 * CI's print-failing-tests step shows it — then update 8.json (identityHash and
 * the setupQueries INSERT) and delete this file.
 */
@RunWith(RobolectricTestRunner::class)
class IdentityHashProbeTest {

    @Test
    fun probeIdentityHash() {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            GameDeskDatabase::class.java,
        ).allowMainThreadQueries().build()
        val hash = db.openHelper.writableDatabase.query(
            "SELECT identity_hash FROM room_master_table WHERE id = 42",
        ).use { c ->
            check(c.moveToFirst())
            c.getString(0)
        }
        db.close()
        fail("PROBE v8 identity hash: $hash — put it in 8.json, then delete this test")
    }
}
