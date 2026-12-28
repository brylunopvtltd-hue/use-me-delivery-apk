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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
fun CommissionSettingsScreen(user: SignedInUser, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var saveMessage by remember { mutableStateOf<String?>(null) }
    var changeReason by remember { mutableStateOf("Initial commission policy draft") }
    var thirdPartyReseller by remember { mutableStateOf("5") }
    var platformFee by remember { mutableStateOf("5") }
    var ownShopReseller by remember { mutableStateOf("20") }
    var reviewDays by remember { mutableStateOf("3") }
    var sampleSale by remember { mutableStateOf("1000") }
    var ownCost by remember { mutableStateOf("100") }
    var ownSale by remember { mutableStateOf("170") }

    val thirdPartyTotal = (thirdPartyReseller.toBigDecimalOrNull() ?: BigDecimal.ZERO) +
        (platformFee.toBigDecimalOrNull() ?: BigDecimal.ZERO)
    val sale = sampleSale.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val resellerRate = thirdPartyReseller.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val feeRate = platformFee.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val ownGrossProfit = (ownSale.toBigDecimalOrNull() ?: BigDecimal.ZERO) -
        (ownCost.toBigDecimalOrNull() ?: BigDecimal.ZERO)
    val ownRate = ownShopReseller.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val thirdResellerAmount = sale.multiply(resellerRate).divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
    val platformAmount = sale.multiply(feeRate).divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
    val ownCommission = if (ownGrossProfit.signum() > 0) {
        ownGrossProfit.multiply(ownRate).divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
    } else BigDecimal.ZERO

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onBack) { Text("← Owner workspace") }
            Text("DRAFT v1.0", color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold)
        }
        Text("Commission & settlements", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Owner-only draft configuration. Values shown here are a preview and are not saved to production.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Third-party Shop products", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                RateField("Reseller commission (%)", thirdPartyReseller) { thirdPartyReseller = it }
                RateField("USE ME platform fee (%)", platformFee) { platformFee = it }
                Text("Shop Owner share: ${(BigDecimal(100) - thirdPartyTotal).setScale(2, RoundingMode.HALF_UP)}%", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text("Example sale amount (LKR)", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(value = sampleSale, onValueChange = { sampleSale = it }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Text("Reseller: LKR ${thirdResellerAmount.toPlainString()}  •  USE ME: LKR ${platformAmount.toPlainString()}", style = MaterialTheme.typography.bodyMedium)
            }
        }

        Card(shape = RoundedCornerShape(18.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("USE ME-owned Shop products", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                RateField("Reseller share of gross profit (%)", ownShopReseller) { ownShopReseller = it }
                RateField("Product purchase cost (LKR)", ownCost) { ownCost = it }
                RateField("Discounted selling price (LKR)", ownSale) { ownSale = it }
                Text("Gross profit: LKR ${ownGrossProfit.setScale(2, RoundingMode.HALF_UP)}", fontWeight = FontWeight.SemiBold)
                Text("Reseller commission: LKR ${ownCommission.toPlainString()}", color = MaterialTheme.colorScheme.primary)
                Text("Additional platform fee: 0%", style = MaterialTheme.typography.bodySmall)
            }
        }

        Card(shape = RoundedCornerShape(18.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Refund review & settlement", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                RateField("Refund review period (calendar days)", reviewDays) { reviewDays = it }
                Text("Settlement cadence: Weekly", fontWeight = FontWeight.SemiBold)
                Text("Eligible only after delivery, review-window expiry, and payment reconciliation. COD requires cash handover confirmation; online payments require gateway receipt confirmation.", style = MaterialTheme.typography.bodySmall)
            }
        }

        Card(shape = RoundedCornerShape(18.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Save a new draft version", fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = changeReason,
                    onValueChange = { changeReason = it.take(240) },
                    label = { Text("Change reason") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
                Text("Saving creates an immutable draft version only. It does not activate the policy or change existing orders.", style = MaterialTheme.typography.bodySmall)
                saveMessage?.let { Text(it, color = if (it.startsWith("Saved")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
                val valid = thirdPartyReseller.toBigDecimalOrNull()?.let { it >= BigDecimal.ZERO } == true &&
                    platformFee.toBigDecimalOrNull()?.let { it >= BigDecimal.ZERO } == true &&
                    ownShopReseller.toBigDecimalOrNull()?.let { it in BigDecimal.ZERO..BigDecimal(100) } == true &&
                    thirdTotal <= BigDecimal(100) &&
                    reviewDays.toIntOrNull()?.let { it in 0..60 } == true &&
                    changeReason.isNotBlank()
                Button(
                    onClick = {
                        saving = true
                        saveMessage = null
                        scope.launch {
                            try {
                                val saved = OwnerFinanceRepository.saveCommissionDraft(
                                    token = user.accessToken,
                                    thirdPartyResellerPct = thirdPartyReseller,
                                    thirdPartyPlatformPct = platformFee,
                                    ownShopResellerPct = ownShopReseller,
                                    refundReviewDays = reviewDays.toInt(),
                                    changeReason = changeReason.trim()
                                )
                                saveMessage = "Saved draft v${saved.optInt("version_no")} successfully. It remains inactive."
                            } catch (e: Exception) {
                                saveMessage = e.message ?: "Unable to save draft."
                            } finally {
                                saving = false
                            }
                        }
                    },
                    enabled = valid && !saving,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (saving) "Saving…" else "Save draft only") }
            }
        }

        Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Not active in production", fontWeight = FontWeight.Bold)
                Text("This action saves a draft to the connected Supabase backend only when its migration is installed. It never activates the policy, creates payouts, or changes production settings by itself.", style = MaterialTheme.typography.bodySmall)
            }
        }
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Close commission settings") }
    }
}

@Composable
private fun RateField(label: String, value: String, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { input -> if (input.isEmpty() || input.matches(Regex("^\\d{0,6}(\\.\\d{0,2})?$"))) onValueChange(input) },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )
}
