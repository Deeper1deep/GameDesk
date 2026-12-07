package com.deeper.gamedesk.data.repo

import com.deeper.gamedesk.data.db.SettingsDao
import com.deeper.gamedesk.data.db.ShopSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SettingsRepository(private val dao: SettingsDao) {
    /** Defaults are returned until the owner saves something, so no seed row is needed. */
    fun observe(): Flow<ShopSettings> = dao.observe().map { it ?: ShopSettings() }

    suspend fun current(): ShopSettings = dao.get() ?: ShopSettings()

    suspend fun save(settings: ShopSettings) = dao.upsert(settings.copy(id = 1))
}
