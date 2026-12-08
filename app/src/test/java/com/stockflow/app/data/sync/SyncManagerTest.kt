package com.stockflow.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.stockflow.app.data.StockRepository
import com.stockflow.app.data.local.StockFlowDatabase
import com.stockflow.app.data.remote.StockApi
import com.stockflow.app.domain.MovementKind
import com.stockflow.app.domain.MovementType
import com.stockflow.app.domain.StockMode
import com.stockflow.app.domain.StockRuleViolation
import com.stockflow.app.domain.SyncState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = android.app.Application::class)
class SyncManagerTest {
    private lateinit var database: StockFlowDatabase
    private lateinit var repository: StockRepository
    private lateinit var server: MockWebServer
    private lateinit var sync: SyncManager

    @Before fun setup() {
        val context: Context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, StockFlowDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = StockRepository(database)
        server = MockWebServer().apply { start() }
        sync = SyncManager(database.stockDao(), StockApi.create(server.url("/").toString()))
    }

    @After fun teardown() {
        server.shutdown()
        database.close()
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // Every successful sync ends with the quota refresh and the discrepancy list.
    private fun enqueueRefresh(states: String = "[]", discrepancies: String = "[]") {
        server.enqueue(json(states))
        server.enqueue(json(discrepancies))
    }

    private suspend fun productWithOneEntry(): Pair<String, String> {
        val productId = repository.saveProduct(null, "Vida", null)
        val movementId = repository.recordMovement(productId, MovementType.IN, 5, "", "m-1")
        return productId to movementId
    }

    @Test fun `accepted movement becomes SYNCED and server stock is stored`() = runBlocking {
        val productId = repository.saveProduct(null, "Vida", null)
        repository.recordMovement(productId, MovementType.IN, 10, "", "m-1")
        server.enqueue(json("""{"id":"$productId","server_stock":0}"""))
        server.enqueue(json("""{"id":"m-1","status":"ACCEPTED","reason":null,"server_stock":10}"""))
        enqueueRefresh()

        assertEquals(SyncOutcome.SUCCESS, sync.syncOnce())

        val movement = repository.movements.first().single()
        assertEquals(SyncState.SYNCED, movement.syncState)
        val product = repository.products.first().single()
        assertEquals(10L, product.serverStock)
        assertEquals(0L, product.pendingCount)
        // Product is sent before its movement, and the movement keeps the phone's ID.
        assertEquals("/products/$productId", server.takeRequest().path)
        val sent = server.takeRequest()
        assertEquals("/movements", sent.path)
        assertTrue(sent.body.readUtf8().contains("\"id\":\"m-1\""))
    }

    @Test fun `rejected movement is kept with its reason and no longer counts`() = runBlocking {
        val productId = repository.saveProduct(null, "Vida", null)
        repository.recordMovement(productId, MovementType.IN, 10, "", "m-in")
        repository.recordMovement(productId, MovementType.OUT, 7, "", "m-out")
        server.enqueue(json("""{"id":"$productId","server_stock":0}"""))
        server.enqueue(json("""{"id":"m-in","status":"ACCEPTED","server_stock":10}"""))
        // Another device sold first, so the server cannot accept this exit.
        server.enqueue(json("""{"id":"m-out","status":"REJECTED","reason":"Sunucuda yetersiz stok.","server_stock":2}"""))
        enqueueRefresh()

        sync.syncOnce()

        val rejected = repository.movements.first().first { it.id == "m-out" }
        assertEquals(SyncState.REJECTED, rejected.syncState)
        assertEquals("Sunucuda yetersiz stok.", rejected.rejectionReason)
        val product = repository.products.first().single()
        assertEquals(10L, product.stock)
        assertEquals(2L, product.serverStock)
    }

    @Test fun `no connection keeps everything PENDING and asks for retry`() = runBlocking {
        productWithOneEntry()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))

