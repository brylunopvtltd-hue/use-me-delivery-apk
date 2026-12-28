package lk.useme.superapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class CatalogueProduct(
    val id: String,
    val shopId: String,
    val shopName: String,
    val name: String,
    val description: String,
    val priceLkr: String,
    val stock: Int,
    val imageUrls: List<String>
)

data class WorkflowOrder(
    val id: String,
    val orderCode: String,
    val customerName: String,
    val customerPhone: String,
    val deliveryAddress: String,
    val status: String,
    val subtotalLkr: String,
    val deliveryFeeLkr: String,
    val items: List<String> = emptyList(),
    val deliveryOtp: String = ""
)

data class ResellerOrderRecord(
    val id: String,
    val orderCode: String,
    val status: String,
    val subtotalLkr: String,
    val deliveryFeeLkr: String,
    val commissionLkr: String,
    val createdAt: String
)

data class WorkHistoryRecord(
    val action: String,
    val entityType: String,
    val detail: String,
    val createdAt: String
)

data class CommissionRecord(
    val id: String,
    val orderCode: String,
    val amountLkr: String,
    val status: String
)

data class RiderDelivery(
    val id: String,
    val orderId: String,
    val status: String,
    val orderCode: String,
    val customerName: String,
    val customerPhone: String,
    val deliveryAddress: String
)

object RoleWorkflowRepository {
    private val baseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun loadCatalogue(token: String): List<CatalogueProduct> = withContext(Dispatchers.IO) {
        val rows = request(
            "GET",
            "products?select=id,shop_id,name,description,price_lkr,stock,shops(name),product_images(storage_path,sort_order)&status=eq.active&order=created_at.desc&limit=100",
            token
        ) as JSONArray
        (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val shop = row.optJSONObject("shops")
            CatalogueProduct(
                id = row.optString("id"),
                shopId = row.optString("shop_id"),
                shopName = shop?.optString("name").orEmpty(),
                name = row.optString("name"),
                description = row.optString("description"),
                priceLkr = row.optString("price_lkr"),
                stock = row.optInt("stock"),
                imageUrls = row.optJSONArray("product_images")?.let { images ->
                    (0 until images.length()).map { imageIndex ->
                        baseUrl + "/storage/v1/object/public/useme-products/" +
                            images.getJSONObject(imageIndex).optString("storage_path")
                    }
                } ?: emptyList()
            )
        }
    }

    suspend fun createOrder(
        shopId: String,
        customerName: String,
        customerPhone: String,
        deliveryAddress: String,
        notes: String,
        deliveryFeeLkr: String,
        items: List<Pair<String, Int>>,
        token: String
    ): WorkflowOrder = withContext(Dispatchers.IO) {
        val fee = deliveryFeeLkr.toBigDecimalOrNull()
            ?: throw IllegalArgumentException("Enter a valid delivery fee.")
        require(fee.signum() >= 0) { "Delivery fee cannot be negative." }
        require(items.isNotEmpty()) { "Add at least one product to the order." }
        val jsonItems = JSONArray()
        items.forEach { (productId, quantity) ->
            require(quantity > 0) { "Product quantity must be at least one." }
            jsonItems.put(
                JSONObject()
                    .put("product_id", productId)
                    .put("quantity", quantity)
            )
        }
        val response = request(
            "POST",
            "rpc/create_reseller_order",
            token,
            JSONObject()
                .put("p_shop_id", shopId)
                .put("p_customer_name", customerName.trim())
                .put("p_customer_phone", customerPhone.trim())
                .put("p_delivery_address", deliveryAddress.trim())
                .put("p_notes", notes.trim())
                .put("p_delivery_fee_lkr", fee)
                .put("p_items", jsonItems)
        ) as JSONObject
        WorkflowOrder(
            id = response.optString("id"),
            orderCode = response.optString("order_code"),
            customerName = response.optString("customer_name"),
            customerPhone = response.optString("customer_phone"),
            deliveryAddress = response.optString("delivery_address"),
            status = response.optString("status"),
            subtotalLkr = response.optString("subtotal_lkr"),
            deliveryFeeLkr = response.optString("delivery_fee_lkr"),
            items = emptyList(),
            deliveryOtp = response.optString("delivery_otp")
        )
    }

    suspend fun loadResellerOrders(userId: String, token: String): List<ResellerOrderRecord> =
        withContext(Dispatchers.IO) {
            val rows = request(
                "GET",
                "orders?select=id,order_code,status,subtotal_lkr,delivery_fee_lkr,commission_lkr,created_at&reseller_id=eq.$userId&order=created_at.desc&limit=100",
                token
            ) as JSONArray
            (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                ResellerOrderRecord(
                    id = row.optString("id"),
                    orderCode = row.optString("order_code"),
                    status = row.optString("status"),
                    subtotalLkr = row.optString("subtotal_lkr"),
                    deliveryFeeLkr = row.optString("delivery_fee_lkr"),
                    commissionLkr = row.optString("commission_lkr"),
                    createdAt = row.optString("created_at")
                )
            }
        }

