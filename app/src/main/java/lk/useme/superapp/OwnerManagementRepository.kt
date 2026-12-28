package lk.useme.superapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ManagedShop(
    val id: String,
    val name: String,
    val ownerName: String,
    val phone: String,
    val address: String,
    val status: String
)

data class AuditEvent(
    val action: String,
    val entityType: String,
    val entityId: String,
    val detail: String,
    val createdAt: String
)

data class ManagedProduct(
    val id: String,
    val name: String,
    val shopName: String,
    val priceLkr: String,
    val stock: Int,
    val status: String
)

data class ManagedOrder(
    val id: String,
    val orderCode: String,
    val customerName: String,
    val customerPhone: String,
    val deliveryAddress: String,
    val status: String,
    val subtotalLkr: String,
    val deliveryFeeLkr: String,
    val commissionLkr: String,
    val shopName: String
)

object OwnerManagementRepository {
    private val baseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun loadShops(token: String): List<ManagedShop> = withContext(Dispatchers.IO) {
        val rows = request(
            "GET",
            "shops?select=id,name,phone,address,status,profiles!shops_owner_id_fkey(full_name)&order=created_at.desc&limit=100",
            token
        ) as JSONArray
        (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            ManagedShop(
                id = row.optString("id"),
                name = row.optString("name"),
                ownerName = row.optJSONObject("profiles")?.optString("full_name").orEmpty(),
                phone = row.optString("phone"),
                address = row.optString("address"),
                status = row.optString("status")
            )
        }
    }

    suspend fun setShopStatus(shopId: String, status: String, token: String) =
        withContext(Dispatchers.IO) {
            require(status in setOf("approved", "suspended", "pending"))
            request(
                "PATCH",
                "shops?id=eq.$shopId",
                token,
                JSONObject().put("status", status)
            )
        }

    suspend fun loadAuditEvents(token: String): List<AuditEvent> = withContext(Dispatchers.IO) {
        val rows = request(
            "GET",
            "activity_logs?select=action,entity_type,entity_id,details,created_at&order=created_at.desc&limit=100",
            token
        ) as JSONArray
        (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val details = row.optJSONObject("details") ?: JSONObject()
            val detail = details.optString("order_code")
                .ifBlank { details.optString("status") }
                .ifBlank { details.optString("role") }
                .ifBlank { details.optString("stock") }
            AuditEvent(
                action = row.optString("action"),
                entityType = row.optString("entity_type"),
                entityId = row.optString("entity_id"),
                detail = detail,
                createdAt = row.optString("created_at")
            )
        }
    }

    suspend fun loadProducts(token: String): List<ManagedProduct> = withContext(Dispatchers.IO) {
        val rows = request(
            "GET",
            "products?select=id,name,price_lkr,stock,status,shops(name)&order=created_at.desc&limit=200",
            token
        ) as JSONArray
        (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            ManagedProduct(
                id = row.optString("id"),
                name = row.optString("name"),
                shopName = row.optJSONObject("shops")?.optString("name").orEmpty(),
                priceLkr = row.optString("price_lkr"),
                stock = row.optInt("stock"),
                status = row.optString("status")
            )
        }
    }

    suspend fun setProductStock(product: ManagedProduct, stock: Int, token: String) =
        withContext(Dispatchers.IO) {
            require(stock >= 0) { "Stock cannot be negative." }
            request(
                "PATCH",
                "products?id=eq.${product.id}",
                token,
                JSONObject()
                    .put("stock", stock)
                    .put("status", if (product.status == "archived") "archived" else if (stock == 0) "out_of_stock" else "active")
            )
        }

    suspend fun setProductStatus(product: ManagedProduct, status: String, token: String) =
        withContext(Dispatchers.IO) {
            require(status in setOf("active", "archived", "draft", "out_of_stock"))
            require(status != "active" || product.stock > 0) {
                "Add stock before making this product active."
            }
            request(
                "PATCH",
                "products?id=eq.${product.id}",
                token,
                JSONObject().put("status", status)
            )
        }

    suspend fun loadOrders(token: String): List<ManagedOrder> = withContext(Dispatchers.IO) {
        val rows = request(
            "GET",
            "orders?select=id,order_code,customer_name,customer_phone,delivery_address,status,subtotal_lkr,delivery_fee_lkr,commission_lkr,shops(name)&order=created_at.desc&limit=100",
            token
        ) as JSONArray
        (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            ManagedOrder(
                id = row.optString("id"),
                orderCode = row.optString("order_code"),
                customerName = row.optString("customer_name"),
                customerPhone = row.optString("customer_phone"),
                deliveryAddress = row.optString("delivery_address"),
                status = row.optString("status"),
                subtotalLkr = row.optString("subtotal_lkr"),
                deliveryFeeLkr = row.optString("delivery_fee_lkr"),
                commissionLkr = row.optString("commission_lkr"),
                shopName = row.optJSONObject("shops")?.optString("name").orEmpty()
            )
        }
    }

    suspend fun setOrderStatus(orderId: String, status: String, token: String) =
        withContext(Dispatchers.IO) {
            require(status in setOf("processing", "ready", "cancelled"))
            request(
                "POST",
                "rpc/staff_set_order_status",
                token,
                JSONObject().put("p_order_id", orderId).put("p_new_status", status)
            )
        }

    private fun request(
        method: String,
        path: String,
        token: String,
        body: JSONObject? = null
    ): Any {
        val connection = (URL("$baseUrl/rest/v1/$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Prefer", "return=representation")
            }
        }
        try {
            if (body != null) {
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching {
                    val json = JSONObject(response)
                    json.optString("message")
                        .ifBlank { json.optString("details") }
                        .ifBlank { json.optString("hint") }
                        .ifBlank { json.optString("code") }
                }.getOrDefault("")
                throw IllegalStateException(
                    detail.ifBlank { "Owner management request failed (HTTP $status)." }
                )
            }
            return when {
                response.trimStart().startsWith("[") -> JSONArray(response)
                response.trimStart().startsWith("{") -> JSONObject(response)
                else -> JSONObject()
            }
        } finally {
            connection.disconnect()
        }
    }
}
