package com.stockflow.app.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import java.util.concurrent.TimeUnit

interface StockApi {
    @PUT("categories/{id}")
    suspend fun putCategory(@Path("id") id: String, @Body body: CategoryDto)

    @PUT("products/{id}")
    suspend fun putProduct(@Path("id") id: String, @Body body: ProductDto): ProductResultDto

    @POST("movements")
    suspend fun postMovement(@Body body: MovementDto): MovementResultDto

    /** Registers this phone and returns, per product, its mode and quota until the next sync. */
    @POST("devices/{id}/refresh")
    suspend fun refresh(@Path("id") deviceId: String, @Body body: DeviceDto): List<ProductStateDto>

    @GET("discrepancies")
    suspend fun openDiscrepancies(): List<DiscrepancyDto>

    /** A shelf count: the counted amount becomes the stock and closes the product's discrepancies. */
    @POST("products/{id}/count")
    suspend fun count(@Path("id") productId: String, @Body body: CountDto): CountResultDto

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun create(baseUrl: String): StockApi {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
            return Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(StockApi::class.java)
        }

        fun errorDetail(error: HttpException): String? = runCatching {
            val body = error.response()?.errorBody()?.string() ?: return null
            json.parseToJsonElement(body).jsonObject["detail"]?.jsonPrimitive?.content
        }.getOrNull()
    }
}

@Serializable
data class CategoryDto(
    val name: String,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class ProductDto(
    val name: String,
    @SerialName("category_id") val categoryId: String?,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("offline_hours") val offlineHours: Int = 2,
    @SerialName("max_out_per_hour") val maxOutPerHour: Int = 10,
    @SerialName("reserve_pct") val reservePct: Int = 20,
)

@Serializable
data class ProductResultDto(
    val id: String,
    @SerialName("server_stock") val serverStock: Long,
    val applied: Boolean = true,
)

@Serializable
data class MovementDto(
    val id: String,
    @SerialName("product_id") val productId: String,
    val type: String,
    val quantity: Long,
    val note: String,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("device_id") val deviceId: String? = null,
    val kind: String = "STANDARD",
)

@Serializable
data class MovementResultDto(
    val id: String,
    val status: String,
    val reason: String? = null,
    @SerialName("server_stock") val serverStock: Long,
    val replayed: Boolean = false,
)

@Serializable
data class DeviceDto(val name: String)

@Serializable
data class ProductStateDto(
    @SerialName("product_id") val productId: String,
    @SerialName("server_stock") val serverStock: Long,
    val mode: String,
    val threshold: Long,
    @SerialName("active_devices") val activeDevices: Int,
    val quota: Long,
    @SerialName("quota_expires_in") val quotaExpiresIn: Long? = null,
)

@Serializable
data class DiscrepancyDto(
    val id: String,
    @SerialName("product_id") val productId: String,
    @SerialName("movement_id") val movementId: String,
    val shortage: Long,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class CountDto(val counted: Long)

@Serializable
data class CountResultDto(
    @SerialName("product_id") val productId: String,
    @SerialName("server_stock") val serverStock: Long,
    val delta: Long,
    @SerialName("movement_id") val movementId: String? = null,
    val type: String? = null,
)
