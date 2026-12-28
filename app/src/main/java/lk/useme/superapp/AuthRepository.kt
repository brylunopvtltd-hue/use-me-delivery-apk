package lk.useme.superapp

import android.content.Context
import android.net.Uri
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
    val accessToken: String,
    val refreshToken: String
)

object AuthRepository {
    private const val PASSWORD_RESET_REDIRECT = "lk.useme.superapp://auth/reset"
    private val baseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun signUp(
        fullName: String,
        phone: String,
        email: String,
        password: String,
        requestedRole: String
    ) = withContext(Dispatchers.IO) {
        requireConfigured()
        require(fullName.isNotBlank()) { "Enter your full name." }
        require(email.trim().contains("@")) { "Enter a valid email address." }
        require(password.length >= 8) { "Use at least 8 characters for the password." }
        require(requestedRole in ALLOWED_TEAM_ROLES) { "Choose a valid team role." }
        request(
            method = "POST",
            path = "/auth/v1/signup",
            body = JSONObject()
                .put("email", email.trim())
                .put("password", password)
                .put(
                    "data",
                    JSONObject()
                        .put("full_name", fullName.trim())
                        .put("phone", phone.trim())
                        .put("requested_role", requestedRole)
                )
        )
    }

    suspend fun sendPasswordReset(email: String) = withContext(Dispatchers.IO) {
        require(email.trim().contains("@")) { "Enter your account email address first." }
        requireConfigured()
        val redirect = URLEncoder.encode(PASSWORD_RESET_REDIRECT, Charsets.UTF_8.name())
        request(
            method = "POST",
            path = "/auth/v1/recover?redirect_to=$redirect",
            body = JSONObject().put("email", email.trim())
        )
    }

    suspend fun updatePassword(recoveryAccessToken: String, newPassword: String) =
        withContext(Dispatchers.IO) {
            requireConfigured()
            require(recoveryAccessToken.isNotBlank()) { "The recovery link is missing its secure token." }
            require(newPassword.length >= 8) { "Use at least 8 characters for the new password." }
            request(
                method = "PUT",
                path = "/auth/v1/user",
                body = JSONObject().put("password", newPassword),
                accessToken = recoveryAccessToken
            )
        }

    fun recoveryTokenFrom(uri: Uri?): String? {
        if (uri == null || uri.scheme != "lk.useme.superapp" ||
            uri.host != "auth" || uri.path != "/reset") return null
        val fragment = uri.fragment ?: return null
        val fragmentUri = Uri.parse("https://recovery.invalid/?$fragment")
        if (fragmentUri.getQueryParameter("type") != "recovery") return null
        return fragmentUri.getQueryParameter("access_token")?.takeIf { it.isNotBlank() }
    }

    suspend fun signIn(email: String, password: String): SignedInUser =
        withContext(Dispatchers.IO) {
            requireConfigured()
            val credentials = JSONObject().put("email", email.trim()).put("password", password)
            val auth = request(
                method = "POST",
                path = "/auth/v1/token?grant_type=password",
                body = credentials
            ) as JSONObject
            verifyAuthResponse(auth)
        }

    suspend fun refreshSession(context: Context, refreshToken: String): SignedInUser =
        withContext(Dispatchers.IO) {
            requireConfigured()
            require(refreshToken.isNotBlank()) { "The secure refresh token is missing." }
            val auth = request(
                method = "POST",
                path = "/auth/v1/token?grant_type=refresh_token",
                body = JSONObject().put("refresh_token", refreshToken)
            ) as JSONObject
            val user = verifyAuthResponse(auth)
            SessionStore.save(context, user.refreshToken)
            user
        }

    suspend fun restoreSession(context: Context): SignedInUser? =
        withContext(Dispatchers.IO) {
            val refreshToken = SessionStore.read(context) ?: return@withContext null
            try {
                requireConfigured()
                val auth = request(
                    method = "POST",
                    path = "/auth/v1/token?grant_type=refresh_token",
                    body = JSONObject().put("refresh_token", refreshToken)
                ) as JSONObject
                val user = verifyAuthResponse(auth)
                SessionStore.save(context, user.refreshToken)
                user
            } catch (_: Exception) {
                // Keep the encrypted token so a temporary network outage does
                // not permanently discard a still-valid session.
                null
            }
        }

    private fun verifyAuthResponse(auth: JSONObject): SignedInUser {
        val accessToken = auth.optString("access_token")
        val refreshToken = auth.optString("refresh_token")
        val userId = auth.optJSONObject("user")?.optString("id").orEmpty()
        check(accessToken.isNotBlank() && refreshToken.isNotBlank() && userId.isNotBlank()) {
            "Sign-in did not return a valid user session."
        }

        val jwtRole = readAppMetadataRole(accessToken)
        val encodedId = URLEncoder.encode(userId, Charsets.UTF_8.name())
        val profiles = request(
            method = "GET",
            path = "/rest/v1/profiles?id=eq.$encodedId&select=id,role,is_active",
            accessToken = accessToken
        ) as JSONArray

        check(profiles.length() == 1) {
            "Your USE ME profile could not be verified. Contact the Owner."
        }
        val profile = profiles.getJSONObject(0)
        val role = profile.optString("role")
        check(profile.optBoolean("is_active", false)) {
            "This account is not active yet. Please contact the USE ME Owner."
        }
        check(role in ALLOWED_ROLES) { "This account has an unsupported role. Contact the Owner." }
        check(jwtRole == role) {
            "Account permissions need Owner verification before access can be granted."
        }
        return SignedInUser(userId, role, accessToken, refreshToken)
    }

    private fun requireConfigured() {
        require(baseUrl.startsWith("https://")) { "Secure HTTPS backend URL is not configured." }
        check(publishableKey.isNotBlank()) { "The app's public Supabase key is not configured yet." }
    }

    private fun readAppMetadataRole(accessToken: String): String {
        val parts = accessToken.split('.')
        check(parts.size == 3) { "The authentication token is invalid." }
        val payloadBytes = Base64.decode(
            parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        )
        return JSONObject(String(payloadBytes, Charsets.UTF_8))
            .optJSONObject("app_metadata")?.optString("role").orEmpty()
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
            if (accessToken != null) setRequestProperty("Authorization", "Bearer $accessToken")
        }
        try {
            if (body != null) {
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val message = runCatching {
                    val error = JSONObject(responseText)
                    error.optString("msg")
                        .ifBlank { error.optString("message") }
                        .ifBlank { error.optString("error_description") }
                        .ifBlank { error.optString("error") }
                }.getOrDefault("")
                throw IllegalStateException(message.ifBlank { "The request failed. Please try again." })
            }
            return if (responseText.trimStart().startsWith("[")) JSONArray(responseText)
            else if (responseText.isBlank()) JSONObject()
            else JSONObject(responseText)
        } finally {
            connection.disconnect()
        }
    }

    private val ALLOWED_ROLES = setOf("owner", "shop_owner", "reseller", "staff", "rider")
    private val ALLOWED_TEAM_ROLES = setOf("shop_owner", "reseller", "staff", "rider")
}
