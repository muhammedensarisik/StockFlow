package com.stockflow.app.data

import androidx.room.withTransaction
import com.stockflow.app.data.local.CategoryEntity
import com.stockflow.app.data.local.ProductEntity
import com.stockflow.app.data.local.StockFlowDatabase
import com.stockflow.app.data.local.StockMovementEntity
import com.stockflow.app.domain.MovementKind
import com.stockflow.app.domain.MovementType
import com.stockflow.app.domain.StockMode
import com.stockflow.app.domain.StockRuleViolation
import com.stockflow.app.domain.StockRules
import com.stockflow.app.domain.SyncState
import java.util.UUID

class StockRepository(
    private val database: StockFlowDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = database.stockDao()
    val products = dao.observeProducts()
    val categories = dao.observeCategories()
    val movements = dao.observeMovements()
    val discrepancies = dao.observeDiscrepancies()

    suspend fun createCategory(name: String): String = database.withTransaction {
        val normalized = checkedName(name)
        if (dao.findCategory(normalized) != null) {
            throw StockRuleViolation("Bu kategori zaten var.")
        }
        val category = CategoryEntity(UUID.randomUUID().toString(), normalized, System.currentTimeMillis())
        dao.insertCategory(category)
        category.id
    }

    suspend fun saveProduct(
        id: String?,
        name: String,
        categoryId: String?,
        settings: QuotaSettings? = null,
    ): String = database.withTransaction {
        val normalized = checkedName(name)
        settings?.validate()
        if (categoryId != null && dao.getCategory(categoryId) == null) {
            throw StockRuleViolation("Kategori bulunamadı.")
        }
        val now = System.currentTimeMillis()
        if (id == null) {
            val s = settings ?: QuotaSettings()
            val product = ProductEntity(UUID.randomUUID().toString(), normalized, categoryId, now,
                offlineHours = s.offlineHours, maxOutPerHour = s.maxOutPerHour, reservePct = s.reservePct)
            dao.insertProduct(product)
            product.id
        } else {
            val existing = dao.getProduct(id) ?: throw StockRuleViolation("Ürün bulunamadı.")
            val s = settings ?: QuotaSettings(existing.offlineHours, existing.maxOutPerHour, existing.reservePct)
            dao.updateProduct(existing.copy(name = normalized, categoryId = categoryId,
                offlineHours = s.offlineHours, maxOutPerHour = s.maxOutPerHour, reservePct = s.reservePct,
                updatedAt = now, syncState = SyncState.PENDING))
            id
        }
    }

    suspend fun recordMovement(
        productId: String,
        type: MovementType,
        quantity: Long,
        note: String,
        movementId: String = UUID.randomUUID().toString(),
        kind: MovementKind = MovementKind.STANDARD,
    ): String = database.withTransaction {
        if (kind == MovementKind.COUNT) throw StockRuleViolation("Sayım düzeltmesini yalnızca sunucu oluşturur.")
        if (movementId.isBlank()) throw StockRuleViolation("İşlem kimliği boş olamaz.")
        val normalizedNote = note.trim()
        if (normalizedNote.length > 500) throw StockRuleViolation("Açıklama en fazla 500 karakter olabilir.")
        // A retry must reuse the original ID. A different user action gets a new ID.
        val previous = dao.getMovement(movementId)
        if (previous != null) {
            if (previous.productId != productId || previous.type != type ||
                previous.quantity != quantity || previous.note != normalizedNote || previous.kind != kind) {
                throw StockRuleViolation("Aynı işlem kimliği farklı içerikle kullanılamaz.")
            }
            return@withTransaction previous.id
        }
        val product = dao.getProduct(productId) ?: throw StockRuleViolation("Ürün bulunamadı.")
        val now = clock()
        // Reading stock, checking it, and inserting the movement are one transaction.
        if (type == MovementType.OUT && kind == MovementKind.PHYSICAL) {
            // The goods already left: record it even if the phone's numbers say there are not enough.
            StockRules.validateQuantity(quantity)
        } else {
            StockRules.validate(dao.getStock(productId), quantity, type)
        }
        if (type == MovementType.OUT && product.mode == StockMode.QUOTA) {
            val leaseValid = product.quotaExpiresAt != null && now < product.quotaExpiresAt
            StockRules.checkQuota(kind, quantity, product.quota - dao.getQuotaUsed(productId), leaseValid)
        }
        val movement = StockMovementEntity(movementId, productId, type, quantity,
            normalizedNote, now, kind = kind)
        dao.insertMovement(movement)
        movement.id
    }

    private fun checkedName(value: String): String {
        val name = value.trim()
        if (name.isEmpty() || name.length > 100) {
            throw StockRuleViolation("Ad 1–100 karakter arasında olmalı.")
        }
        return name
    }
}

data class QuotaSettings(val offlineHours: Int = 2, val maxOutPerHour: Int = 10, val reservePct: Int = 20) {
    fun validate() {
        if (offlineHours !in 1..72) throw StockRuleViolation("Çevrimdışı süre 1–72 saat olmalı.")
        if (maxOutPerHour !in 1..100_000) throw StockRuleViolation("Saatlik en fazla çıkış 1–100000 olmalı.")
        if (reservePct !in 0..90) throw StockRuleViolation("Rezerv yüzdesi 0–90 olmalı.")
    }
}