        assertEquals(SyncOutcome.RETRY, sync.syncOnce())
        assertEquals(SyncPhase.OFFLINE, sync.status.value.phase)
        assertTrue(repository.movements.first().all { it.syncState == SyncState.PENDING })
    }

    @Test fun `lost response makes the same movement arrive twice with the same ID`() = runBlocking {
        val productId = repository.saveProduct(null, "Vida", null)
        repository.recordMovement(productId, MovementType.IN, 10, "", "m-1")
        server.enqueue(json("""{"id":"$productId","server_stock":0}"""))
        // The server received the movement but the connection dropped before the answer.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(json("""{"id":"m-1","status":"ACCEPTED","server_stock":10,"replayed":true}"""))
        enqueueRefresh()

        // OkHttp silently resends the POST on a new connection. This is exactly the duplicate the
        // server's idempotency (same ID -> stored result) must absorb.
        assertEquals(SyncOutcome.SUCCESS, sync.syncOnce())

        assertEquals(5, server.requestCount)
        server.takeRequest() // product
        val first = server.takeRequest().body.readUtf8()
        val resent = server.takeRequest().body.readUtf8()
        assertEquals(first, resent)
        assertEquals(SyncState.SYNCED, repository.movements.first().single().syncState)
    }

    @Test fun `product edited during sync stays PENDING`() = runBlocking {
        val productId = repository.saveProduct(null, "Vida", null)
        database.stockDao().markProductSynced(productId, updatedAt = -1, serverStock = 0)
        assertEquals(1, database.stockDao().pendingProducts().size)
    }

    @Test fun `refresh stores the quota and the phone then enforces it offline`() = runBlocking {
        val productId = repository.saveProduct(null, "Vida", null)
        repository.recordMovement(productId, MovementType.IN, 10, "", "m-in")
        server.enqueue(json("""{"id":"$productId","server_stock":0}"""))
        server.enqueue(json("""{"id":"m-in","status":"ACCEPTED","server_stock":10}"""))
        enqueueRefresh("""[{"product_id":"$productId","server_stock":10,"mode":"QUOTA","threshold":40,
            "active_devices":2,"quota":4,"quota_expires_in":7200000,"offline_hours":2}]""")
        sync.syncOnce()

        val refresh = server.run { takeRequest(); takeRequest(); takeRequest() }
        assertEquals("/devices/test-device/refresh", refresh.path)
        val product = repository.products.first().single()
        assertEquals(StockMode.QUOTA, product.mode)
        assertEquals(4L, product.quota)

        // Offline now: 3 of the 4 are sold, then 2 more would go over the quota.
        repository.recordMovement(productId, MovementType.OUT, 3, "")
        val error = assertThrows(StockRuleViolation::class.java) {
            runBlocking { repository.recordMovement(productId, MovementType.OUT, 2, "") }
        }
        assertTrue(error.message!!.contains("kalan 1"))
        // Goods that already left the shelf are always recorded.
        repository.recordMovement(productId, MovementType.OUT, 2, "", kind = MovementKind.PHYSICAL)
        assertEquals(5L, repository.products.first().single().quotaUsed)
    }

    @Test fun `physical exit with a shortage becomes DISCREPANCY and the list is stored`() = runBlocking {
        val productId = repository.saveProduct(null, "Vida", null)
        repository.recordMovement(productId, MovementType.OUT, 3, "", "m-p", MovementKind.PHYSICAL)
        server.enqueue(json("""{"id":"$productId","server_stock":0}"""))
        server.enqueue(json("""{"id":"m-p","status":"DISCREPANCY","reason":"Kayıtlarda 3 adet eksik.","server_stock":0}"""))
        enqueueRefresh(discrepancies = """[{"id":"d1","product_id":"$productId","movement_id":"m-p",
            "shortage":3,"status":"OPEN","created_at":1,"counted":null}]""")

        assertEquals(SyncOutcome.SUCCESS, sync.syncOnce())

        assertEquals(SyncState.DISCREPANCY, repository.movements.first().single().syncState)
        assertEquals(1L, repository.products.first().single().openDiscrepancies)
        server.run { takeRequest() }
        assertTrue(server.takeRequest().body.readUtf8().contains("\"kind\":\"PHYSICAL\""))
    }

    @Test fun `count stores the correction and clears discrepancies`() = runBlocking {
        val productId = repository.saveProduct(null, "Vida", null)
        database.stockDao().replaceDiscrepancies(listOf(
            com.stockflow.app.data.local.DiscrepancyEntity("d1", productId, "m-p", 3, 1)))
        server.enqueue(json("""{"product_id":"$productId","server_stock":2,"delta":2,"movement_id":"c1","type":"IN"}"""))

        sync.count(productId, 2)

        val correction = repository.movements.first().single()
        assertEquals(MovementKind.COUNT, correction.kind)
        assertEquals(2L, correction.quantity)
        val product = repository.products.first().single()
        assertEquals(2L, product.serverStock)
        assertEquals(0L, product.openDiscrepancies)
        assertNull(repository.discrepancies.first().firstOrNull())
    }
}
