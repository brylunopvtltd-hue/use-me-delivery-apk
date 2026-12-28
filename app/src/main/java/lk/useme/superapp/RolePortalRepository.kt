package lk.useme.superapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class PortalMetric(val label: String, val count: Int, val detail: String)
data class RolePortalData(val role: String, val metrics: List<PortalMetric>)

object RolePortalRepository {
    private val baseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun load(role: String, accessToken: String): RolePortalData = withContext(Dispatchers.IO) {
        val tables = when (role) {
            "shop_owner" -> listOf(
                Triple("shops", "My shop", "Shops visible to this account"),
                Triple("products", "My products", "Products permitted by shop access"),
                Triple("orders", "Shop orders", "Orders visible to this shop")
            )
            "reseller" -> listOf(
                Triple("products", "Catalogue", "Active catalogue records visible to you"),
                Triple("orders", "My orders", "Orders visible to this reseller"),
                Triple("commission_ledger", "Commission records", "Commission ledger rows visible to you")
            )
            "staff" -> listOf(
                Triple("orders", "Orders to process", "Orders assigned or visible to your staff account"),
                Triple("order_items", "Order items", "Order items visible under your permissions")
            )
            "rider" -> listOf(
                Triple("delivery_jobs", "Delivery jobs", "Jobs visible to this rider account")
            )
            else -> throw IllegalArgumentException("Unsupported USE ME role.")
        }
        RolePortalData(role, tables.map { (table, label, detail) ->
            PortalMetric(label, countVisibleRows(table, accessToken), detail)
        })
    }

    private fun countVisibleRows(table: String, accessToken: String): Int {
        val allowed = setOf("shops", "products", "orders", "commission_ledger", "order_items", "delivery_jobs")
        require(table in allowed)
        val connection = (URL("$baseUrl/rest/v1/$table?select=id&limit=1").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Prefer", "count=exact")
            setRequestProperty("Range-Unit", "items")
            setRequestProperty("Range", "0-0")
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Could not load $table (HTTP $status). " + detail.take(160))
            }
            connection.inputStream.use { it.readBytes() }
            val total = connection.getHeaderField("Content-Range").orEmpty().substringAfterLast('/', "")
            return total.toIntOrNull() ?: throw IllegalStateException("The $table count was unavailable.")
        } finally {
            connection.disconnect()
        }
    }
}
