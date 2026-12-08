package com.stockflow.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.stockflow.app.domain.MovementKind
import com.stockflow.app.domain.MovementType
import com.stockflow.app.domain.StockMode
import com.stockflow.app.domain.SyncState

@Entity(tableName = "categories", indices = [Index(value = ["name"], unique = true)])
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val updatedAt: Long,
    val syncState: SyncState = SyncState.PENDING,
)

@Entity(
    tableName = "products",
    foreignKeys = [ForeignKey(
        entity = CategoryEntity::class,
        parentColumns = ["id"], childColumns = ["categoryId"],
        onDelete = ForeignKey.RESTRICT,
    )],
    indices = [Index("categoryId")],
)
data class ProductEntity(
    @PrimaryKey val id: String,
    val name: String,
    val categoryId: String?,
    val updatedAt: Long,
    val syncState: SyncState = SyncState.PENDING,
    val serverStock: Long? = null,
    // Quota settings, entered by the manager and sent to the server with the product.
    @ColumnInfo(defaultValue = "2") val offlineHours: Int = 2,
    @ColumnInfo(defaultValue = "10") val maxOutPerHour: Int = 10,
    @ColumnInfo(defaultValue = "20") val reservePct: Int = 20,
    // What the server said at the last sync. Null mode = never synced: no quota rule yet.
    val mode: StockMode? = null,
    @ColumnInfo(defaultValue = "0") val quota: Long = 0,
    val quotaExpiresAt: Long? = null,
    val threshold: Long? = null,
    val refreshedAt: Long? = null,
)

@Entity(
    tableName = "stock_movements",
    foreignKeys = [ForeignKey(
        entity = ProductEntity::class,
        parentColumns = ["id"], childColumns = ["productId"],
        onDelete = ForeignKey.RESTRICT,
    )],
    indices = [Index("productId"), Index("syncState")],
)
data class StockMovementEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val type: MovementType,
    val quantity: Long,
    val note: String,
    val createdAt: Long,
    val syncState: SyncState = SyncState.PENDING,
    val rejectionReason: String? = null,
    @ColumnInfo(defaultValue = "STANDARD") val kind: MovementKind = MovementKind.STANDARD,
)

/** An open discrepancy from the server: a physical exit the records could not cover. */
@Entity(tableName = "discrepancies", indices = [Index("productId")])
data class DiscrepancyEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val movementId: String,
    val shortage: Long,
    val createdAt: Long,
)

data class ProductStock(
    val id: String,
    val name: String,
    val categoryId: String?,
    val categoryName: String?,
    val stock: Long,
    val pendingCount: Long,
    val serverStock: Long?,
    val offlineHours: Int,
    val maxOutPerHour: Int,
    val reservePct: Int,
    val mode: StockMode?,
    val quota: Long,
    val quotaExpiresAt: Long?,
    val threshold: Long?,
    val refreshedAt: Long?,
    // Quota already used by pending exits recorded since the last sync.
    val quotaUsed: Long,
    val openDiscrepancies: Long,
)

class RoomConverters {
    @TypeConverter fun typeToString(value: MovementType): String = value.name
    @TypeConverter fun stringToType(value: String): MovementType = MovementType.valueOf(value)
    @TypeConverter fun stateToString(value: SyncState): String = value.name
    @TypeConverter fun stringToState(value: String): SyncState = SyncState.valueOf(value)
    @TypeConverter fun kindToString(value: MovementKind): String = value.name
    @TypeConverter fun stringToKind(value: String): MovementKind = MovementKind.valueOf(value)
    @TypeConverter fun modeToString(value: StockMode?): String? = value?.name
    @TypeConverter fun stringToMode(value: String?): StockMode? = value?.let(StockMode::valueOf)
}
