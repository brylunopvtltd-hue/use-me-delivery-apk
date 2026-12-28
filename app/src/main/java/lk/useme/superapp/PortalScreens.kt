package lk.useme.superapp

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage

import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.math.BigDecimal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private data class PortalModule(val title: String, val description: String)

@Composable
fun RolePortalDashboard(user: SignedInUser, onSignOut: () -> Unit) {
    when (user.role) {
        "shop_owner" -> { ShopOwnerPortalScreen(user, onSignOut); return }
        "reseller" -> { ResellerPortalScreen(user, onSignOut); return }
        "staff" -> { StaffPortalScreen(user, onSignOut); return }
        "rider" -> { RiderPortalScreen(user, onSignOut); return }
    }
    val roleName = when (user.role) {
        "shop_owner" -> "Shop Owner"
        "reseller" -> "Reseller"
        "staff" -> "Staff"
        "rider" -> "Delivery Rider"
        else -> "Team"
    }
    val modules = when (user.role) {
        "shop_owner" -> listOf(
            PortalModule("Shop profile", "View your approved shop and account status."),
            PortalModule("Products & stock", "Manage your product catalogue and stock records."),
            PortalModule("Incoming orders", "Review orders visible to your shop."),
            PortalModule("Shop performance", "Track product and order activity.")
        )
        "reseller" -> listOf(
            PortalModule("Product catalogue", "Browse products available to your account."),
            PortalModule("Share products", "Prepare product links and share through WhatsApp or other apps."),
            PortalModule("My orders", "Track orders submitted under your account."),
            PortalModule("Commission", "Review commission ledger records.")
        )
        "staff" -> listOf(
            PortalModule("Assigned orders", "Review orders available to your staff account."),
            PortalModule("Packing workflow", "Prepare items and update order processing stages."),
            PortalModule("Work history", "Review completed work and activity.")
        )
        else -> listOf(
            PortalModule("Available deliveries", "Review delivery jobs visible to your rider account."),
            PortalModule("My active delivery", "Track the job accepted by your account."),
            PortalModule("Delivery history", "Review completed deliveries.")
        )
    }

    var data by remember(user.role, user.accessToken) { mutableStateOf<RolePortalData?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(user.role, user.accessToken, refresh) {
        loading = true
        error = null
        try {
            data = RolePortalRepository.load(user.role, user.accessToken)
        } catch (e: Exception) {
            error = e.message ?: "Unable to load your live workspace."
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("USE ME", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                Text("$roleName Portal", style = MaterialTheme.typography.titleMedium)
            }
            TextButton(onClick = onSignOut) { Text("Sign out") }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("Welcome to your workspace", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("Your access is limited by your verified USE ME role and Supabase row-level security.")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Live workspace data", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = { refresh += 1 }, enabled = !loading) { Text("Refresh") }
        }
        if (loading) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp))
                Text("  Loading authorised records…")
            }
        }
        error?.let {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(it, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        data?.metrics?.forEach { metric ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(metric.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(metric.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(metric.count.toString(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                }
            }
        }

        Text("Recent live records", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (!loading && data?.records.isNullOrEmpty() && error == null) {
            Text("No records are currently visible to this account.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        data?.records?.forEach { record ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(record.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(record.status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    if (record.subtitle.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(record.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Text("Portal modules", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        modules.forEach { module ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(module.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(module.description, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Text(
            "Records shown here are read-only and filtered by Supabase permissions. Order creation, product editing, job claiming and status changes will be enabled only after secure backend rules are verified.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}


private data class ShopOwnerShop(
    val id: String,
    val name: String,
    val description: String,
    val phone: String,
    val address: String,
    val status: String
)

private data class ShopOwnerProduct(
    val id: String,
    val name: String,
    val description: String,
    val priceLkr: String,
    val stock: Int,
    val status: String,
    val imageUrls: List<String>
)

private data class ShopOwnerOrder(
    val orderCode: String,
    val customerName: String,
    val customerPhone: String,
    val status: String,
    val subtotalLkr: String,
    val deliveryFeeLkr: String,
    val createdAt: String
)

private data class ShopOwnerWorkspace(
    val shop: ShopOwnerShop?,
    val products: List<ShopOwnerProduct>,
    val orders: List<ShopOwnerOrder>
)

/**
 * Shop-owner writes use the signed-in user's JWT. Postgres RLS is the
 * authority: this client never uses a service-role key.
 */
private object ShopOwnerRepository {
    private val baseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun load(userId: String, token: String): ShopOwnerWorkspace = withContext(Dispatchers.IO) {
        val shops = request("GET", "shops?select=id,name,description,phone,address,status&owner_id=eq." + userId + "&limit=1", token) as JSONArray
        val shop = if (shops.length() > 0) {
            val row = shops.getJSONObject(0)
            ShopOwnerShop(
                id = row.optString("id"),
                name = row.optString("name"),
                description = row.optString("description"),
                phone = row.optString("phone"),
                address = row.optString("address"),
                status = row.optString("status")
            )
        } else null
        val products = if (shop == null) emptyList() else {
            val rows = request(
                "GET",
                "products?select=id,name,description,price_lkr,stock,status,product_images(storage_path,sort_order)&shop_id=eq." + shop.id + "&order=created_at.desc&limit=100",
                token
            ) as JSONArray
            (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                ShopOwnerProduct(
                    id = row.optString("id"),
                    name = row.optString("name"),
                    description = row.optString("description"),
                    priceLkr = row.optString("price_lkr"),
                    stock = row.optInt("stock"),
                    status = row.optString("status"),
                    imageUrls = row.optJSONArray("product_images")?.let { images ->
                        (0 until images.length()).map { imageIndex ->
                            val imagePath = images.getJSONObject(imageIndex).optString("storage_path")
                            baseUrl + "/storage/v1/object/public/useme-products/" + imagePath
                        }
                    } ?: emptyList()
                )
            }
        }
        val orders = if (shop == null) emptyList() else {
            val rows = request(
                "GET",
                "orders?select=order_code,customer_name,customer_phone,status,subtotal_lkr,delivery_fee_lkr,created_at&shop_id=eq." + shop.id + "&order=created_at.desc&limit=100",
                token
            ) as JSONArray
            (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                ShopOwnerOrder(
                    orderCode = row.optString("order_code"),
                    customerName = row.optString("customer_name"),
                    customerPhone = row.optString("customer_phone"),
                    status = row.optString("status"),
                    subtotalLkr = row.optString("subtotal_lkr"),
                    deliveryFeeLkr = row.optString("delivery_fee_lkr"),
                    createdAt = row.optString("created_at")
                )
            }
        }
        ShopOwnerWorkspace(shop, products, orders)
    }

    suspend fun createShop(userId: String, name: String, description: String, phone: String, address: String, token: String) =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("owner_id", userId)
                .put("name", name.trim())
                .put("description", description.trim())
                .put("phone", phone.trim())
                .put("address", address.trim())
            request("POST", "shops", token, body)
        }

    suspend fun updateShop(shopId: String, name: String, description: String, phone: String, address: String, token: String) =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("name", name.trim())
                .put("description", description.trim())
                .put("phone", phone.trim())
                .put("address", address.trim())
            request("PATCH", "shops?id=eq." + shopId, token, body)
        }

    suspend fun saveProduct(shopId: String, productId: String?, name: String, description: String, price: BigDecimal, stock: Int, token: String): String =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("name", name.trim())
                .put("description", description.trim())
                .put("price_lkr", price)
                .put("stock", stock)
                .put("status", if (stock > 0) "active" else "out_of_stock")
            if (productId == null) {
                body.put("shop_id", shopId)
                val created = request("POST", "products?select=id", token, body) as JSONArray
                check(created.length() == 1) { "The product was saved but its record ID could not be confirmed." }
                created.getJSONObject(0).optString("id")
            } else {
                request("PATCH", "products?id=eq." + productId, token, body)
                productId
            }
        }

    suspend fun uploadProductImages(
        productId: String,
        shopId: String,
        userId: String,
        uris: List<Uri>,
        resolver: ContentResolver,
        token: String
    ) = withContext(Dispatchers.IO) {
        require(uris.size <= 6) { "Choose up to 6 product photos at a time." }
        val uploadedPaths = mutableListOf<String>()
        val insertedPaths = mutableListOf<String>()
        val existingImages = request(
            "GET",
            "product_images?select=sort_order&product_id=eq.$productId&order=sort_order.desc&limit=1",
            token
        ) as JSONArray
        val firstSortOrder = if (existingImages.length() == 0) 0
            else existingImages.getJSONObject(0).optInt("sort_order") + 1
        var firstPublicUrl: String? = null
        try {
            uris.forEachIndexed { index, uri ->
                val mime = resolver.getType(uri)
                val extension = when (mime) {
                    "image/jpeg" -> "jpg"
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    else -> throw IllegalArgumentException("Choose JPG, PNG, or WebP product photos only.")
                }
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Could not read a selected product photo.")
                require(bytes.isNotEmpty() && bytes.size <= 5 * 1024 * 1024) {
                    "Each product photo must be smaller than 5 MB."
                }
                val path = "$shopId/$userId/" + java.util.UUID.randomUUID().toString() + ".$extension"
                uploadStorageObject(path, mime!!, bytes, token)
                uploadedPaths += path
                if (index == 0) {
                    firstPublicUrl = baseUrl + "/storage/v1/object/public/useme-products/" + path
                }
                request(
                    "POST",
                    "product_images",
                    token,
                    JSONObject()
                        .put("product_id", productId)
                        .put("storage_path", path)
                        .put("sort_order", firstSortOrder + index)
                )
                insertedPaths += path
            }
            firstPublicUrl?.let { publicUrl ->
                request(
                    "PATCH",
                    "products?id=eq.$productId",
                    token,
                    JSONObject().put("image_url", publicUrl)
                )
            }
        } catch (error: Exception) {
            insertedPaths.forEach { path ->
                runCatching { request("DELETE", "product_images?storage_path=eq.$path", token) }
            }
            uploadedPaths.forEach { path -> deleteStorageObject(path, token) }
            throw error
        }
    }

    private fun uploadStorageObject(path: String, mime: String, bytes: ByteArray, token: String) {
        val encodedPath = path.split("/").joinToString("/") {
            java.net.URLEncoder.encode(it, Charsets.UTF_8.name())
        }
        val connection = (URL("$baseUrl/storage/v1/object/useme-products/$encodedPath").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", mime)
            setRequestProperty("x-upsert", "false")
        }
        try {
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Photo upload failed (HTTP $status). " + detail.take(160))
            }
            connection.inputStream?.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    private fun deleteStorageObject(path: String, token: String) {
        val connection = (URL("$baseUrl/storage/v1/object/useme-products").openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 10_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            val body = JSONObject().put("prefixes", JSONArray().put(path))
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            connection.responseCode
        } catch (_: Exception) {
            // Preserve the primary database error if orphan cleanup also fails.
        } finally {
            connection.disconnect()
        }
    }

    private fun request(method: String, path: String, token: String, body: JSONObject? = null): Any {
        val connection = (URL(baseUrl + "/rest/v1/" + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer " + token)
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
                    json.optString("message").ifBlank { json.optString("details") }
                        .ifBlank { json.optString("hint") }.ifBlank { json.optString("code") }
                }.getOrDefault("")
                throw IllegalStateException(detail.ifBlank { "The shop request failed (HTTP " + status + ")." })
            }
            return when {
                response.trimStart().startsWith("[") -> JSONArray(response)
                response.trimStart().startsWith("{") -> JSONObject(response)
                else -> JSONArray()
            }
        } finally {
            connection.disconnect()
        }
    }
}

@Composable
private fun ShopOwnerPortalScreen(user: SignedInUser, onSignOut: () -> Unit) {
    var workspace by remember { mutableStateOf<ShopOwnerWorkspace?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var shopName by remember { mutableStateOf("") }
    var shopDescription by remember { mutableStateOf("") }
    var shopPhone by remember { mutableStateOf("") }
    var shopAddress by remember { mutableStateOf("") }
    var productName by remember { mutableStateOf("") }
    var productDescription by remember { mutableStateOf("") }
    var productPrice by remember { mutableStateOf("") }
    var productStock by remember { mutableStateOf("1") }
    var editingProduct by remember { mutableStateOf<ShopOwnerProduct?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var selectedImageUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6)
    ) { selectedImageUris = it }

    LaunchedEffect(user.userId, user.accessToken, refresh) {
        loading = true
        error = null
        try {
            val loaded = ShopOwnerRepository.load(user.userId, user.accessToken)
            workspace = loaded
            shopName = loaded.shop?.name.orEmpty()
            shopDescription = loaded.shop?.description.orEmpty()
            shopPhone = loaded.shop?.phone.orEmpty()
            shopAddress = loaded.shop?.address.orEmpty()
        } catch (e: Exception) {
            error = e.message ?: "Unable to load your shop workspace."
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("USE ME", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                Text("Shop Owner Portal", style = MaterialTheme.typography.titleMedium)
            }
            TextButton(onClick = onSignOut) { Text("Sign out") }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("My shop", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = { refresh += 1 }, enabled = !loading) { Text("Refresh") }
        }

        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Text("  Loading your shop data…")
            }
        }

        error?.let {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(it, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }

        val shop = workspace?.shop
        if (!loading && workspace != null && shop == null) {
            Text("Register your shop", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Your shop will start as pending and must be approved before its products appear in the reseller catalogue.")
            OutlinedTextField(shopName, { shopName = it }, label = { Text("Shop name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(shopDescription, { shopDescription = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(shopPhone, { shopPhone = it }, label = { Text("Contact phone") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(shopAddress, { shopAddress = it }, label = { Text("Shop address") }, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            ShopOwnerRepository.createShop(user.userId, shopName, shopDescription, shopPhone, shopAddress, user.accessToken)
                            refresh += 1
                        } catch (e: Exception) {
                            error = e.message ?: "Could not create your shop."
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled = !loading && !saving && shopName.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Submit shop for approval") }
        }

        if (shop != null) {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(shop.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(shop.status.uppercase(), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedTextField(shopName, { shopName = it }, label = { Text("Shop name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(shopDescription, { shopDescription = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(shopPhone, { shopPhone = it }, label = { Text("Contact phone") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(shopAddress, { shopAddress = it }, label = { Text("Shop address") }, modifier = Modifier.fillMaxWidth())
                    Button(
                        onClick = {
                            saving = true
                            scope.launch {
                                try {
                                    ShopOwnerRepository.updateShop(shop.id, shopName, shopDescription, shopPhone, shopAddress, user.accessToken)
                                    refresh += 1
                                } catch (e: Exception) {
                                    error = e.message ?: "Could not update your shop."
                                } finally {
                                    saving = false
                                }
                            }
                        },
                        enabled = !loading && !saving && shopName.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save shop details") }
                }
            }

            Text("Products & stock", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(if (editingProduct == null) "Add a product to your shop catalogue." else "Editing " + editingProduct?.name)
            OutlinedTextField(productName, { productName = it }, label = { Text("Product name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(productDescription, { productDescription = it }, label = { Text("Product details") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                productPrice,
                { productPrice = it },
                label = { Text("Sale price (LKR)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            )
            OutlinedTextField(
                productStock,
                { productStock = it },
                label = { Text("Stock quantity") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            TextButton(
                onClick = {
                    imagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                enabled = !loading && !saving
            ) { Text("Choose product photos (up to 6)") }
            Text(
                if (selectedImageUris.isEmpty()) "No new photos selected."
                else selectedImageUris.size.toString() + " photo(s) selected.",
                style = MaterialTheme.typography.bodySmall
            )
            Button(
                onClick = {
                    val price = productPrice.toBigDecimalOrNull()
                    val stock = productStock.toIntOrNull()
                    if (price == null || price.signum() < 0 || stock == null || stock < 0) {
                        error = "Enter a valid LKR price and non-negative stock quantity."
                    } else {
                        saving = true
                        scope.launch {
                            try {
                                val savedProductId = ShopOwnerRepository.saveProduct(
                                    shop.id, editingProduct?.id, productName, productDescription,
                                    price, stock, user.accessToken
                                )
                                editingProduct = ShopOwnerProduct(
                                    savedProductId,
                                    productName,
                                    productDescription,
                                    price.toPlainString(),
                                    stock,
                                    if (stock > 0) "active" else "out_of_stock",
                                    emptyList()
                                )
                                if (selectedImageUris.isNotEmpty()) {
                                    try {
                                        ShopOwnerRepository.uploadProductImages(
                                            savedProductId, shop.id, user.userId,
                                            selectedImageUris, context.contentResolver, user.accessToken
                                        )
                                    } catch (photoError: Exception) {
                                        error = "Product saved, but photo upload failed: " +
                                            (photoError.message ?: "Please retry the photo upload.")
                                        refresh += 1
                                        return@launch
                                    }
                                }
                                selectedImageUris = emptyList()
                                productName = ""
                                productDescription = ""
                                productPrice = ""
                                productStock = "1"
                                editingProduct = null
                                refresh += 1
                            } catch (e: Exception) {
                                error = e.message ?: "Could not save this product."
                            } finally {
                                saving = false
                            }
                        }
                    }
                },
                enabled = !loading && !saving && productName.isNotBlank() && productPrice.isNotBlank() && productStock.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (editingProduct == null) "Add product" else "Save product changes") }
            if (editingProduct != null) {
                TextButton(onClick = {
                    editingProduct = null
                    productName = ""
                    productDescription = ""
                    productPrice = ""
                    productStock = "1"
                }) { Text("Cancel editing") }
            }

            Text("Your products (" + (workspace?.products?.size ?: 0) + ")", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (workspace?.products.isNullOrEmpty()) {
                Text("No products have been added yet.")
            }
            workspace?.products?.forEach { product ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(product.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("LKR " + product.priceLkr + "  •  Stock: " + product.stock)
                        Text(product.status.replace("_", " ").uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        if (product.description.isNotBlank()) Text(product.description, style = MaterialTheme.typography.bodySmall)
                        product.imageUrls.forEach { imageUrl ->
                            AsyncImage(
                                model = imageUrl,
                                contentDescription = product.name + " product photo",
                                modifier = Modifier.fillMaxWidth().height(180.dp),
                                contentScale = ContentScale.Crop
                            )
                        }
                        TextButton(onClick = {
                            editingProduct = product
                            productName = product.name
                            productDescription = product.description
                            productPrice = product.priceLkr
                            productStock = product.stock.toString()
                        }) { Text("Edit product / stock") }
                    }
                }
            }
            Text("Incoming orders (${workspace?.orders?.size ?: 0})", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (workspace?.orders.isNullOrEmpty()) {
                Text("No orders have been placed for this shop yet.")
            }
            workspace?.orders?.forEach { order ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(order.orderCode, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(order.customerName + " • " + order.customerPhone)
                        Text("Products LKR ${order.subtotalLkr} • Delivery LKR ${order.deliveryFeeLkr}")
                        Text("Status: " + order.status.uppercase(), color = MaterialTheme.colorScheme.primary)
                        Text(order.createdAt, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            Text(
                "Product photos are uploaded to the USE ME product gallery. Only shop owners can upload to their own shop; public images contain product content only.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
