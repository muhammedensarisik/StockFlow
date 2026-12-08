package com.stockflow.app.domain

enum class MovementType { IN, OUT }

/**
 * STANDARD: a sale or promise. The server may reject it when stock is short.
 * PHYSICAL: the goods already left the shelf. Never rejected; a shortage opens a discrepancy.
 * COUNT: correction after a shelf count, created by the server.
 */
enum class MovementKind { STANDARD, PHYSICAL, COUNT }

/** DISCREPANCY: a physical exit the server accepted, but the records could not cover all of it. */
enum class SyncState { PENDING, SYNCED, REJECTED, DISCREPANCY }

/** FREE: stock is above the threshold. QUOTA: each device may only use its own share. */
enum class StockMode { FREE, QUOTA }

class StockRuleViolation(message: String) : IllegalArgumentException(message)

object StockRules {
    const val MAX_STOCK = 1_000_000_000L
    const val HOUR_MS = 3_600_000L

    /**
     * Offline check for a sale in QUOTA mode. Within the quota the server never rejects it, so the
     * phone only blocks what it cannot promise. A physical exit is never blocked: it already happened.
     */
    fun checkQuota(kind: MovementKind, quantity: Long, quotaLeft: Long, leaseValid: Boolean) {
        if (kind != MovementKind.STANDARD) return
        if (!leaseValid) {
            throw StockRuleViolation("Kota süresi doldu. Satış için önce eşitleyin. Mal raftan çıktıysa \"Fiziksel çıkış\" seçin.")
        }
        if (quantity > quotaLeft) {
            throw StockRuleViolation("Kotanız yetmez (kalan $quotaLeft). Mal raftan çıktıysa \"Fiziksel çıkış\" seçin.")
        }
    }

    fun validateQuantity(quantity: Long) {
        if (quantity !in 1..MAX_STOCK) {
            throw StockRuleViolation("Miktar 1 ile 1.000.000.000 arasında tam sayı olmalı.")
        }
    }

    fun validate(currentStock: Long, quantity: Long, type: MovementType): Long {
        if (currentStock !in 0..MAX_STOCK) {
            throw StockRuleViolation("Stok kaydı tutarsız. İşlem durduruldu.")
        }
        validateQuantity(quantity)
        return when (type) {
            MovementType.IN -> {
                if (quantity > MAX_STOCK - currentStock) {
                    throw StockRuleViolation("Stok üst sınırı aşılamaz.")
                }
                currentStock + quantity
            }
            MovementType.OUT -> {
                if (quantity > currentStock) throw StockRuleViolation("Yetersiz stok.")
                currentStock - quantity
            }
        }
    }
}
