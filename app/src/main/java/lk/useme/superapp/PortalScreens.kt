package lk.useme.superapp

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
