package lk.useme.superapp

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class SignedInUser(
    val userId: String,
    val role: String,
    // Kept in memory only; never written to disk or logs.
    val accessToken: String
)

object AuthRepository {
    private val baseUrl: String
        get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String
        get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun sendPasswordReset(email: String) = withContext(Dispatchers.IO) {
        require(email.trim().contains("@")) { "Enter your account email address first." }
        require(baseUrl.startsWith("https://")) {
            "Secure HTTPS backend URL is not configured."
        }
        check(publishableKey.isNotBlank()) {
            "The app's public Supabase key is not configured yet."
        }
        request(
            method = "POST",
            path = "/auth/v1/recover",
            body = JSONObject().put("email", email.trim())
        )
    }

    suspend fun signIn(email: String, password: String): SignedInUser =
        withContext(Dispatchers.IO) {
            require(baseUrl.startsWith("https://")) {
                "Secure HTTPS backend URL is not configured."
            }
            check(publishableKey.isNotBlank()) {
                "The app's public Supabase key is not configured yet."
            }

            val credentials = JSONObject()
                .put("email", email.trim())
                .put("password", password)

            val auth = request(
                method = "POST",
                path = "/auth/v1/token?grant_type=password",
                body = credentials
            ) as JSONObject

            val accessToken = auth.optString("access_token")
            val userId = auth.optJSONObject("user")?.optString("id").orEmpty()
            check(accessToken.isNotBlank() && userId.isNotBlank()) {
                "Sign-in did not return a valid user session."
            }

            val jwtRole = readAppMetadataRole(accessToken)
            val encodedId = URLEncoder.encode(userId, Charsets.UTF_8.name())
            val profileResponse = request(
                method = "GET",
                path = "/rest/v1/profiles?id=eq.$encodedId&select=id,role,is_active",
                accessToken = accessToken
            ) as JSONArray

            check(profileResponse.length() == 1) {
                "Your USE ME profile could not be verified. Contact the Owner."
            }

            val profile = profileResponse.getJSONObject(0)
            val role = profile.optString("role")
            val active = profile.optBoolean("is_active", false)

            check(active) {
                "This account is not active yet. Please contact the USE ME Owner."
            }
            check(role in ALLOWED_ROLES) {
                "This account has an unsupported role. Contact the Owner."
            }
            check(jwtRole == role) {
                "Account permissions need Owner verification before access can be granted."
            }

            SignedInUser(userId = userId, role = role, accessToken = accessToken)
        }

    private fun readAppMetadataRole(accessToken: String): String {
        val parts = accessToken.split('.')
        check(parts.size == 3) { "The authentication token is invalid." }
        val payloadBytes = Base64.decode(
            parts[1],
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        )
        val payload = JSONObject(String(payloadBytes, Charsets.UTF_8))
        return payload.optJSONObject("app_metadata")?.optString("role").orEmpty()
    }

    private fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        accessToken: String? = null
    ): Any {
        val connection = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            if (accessToken != null) {
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
        }

        try {
            if (body != null) {
                connection.outputStream.use { output ->
                    output.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }

            val status = connection.responseCode
            val stream = if (status in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (status !in 200..299) {
                val message = runCatching {
                    val error = JSONObject(responseText)
                    error.optString("msg")
                        .ifBlank { error.optString("message") }
                        .ifBlank { error.optString("error_description") }
                        .ifBlank { error.optString("error") }
                }.getOrDefault("")
                throw IllegalStateException(
                    message.ifBlank { "Sign-in failed. Check your details and try again." }
                )
            }

            return if (responseText.trimStart().startsWith("[")) {
                JSONArray(responseText)
            } else {
                JSONObject(responseText)
            }
        } finally {
            connection.disconnect()
        }
    }

    private val ALLOWED_ROLES = setOf("owner", "shop_owner", "reseller", "staff", "rider")
}
