package lk.useme.superapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.math.RoundingMode

@Composable
fun OwnerFinanceScreen(user: SignedInUser, onBack: () -> Unit) {
    var data by remember { mutableStateOf<OwnerFinanceData?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var payoutMethod by remember { mutableStateOf("bank_transfer") }
    var payoutReference by remember { mutableStateOf("") }
    var payoutNote by remember { mutableStateOf("") }
    var busyBatchId by remember { mutableStateOf<String?>(null) }
    var actionMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(user.accessToken, refresh) {
        loading = true
        error = null
        try {
            data = OwnerFinanceRepository.load(user.accessToken)
        } catch (e: Exception) {
            error = e.message ?: "Unable to load Owner finance data."
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("← Owner workspace") }
            TextButton(onClick = { refresh += 1 }, enabled = !loading) { Text("Refresh") }
        }
        Text("Finance & settlements", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Live read-only view of order allocations, commission ledger and weekly settlement batches.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (loading) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator()
            }
        }
        error?.let {
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Finance data unavailable", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "This screen does not create sample records or change policy. The commission migration must first be installed on a non-production test backend.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        data?.let { finance ->
            FinanceMetric("Delivered merchandise revenue", finance.totalRevenue.toPlainString())
            FinanceMetric("Reseller commission", finance.totalResellerCommission.toPlainString())
            FinanceMetric("USE ME platform fees", finance.totalPlatformFee.toPlainString())
            FinanceMetric("Shop Owner proceeds", finance.totalShopProceeds.toPlainString())

            Text("Order allocations", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (finance.allocations.isEmpty()) Text("No financial allocations found.")
            finance.allocations.forEach { item ->
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.orderCode.ifBlank { item.id.take(8) }, fontWeight = FontWeight.Bold)
                        Text("Shop type: ${item.ownershipType.replace('_', ' ')}")
                        Text("Revenue LKR ${item.revenueLkr} • Cost LKR ${item.costLkr}")
                        Text("Gross profit LKR ${item.grossProfitLkr}")
                        Text("Reseller LKR ${item.resellerCommissionLkr} • Platform LKR ${item.platformFeeLkr}")
                        Text("Shop proceeds LKR ${item.shopProceedsLkr}")
                        Text("Payment reconciled: ${if (item.paymentReconciled) "Yes" else "No"} • Refund: ${item.refundStatus} • Settlement: ${item.settlementStatus}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Text("Settlement ledger", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (finance.ledger.isEmpty()) Text("No ledger entries found.")
            finance.ledger.forEach { item ->
                Card(shape = RoundedCornerShape(14.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${item.beneficiaryType.replace('_', ' ')} • LKR ${item.amountLkr}", fontWeight = FontWeight.SemiBold)
                        Text("${item.entryType.replace('_', ' ')} • ${item.status} • ${item.createdAt}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Text("Weekly settlement batches", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (finance.batches.isEmpty()) Text("No settlement batches prepared.")
            finance.batches.forEach { batch ->
                Card(shape = RoundedCornerShape(14.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${batch.weekStart} – ${batch.weekEnd}", fontWeight = FontWeight.SemiBold)
                        Text("Status: ${batch.status} • ${batch.createdAt}", style = MaterialTheme.typography.bodySmall)
                        if (batch.status == "prepared") {
                            Button(
                                onClick = {
                                    busyBatchId = batch.id
                                    actionMessage = null
                                    scope.launch {
                                        try {
                                            OwnerFinanceRepository.approveSettlementBatch(user.accessToken, batch.id)
                                            actionMessage = "Settlement batch approved."
                                            refresh += 1
                                        } catch (e: Exception) {
                                            actionMessage = e.message ?: "Could not approve this batch."
                                        } finally { busyBatchId = null }
                                    }
                                },
                                enabled = busyBatchId == null,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (busyBatchId == batch.id) "Approving…" else "Approve settlement batch") }
                        } else if (batch.status == "approved") {
                            Text("Only use this after the money has actually been transferred outside USE ME.", style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(
                                value = payoutMethod,
                                onValueChange = { payoutMethod = it.take(24) },
                                label = { Text("Method: bank_transfer / cash / mobile_wallet / other") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = payoutReference,
                                onValueChange = { payoutReference = it.take(120) },
                                label = { Text("External payment confirmation reference") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = payoutNote,
                                onValueChange = { payoutNote = it.take(500) },
                                label = { Text("Note (optional)") },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 2
                            )
                            Button(
                                onClick = {
                                    busyBatchId = batch.id
                                    actionMessage = null
                                    scope.launch {
                                        try {
                                            OwnerFinanceRepository.recordSettlementPaid(
                                                user.accessToken, batch.id, payoutMethod.trim(),
                                                payoutReference.trim(), payoutNote.trim()
                                            )
                                            payoutReference = ""
                                            payoutNote = ""
                                            actionMessage = "Manual payment confirmation recorded. No money was transferred by the app."
                                            refresh += 1
                                        } catch (e: Exception) {
                                            actionMessage = e.message ?: "Could not record payment confirmation."
                                        } finally { busyBatchId = null }
                                    }
                                },
                                enabled = busyBatchId == null && payoutReference.trim().length >= 3 &&
                                    payoutMethod in listOf("bank_transfer", "cash", "mobile_wallet", "other"),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (busyBatchId == batch.id) "Recording…" else "Record externally completed payment") }
                        } else if (batch.status == "paid") {
                            Text("Recorded method: ${batch.payoutMethod} • Reference: ${batch.payoutReference}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            actionMessage?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(4.dp))
            Text(
                "Read-only: no settlement approval, payout or payment is initiated from this screen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Back to Owner workspace") }
    }
}

@Composable
private fun FinanceMetric(label: String, value: String) {
    Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("LKR $value", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}
