package lk.useme.superapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class OwnerOverview(
    val orders: Int,
    val shops: Int,
    val products: Int,
    val people: Int,
    val deliveryJobs: Int
)

object DashboardRepository {
    private val baseUrl: String
        get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String
        get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun loadOwnerOverview(accessToken: String): OwnerOverview =
        withContext(Dispatchers.IO) {
            OwnerOverview(
                orders = countVisibleRows("orders", accessToken),
                shops = countVisibleRows("shops", accessToken),
                products = countVisibleRows("products", accessToken),
                people = countVisibleRows("profiles", accessToken),
                deliveryJobs = countVisibleRows("delivery_jobs", accessToken)
            )
        }

    private fun countVisibleRows(table: String, accessToken: String): Int {
        val url = URL("$baseUrl/rest/v1/$table?select=id&limit=1")
        val connection = (url.openConnection() as HttpURLConnection).apply {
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
                val errorText = connection.errorStream
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    .orEmpty()
                throw IllegalStateException(
                    "Could not load secure $table summary (HTTP $status). " +
                        errorText.take(180)
                )
            }
            connection.inputStream.use { it.readBytes() }
            val contentRange = connection.getHeaderField("Content-Range").orEmpty()
            val total = contentRange.substringAfterLast('/', "")
            return total.toIntOrNull()
                ?: throw IllegalStateException("The $table count response was incomplete.")
        } finally {
            connection.disconnect()
        }
    }
}
