package com.stockflow.app.data.local

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [CategoryEntity::class, ProductEntity::class, StockMovementEntity::class, DiscrepancyEntity::class],
    version = 3,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
)
@TypeConverters(RoomConverters::class)
abstract class StockFlowDatabase : RoomDatabase() {
    abstract fun stockDao(): StockDao
}
