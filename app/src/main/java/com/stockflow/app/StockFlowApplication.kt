package com.stockflow.app

import android.app.Application
import android.os.Build
import androidx.room.Room
import com.stockflow.app.data.StockRepository
import com.stockflow.app.data.local.StockFlowDatabase
import com.stockflow.app.data.remote.StockApi
import com.stockflow.app.data.sync.SyncManager
import com.stockflow.app.data.sync.SyncScheduler

class StockFlowApplication : Application() {
    val database: StockFlowDatabase by lazy {
        Room.databaseBuilder(this, StockFlowDatabase::class.java, "stockflow.db").build()
    }
    val repository: StockRepository by lazy { StockRepository(database) }
    val syncManager: SyncManager by lazy {
        SyncManager(database.stockDao(), StockApi.create(BuildConfig.SYNC_BASE_URL), deviceId, Build.MODEL ?: "Cihaz")
    }

    /** Created once at first launch and kept: the server hands out quotas per device. */
    val deviceId: String by lazy {
        val prefs = getSharedPreferences("stockflow", MODE_PRIVATE)
        prefs.getString("device_id", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }
    }
    val syncScheduler: SyncScheduler by lazy { SyncScheduler(this, syncManager) }

    override fun onCreate() {
        super.onCreate()
        syncScheduler.request()
    }
}
