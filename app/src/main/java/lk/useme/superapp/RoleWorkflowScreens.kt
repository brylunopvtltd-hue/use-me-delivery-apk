package lk.useme.superapp

import android.content.Intent
import androidx.compose.ui.platform.LocalContext

import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale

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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private data class CartLine(val product: CatalogueProduct, val quantity: Int)

@Composable
fun ResellerPortalScreen(user: SignedInUser, onSignOut: () -> Unit) {
    var products by remember { mutableStateOf<List<CatalogueProduct>>(emptyList()) }
    var myOrders by remember { mutableStateOf<List<ResellerOrderRecord>>(emptyList()) }
    var commissions by remember { mutableStateOf<List<CommissionRecord>>(emptyList()) }
    var cart by remember { mutableStateOf<List<CartLine>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var customerName by remember { mutableStateOf("") }
    var customerPhone by remember { mutableStateOf("") }
    var deliveryAddress by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var deliveryFee by remember { mutableStateOf("0") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(user.accessToken, refresh) {
        loading = true
        error = null
        try {
            products = RoleWorkflowRepository.loadCatalogue(user.accessToken)
            myOrders = RoleWorkflowRepository.loadResellerOrders(user.userId, user.accessToken)
            commissions = RoleWorkflowRepository.loadCommissions(user.userId, user.accessToken)
        } catch (e: Exception) {
            error = e.message ?: "Unable to load the reseller catalogue."
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PortalHeader("Reseller Portal", onSignOut)
        Text("Product catalogue", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Choose products from one approved shop and build a customer order.", style = MaterialTheme.typography.bodySmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = { refresh += 1 }, enabled = !loading) { Text("Refresh catalogue") }
        }
        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Text("  Loading approved products…")
            }
        }
        error?.let { PortalError(it) }
        if (!loading && error == null && products.isEmpty()) {
            Text("No active products are currently available from approved shops.")
        }
        products.forEach { product ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(product.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(product.shopName.ifBlank { "Approved USE ME shop" }, style = MaterialTheme.typography.labelMedium)
                    product.imageUrls.forEach { imageUrl ->
                        AsyncImage(
                            model = imageUrl,
                            contentDescription = product.name + " product photo",
                            modifier = Modifier.fillMaxWidth().height(180.dp),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Text("LKR ${product.priceLkr}  •  Available: ${product.stock}")
                    if (product.description.isNotBlank()) Text(product.description, style = MaterialTheme.typography.bodySmall)
                    TextButton(
                        onClick = {
                            val shareText = buildString {
                                append(product.name)
                                append("\nShop: ")
                                append(product.shopName)
                                append("\nPrice: LKR ")
                                append(product.priceLkr)
                                if (product.description.isNotBlank()) {
                                    append("\n")
                                    append(product.description)
                                }
                                append("\nAvailable through USE ME")
                            }
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Share product"))
                        }
                    ) { Text("Share product") }
                    Button(
                        onClick = {
                            error = null
                            notice = null
                            val currentShop = cart.firstOrNull()?.product?.shopId
                            if (currentShop != null && currentShop != product.shopId) {
                                error = "One order can contain products from one shop. Submit this cart before choosing another shop."
                            } else {
                                val existing = cart.firstOrNull { it.product.id == product.id }
                                if (existing == null) {
                                    cart = cart + CartLine(product, 1)
                                    notice = "${product.name} added to the order."
                                } else if (existing.quantity < product.stock) {
                                    cart = cart.map { if (it.product.id == product.id) it.copy(quantity = it.quantity + 1) else it }
                                    notice = "${product.name} quantity increased."
                                } else {
                                    error = "Quantity cannot exceed available stock."
                                }
                            }
                        },
                        enabled = product.stock > 0 && !busy
                    ) { Text("Add to order") }
                }
            }
        }

        if (cart.isNotEmpty()) {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Customer order", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    cart.forEach { line ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(line.product.name, fontWeight = FontWeight.SemiBold)
                                Text("LKR ${line.product.priceLkr} × ${line.quantity}", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(
                                onClick = {
                                    cart = cart.mapNotNull {
                                        if (it.product.id != line.product.id) it
                                        else if (it.quantity <= 1) null else it.copy(quantity = it.quantity - 1)
                                    }
                                }
                            ) { Text("−") }
                            Text(line.quantity.toString())
                            TextButton(
                                onClick = {
                                    if (line.quantity < line.product.stock) {
                                        cart = cart.map { if (it.product.id == line.product.id) it.copy(quantity = it.quantity + 1) else it }
                                    } else {
                                        error = "Quantity cannot exceed available stock."
                                    }
                                }
                            ) { Text("+") }
                        }
                    }
                    OutlinedTextField(customerName, { customerName = it }, label = { Text("Customer name") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy)
                    OutlinedTextField(customerPhone, { customerPhone = it }, label = { Text("Customer phone") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                    OutlinedTextField(deliveryAddress, { deliveryAddress = it }, label = { Text("Delivery address") }, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                    OutlinedTextField(notes, { notes = it }, label = { Text("Order notes (optional)") }, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                    OutlinedTextField(deliveryFee, { deliveryFee = it }, label = { Text("Delivery fee (LKR)") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Text("Product subtotal is calculated by the secure backend. Stock is reserved when the order is accepted by the server.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(
                        onClick = {
                            val shopId = cart.first().product.shopId
                            if (customerName.isBlank() || customerPhone.isBlank() || deliveryAddress.isBlank()) {
                                error = "Enter the customer name, phone number, and delivery address."
                            } else {
                                busy = true
                                error = null
                                notice = null
                                scope.launch {
                                    try {
                                        val created = RoleWorkflowRepository.createOrder(
                                            shopId, customerName, customerPhone, deliveryAddress,
                                            notes, deliveryFee,
                                            cart.map { it.product.id to it.quantity },
                                            user.accessToken
                                        )
                                        cart = emptyList()
                                        customerName = ""
                                        customerPhone = ""
                                        deliveryAddress = ""
                                        notes = ""
                                        deliveryFee = "0"
                                        notice = "Order ${created.orderCode} submitted. Customer delivery OTP: ${created.deliveryOtp}. Share this code with the customer; the Rider must enter it at handover."
                                        refresh += 1
                                    } catch (e: Exception) {
                                        error = e.message ?: "The order could not be submitted."
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        },
                        enabled = !busy && customerName.isNotBlank() && customerPhone.isNotBlank() && deliveryAddress.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Text("Submit customer order")
                    }
                    TextButton(onClick = { cart = emptyList(); error = null }) { Text("Clear order") }
                }
            }
        }
        notice?.let { PortalNotice(it) }

        Text("My orders (${myOrders.size})", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (!loading && myOrders.isEmpty() && error == null) {
            Text("You have not submitted any orders yet.")
        }
        myOrders.forEach { order ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(order.orderCode, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Status: " + order.status.uppercase(), color = MaterialTheme.colorScheme.primary)
                    Text("Products LKR ${order.subtotalLkr} • Delivery LKR ${order.deliveryFeeLkr}")
                    Text("Commission on order: LKR ${order.commissionLkr}", style = MaterialTheme.typography.bodySmall)
                    Text(order.createdAt, style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        Text("Commission ledger (${commissions.size})", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (!loading && commissions.isEmpty() && error == null) {
            Text("No commission entries have been posted. Commission rates and settlement rules must be configured by the Owner before earnings are calculated.")
        }
        commissions.forEach { entry ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.orderCode.ifBlank { "Order commission" }, fontWeight = FontWeight.SemiBold)
                        Text(entry.status.uppercase(), style = MaterialTheme.typography.labelSmall)
                    }
                    Text("LKR ${entry.amountLkr}", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun StaffPortalScreen(user: SignedInUser, onSignOut: () -> Unit) {
    var orders by remember { mutableStateOf<List<WorkflowOrder>>(emptyList()) }
    var workHistory by remember { mutableStateOf<List<WorkHistoryRecord>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busyOrderId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(user.accessToken, refresh) {
        loading = true
        error = null
        try {
            orders = RoleWorkflowRepository.loadStaffOrders(user.accessToken)
            workHistory = RoleWorkflowRepository.loadWorkHistory(user.userId, user.accessToken)
        } catch (e: Exception) {
            error = e.message ?: "Unable to load the staff order queue."
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PortalHeader("Staff Work Portal", onSignOut)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Order processing", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = { refresh += 1 }, enabled = !loading) { Text("Refresh") }
        }
        Text("Move each order through the approved packing stages. Marking an order ready creates its rider queue entry.", style = MaterialTheme.typography.bodySmall)
        if (loading) CircularProgressIndicator(Modifier.size(22.dp))
        error?.let { PortalError(it) }
        if (!loading && error == null && orders.isEmpty()) Text("There are no submitted or processing orders right now.")
        orders.forEach { order ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(order.orderCode, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(order.customerName + " • " + order.customerPhone)
                    Text(order.deliveryAddress, style = MaterialTheme.typography.bodySmall)
                    if (order.items.isNotEmpty()) {
                        Text("Items to pack", fontWeight = FontWeight.SemiBold)
                        order.items.forEach { item -> Text("• " + item, style = MaterialTheme.typography.bodySmall) }
                    }
                    Text("Products: LKR ${order.subtotalLkr}  •  Delivery: LKR ${order.deliveryFeeLkr}")
                    Text("Status: " + order.status.uppercase(), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    val next = if (order.status == "submitted") "processing" else "ready"
                    Button(
                        onClick = {
                            busyOrderId = order.id
                            error = null
                            notice = null
                            scope.launch {
                                try {
                                    RoleWorkflowRepository.setStaffOrderStatus(order.id, next, user.accessToken)
                                    notice = "${order.orderCode} moved to ${next.uppercase()}."
                                    refresh += 1
                                } catch (e: Exception) {
                                    error = e.message ?: "Could not update this order."
                                } finally {
                                    busyOrderId = null
                                }
                            }
                        },
                        enabled = busyOrderId == null,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (busyOrderId == order.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Text(if (next == "processing") "Start processing" else "Mark ready for rider")
                    }
                }
            }
        }
        notice?.let { PortalNotice(it) }
        Text("My work history (${workHistory.size})", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (!loading && workHistory.isEmpty() && error == null) {
            Text("Your completed actions will appear here.")
        }
        workHistory.forEach { event ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(event.action.uppercase() + " • " + event.entityType.replace("_", " "), fontWeight = FontWeight.SemiBold)
                    if (event.detail.isNotBlank()) Text(event.detail, style = MaterialTheme.typography.bodySmall)
                    Text(event.createdAt, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
fun RiderPortalScreen(user: SignedInUser, onSignOut: () -> Unit) {
    var deliveries by remember { mutableStateOf<List<RiderDelivery>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busyJobId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var otpInputs by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(user.userId, user.accessToken, refresh) {
        loading = true
        error = null
        try {
            deliveries = RoleWorkflowRepository.loadRiderDeliveries(user.userId, user.accessToken)
        } catch (e: Exception) {
            error = e.message ?: "Unable to load delivery jobs."
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PortalHeader("Delivery Rider Portal", onSignOut)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Available & assigned jobs", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = { refresh += 1 }, enabled = !loading) { Text("Refresh") }
        }
        if (loading) CircularProgressIndicator(Modifier.size(22.dp))
        error?.let { PortalError(it) }
        if (!loading && error == null && deliveries.isEmpty()) Text("No available or assigned deliveries right now.")
        deliveries.forEach { delivery ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(delivery.orderCode, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(delivery.customerName)
                    Text(delivery.customerPhone)
                    Text(delivery.deliveryAddress, style = MaterialTheme.typography.bodySmall)
                    Text("Delivery status: " + delivery.status.replace("_", " ").uppercase(), color = MaterialTheme.colorScheme.primary)
                    if (delivery.status == "picked_up") {
                        OutlinedTextField(
                            value = otpInputs[delivery.id].orEmpty(),
                            onValueChange = { value ->
                                otpInputs = otpInputs + (delivery.id to value.filter { it.isDigit() }.take(8))
                            },
                            label = { Text("8-digit customer delivery OTP") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            enabled = busyJobId == null
                        )
                    }
                    val next = when (delivery.status) {
                        "waiting" -> "claim"
                        "accepted" -> "picked_up"
                        "picked_up" -> "delivered"
                        else -> null
                    }
                    if (next != null) {
                        Button(
                            onClick = {
                                busyJobId = delivery.id
                                error = null
                                notice = null
                                scope.launch {
                                    try {
                                        if (next == "claim") {
                                            RoleWorkflowRepository.claimDelivery(delivery.id, user.accessToken)
                                            notice = "${delivery.orderCode} accepted by your account."
                                        } else {

                                            RoleWorkflowRepository.updateDelivery(
                                                delivery.id, next, user.accessToken,
                                                if (next == "delivered") otpInputs[delivery.id] else null
                                            )
                                            if (next == "delivered") otpInputs = otpInputs - delivery.id
                                            notice = "${delivery.orderCode} updated to ${next.uppercase()}."
                                        }
                                        refresh += 1
                                    } catch (e: Exception) {
                                        error = e.message ?: "Could not update this delivery."
                                    } finally {
                                        busyJobId = null
                                    }
                                }
                            },
                            enabled = busyJobId == null && (next != "delivered" || otpInputs[delivery.id]?.length == 8),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (busyJobId == delivery.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Text(
                                when (next) {
                                    "claim" -> "Accept delivery"
                                    "picked_up" -> "Confirm parcel picked up"
                                    else -> "Confirm delivered"
                                }
                            )
                        }
                    }
                }
            }
        }
        notice?.let { PortalNotice(it) }
        Text("Delivery completion is protected by a customer OTP. Photo proof is not enabled yet and needs a separate reviewed storage workflow.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PortalHeader(title: String, onSignOut: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text("USE ME", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        TextButton(onClick = onSignOut) { Text("Sign out") }
    }
}

@Composable
private fun PortalError(message: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Text(message, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
    }
}

@Composable
private fun PortalNotice(message: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Text(message, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}
