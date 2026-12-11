package com.deeper.gamedesk.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Sync state and paired peers (v10). Device-local: never backed up, never synced. */
@Dao
interface SyncStateDao {
    @Query("SELECT * FROM sync_state WHERE id = 1")
    suspend fun get(): SyncState?

    @Query("SELECT * FROM sync_state WHERE id = 1")
    fun observe(): Flow<SyncState?>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(state: SyncState)

    @Update
    suspend fun update(state: SyncState)
}

@Dao
interface SyncPeerDao {
    @Query("SELECT * FROM sync_peer ORDER BY paired_at")
    suspend fun all(): List<SyncPeer>

    @Query("SELECT * FROM sync_peer ORDER BY paired_at")
    fun observeAll(): Flow<List<SyncPeer>>

    @Query("SELECT * FROM sync_peer WHERE peer_device_id = :peerDeviceId")
    suspend fun get(peerDeviceId: String): SyncPeer?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(peer: SyncPeer)

    @Update
    suspend fun update(peer: SyncPeer)

    @Query("DELETE FROM sync_peer WHERE peer_device_id = :peerDeviceId")
    suspend fun delete(peerDeviceId: String)
}
