package lk.useme.superapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class PortalMetric(val label: String, val count: Int, val detail: String)
data class PortalRecord(val title: String, val subtitle: String, val status: String)
data class RolePortalData(val role: String, val metrics: List<PortalMetric>, val records: List<PortalRecord>)

object RolePortalRepository {
    private val baseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun load(role: String, accessToken: String): RolePortalData = withContext(Dispatchers.IO) {
        val tables = when (role) {
            "shop_owner" -> listOf(
                Triple("shops", "My shop", "Shop records permitted to this account"),
                Triple("products", "My products", "Products permitted by shop access"),
                Triple("orders", "Shop orders", "Orders visible to this shop")
            )
            "reseller" -> listOf(
                Triple("products", "Catalogue", "Active catalogue records visible to you"),
                Triple("orders", "My orders", "Orders visible to this reseller"),
                Triple("commission_ledger", "Commission records", "Commission ledger rows visible to you")
            )
            "staff" -> listOf(
                Triple("orders", "Orders to process", "Orders visible to your staff account"),
                Triple("order_items", "Order items", "Order items visible under your permissions")
            )
            "rider" -> listOf(
                Triple("delivery_jobs", "Delivery jobs", "Jobs visible to this rider account")
            )
            else -> throw IllegalArgumentException("Unsupported USE ME role.")
        }
        val metrics = tables.map { (table, label, detail) ->
            PortalMetric(label, countVisibleRows(table, accessToken), detail)
        }
        val records = when (role) {
            "shop_owner" -> fetchRecords("shops?select=name,status,address&limit=10", accessToken) { row ->
                PortalRecord(row.optString("name", "Shop"), row.optString("address"), row.optString("status"))
            } + fetchRecords("products?select=name,price_lkr,stock,status&order=created_at.desc&limit=20", accessToken) { row ->
                PortalRecord(row.optString("name", "Product"), "LKR ${row.optString("price_lkr")} • Stock ${row.optString("stock")}", row.optString("status"))
            } + fetchRecords("orders?select=order_code,status,created_at&order=created_at.desc&limit=20", accessToken) { row ->
                PortalRecord(row.optString("order_code", "Order"), row.optString("created_at"), row.optString("status"))
            }
            "reseller" -> fetchRecords("products?select=name,description,price_lkr,stock&status=eq.active&order=created_at.desc&limit=30", accessToken) { row ->
                PortalRecord(row.optString("name", "Product"), "LKR ${row.optString("price_lkr")} • Stock ${row.optString("stock")} • ${row.optString("description")}", "Catalogue")
            } + fetchRecords("orders?select=order_code,status,created_at&order=created_at.desc&limit=20", accessToken) { row ->
                PortalRecord(row.optString("order_code", "Order"), row.optString("created_at"), row.optString("status"))
            }
            "staff" -> fetchRecords("orders?select=order_code,status,created_at&order=created_at.desc&limit=30", accessToken) { row ->
                PortalRecord(row.optString("order_code", "Order"), row.optString("created_at"), row.optString("status"))
            }
            else -> fetchRecords("delivery_jobs?select=id,order_id,status,accepted_at,delivered_at&order=accepted_at.desc&limit=30", accessToken) { row ->
                PortalRecord("Delivery ${row.optString("id").take(8)}", "Order ${row.optString("order_id").take(8)}", row.optString("status"))
            }
        }
        RolePortalData(role, metrics, records)
    }

    private fun fetchRecords(path: String, accessToken: String, map: (JSONObject) -> PortalRecord): List<PortalRecord> {
        val connection = open(path, accessToken)
        try {
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Could not load portal records (HTTP $status). " + detail.take(120))
            }
            val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val array = JSONArray(text)
            return (0 until array.length()).map { map(array.getJSONObject(it)) }
        } finally { connection.disconnect() }
    }

    private fun countVisibleRows(table: String, accessToken: String): Int {
        val allowed = setOf("shops", "products", "orders", "commission_ledger", "order_items", "delivery_jobs")
        require(table in allowed)
        val connection = open("$table?select=id&limit=1", accessToken)
        connection.setRequestProperty("Prefer", "count=exact")
        connection.setRequestProperty("Range-Unit", "items")
        connection.setRequestProperty("Range", "0-0")
        try {
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Could not load $table (HTTP $status). " + detail.take(120))
            }
            connection.inputStream.use { it.readBytes() }
            val total = connection.getHeaderField("Content-Range").orEmpty().substringAfterLast('/', "")
            return total.toIntOrNull() ?: throw IllegalStateException("The $table count was unavailable.")
        } finally { connection.disconnect() }
    }

    private fun open(path: String, accessToken: String): HttpURLConnection =
        (URL("$baseUrl/rest/v1/$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
        }
}
