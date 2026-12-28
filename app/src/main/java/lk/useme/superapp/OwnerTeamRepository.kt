package lk.useme.superapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class TeamMember(
    val id: String,
    val fullName: String,
    val phone: String,
    val role: String,
    val requestedRole: String,
    val isActive: Boolean
)

object OwnerTeamRepository {
    private val baseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun load(accessToken: String): List<TeamMember> = withContext(Dispatchers.IO) {
        val rows = request(
            "GET",
            "profiles?select=id,full_name,phone,role,requested_role,is_active&order=created_at.desc&limit=100",
            accessToken
        ) as JSONArray
        (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            TeamMember(
                id = row.optString("id"),
                fullName = row.optString("full_name"),
                phone = row.optString("phone"),
                role = row.optString("role"),
                requestedRole = row.optString("requested_role"),
                isActive = row.optBoolean("is_active", false)
            )
        }
    }

    suspend fun approve(
        userId: String,
        role: String,
        accessToken: String
    ) = withContext(Dispatchers.IO) {
        require(role in TEAM_ROLES) { "Choose a valid USE ME team role." }
        request(
            "POST",
            "rpc/useme_approve_profile",
            accessToken,
            JSONObject()
                .put("p_user_id", userId)
                .put("p_role", role)
                .put("p_is_active", true)
        )
    }

    private fun request(
        method: String,
        path: String,
        accessToken: String,
        body: JSONObject? = null
    ): Any {
        val connection = (URL("$baseUrl/rest/v1/$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $accessToken")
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
                    detail.ifBlank { "Team management is unavailable until the reviewed backend migration is installed (HTTP $status)." }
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

    val TEAM_ROLES = listOf("shop_owner", "reseller", "staff", "rider")
}