    suspend fun loadWorkHistory(userId: String, token: String): List<WorkHistoryRecord> =
        withContext(Dispatchers.IO) {
            val rows = request(
                "GET",
                "activity_logs?select=action,entity_type,details,created_at&actor_id=eq.$userId&order=created_at.desc&limit=100",
                token
            ) as JSONArray
            (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                val details = row.optJSONObject("details") ?: JSONObject()
                val detail = details.optString("order_code")
                    .ifBlank { details.optString("status") }
                    .ifBlank { details.optString("role") }
                WorkHistoryRecord(
                    action = row.optString("action"),
                    entityType = row.optString("entity_type"),
                    detail = detail,
                    createdAt = row.optString("created_at")
                )
            }
        }

    suspend fun loadCommissions(userId: String, token: String): List<CommissionRecord> =
        withContext(Dispatchers.IO) {
            val rows = request(
                "GET",
                "commission_ledger?select=id,amount_lkr,status,orders(order_code)&reseller_id=eq.$userId&order=created_at.desc&limit=100",
                token
            ) as JSONArray
            (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                CommissionRecord(
                    id = row.optString("id"),
                    orderCode = row.optJSONObject("orders")?.optString("order_code").orEmpty(),
                    amountLkr = row.optString("amount_lkr"),
                    status = row.optString("status")
                )
            }
        }

    suspend fun loadStaffOrders(token: String): List<WorkflowOrder> = withContext(Dispatchers.IO) {
        val rows = request(
            "GET",
            "orders?select=id,order_code,customer_name,customer_phone,delivery_address,status,subtotal_lkr,delivery_fee_lkr,order_items(quantity,unit_price_lkr,products(name))&status=in.(submitted,processing)&order=created_at.asc&limit=100",
            token
        ) as JSONArray
        (0 until rows.length()).map { index -> rows.getJSONObject(index).toWorkflowOrder() }
    }

    suspend fun setStaffOrderStatus(orderId: String, status: String, token: String) =
        withContext(Dispatchers.IO) {
            require(status in setOf("processing", "ready")) { "Unsupported staff order action." }
            request(
                "POST",
                "rpc/staff_set_order_status",
                token,
                JSONObject().put("p_order_id", orderId).put("p_new_status", status)
            )
        }

    suspend fun loadRiderDeliveries(userId: String, token: String): List<RiderDelivery> =
        withContext(Dispatchers.IO) {
            val select = "select=id,order_id,status,rider_id,orders!inner(order_code,customer_name,customer_phone,delivery_address)"
            val available = request(
                "GET",
                "delivery_jobs?$select&status=eq.waiting&rider_id=is.null&limit=100",
                token
            ) as JSONArray
            val mine = request(
                "GET",
                "delivery_jobs?$select&rider_id=eq.$userId&order=accepted_at.desc&limit=100",
                token
            ) as JSONArray
            val combined = JSONArray()
            for (rows in listOf(available, mine)) {
                for (index in 0 until rows.length()) combined.put(rows.getJSONObject(index))
            }
            val seen = mutableSetOf<String>()
            (0 until combined.length()).mapNotNull { index ->
                val row = combined.getJSONObject(index)
                val id = row.optString("id")
                if (!seen.add(id)) return@mapNotNull null
                val order = row.optJSONObject("orders") ?: JSONObject()
                RiderDelivery(
                    id = id,
                    orderId = row.optString("order_id"),
                    status = row.optString("status"),
                    orderCode = order.optString("order_code", "Order"),
                    customerName = order.optString("customer_name"),
                    customerPhone = order.optString("customer_phone"),
                    deliveryAddress = order.optString("delivery_address")
                )
            }
        }

    suspend fun claimDelivery(jobId: String, token: String) = withContext(Dispatchers.IO) {
        request("POST", "rpc/claim_delivery_job", token, JSONObject().put("p_job_id", jobId))
    }

    suspend fun updateDelivery(jobId: String, newStatus: String, token: String, deliveryOtp: String? = null) =
        withContext(Dispatchers.IO) {
            require(newStatus in setOf("picked_up", "delivered")) {
                "Unsupported rider delivery action."
            }
            val response = request(
                "POST",
                "rpc/update_rider_delivery_status",
                token,
                JSONObject()
                    .put("p_job_id", jobId)
                    .put("p_new_status", newStatus)
                    .put("p_delivery_otp", deliveryOtp ?: JSONObject.NULL)
            ) as JSONObject
            check(response.optBoolean("ok", true)) {
                response.optString("message").ifBlank { "The delivery status could not be updated." }
            }
        }

    private fun JSONObject.toWorkflowOrder(): WorkflowOrder {
        val itemRows = optJSONArray("order_items")
        val itemSummary = if (itemRows == null) emptyList() else {
            (0 until itemRows.length()).map { index ->
                val item = itemRows.getJSONObject(index)
                val productName = item.optJSONObject("products")?.optString("name").orEmpty()
                    .ifBlank { "Product" }
                productName + " × " + item.optString("quantity")
            }
        }
        return WorkflowOrder(
            id = optString("id"),
            orderCode = optString("order_code"),
            customerName = optString("customer_name"),
            customerPhone = optString("customer_phone"),
            deliveryAddress = optString("delivery_address"),
            status = optString("status"),
            subtotalLkr = optString("subtotal_lkr"),
            deliveryFeeLkr = optString("delivery_fee_lkr"),
            items = itemSummary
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
                connection.outputStream.use {
                    it.write(body.toString().toByteArray(Charsets.UTF_8))
                }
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
                    detail.ifBlank { "The workflow request failed (HTTP $status)." }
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
