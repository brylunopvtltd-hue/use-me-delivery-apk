package lk.useme.superapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.math.BigDecimal

data class FinanceAllocation(
    val id: String,
    val orderCode: String,
    val ownershipType: String,
    val revenueLkr: String,
    val costLkr: String,
    val grossProfitLkr: String,
    val resellerCommissionLkr: String,
    val platformFeeLkr: String,
    val shopProceedsLkr: String,
    val refundStatus: String,
    val paymentReconciled: Boolean,
    val settlementStatus: String
)

data class FinanceLedgerEntry(
    val id: String,
    val beneficiaryType: String,
    val amountLkr: String,
    val entryType: String,
    val status: String,
    val createdAt: String
)

data class FinanceSettlementBatch(
    val id: String,
    val weekStart: String,
    val weekEnd: String,
    val status: String,
    val createdAt: String,
    val payoutMethod: String,
    val payoutReference: String
)

data class OwnerFinanceData(
    val allocations: List<FinanceAllocation>,
    val ledger: List<FinanceLedgerEntry>,
    val batches: List<FinanceSettlementBatch>
) {
    val totalRevenue: BigDecimal get() = allocations.sumOf { it.revenueLkr.toBigDecimalOrNull() ?: BigDecimal.ZERO }
    val totalResellerCommission: BigDecimal get() = allocations.sumOf { it.resellerCommissionLkr.toBigDecimalOrNull() ?: BigDecimal.ZERO }
    val totalPlatformFee: BigDecimal get() = allocations.sumOf { it.platformFeeLkr.toBigDecimalOrNull() ?: BigDecimal.ZERO }
    val totalShopProceeds: BigDecimal get() = allocations.sumOf { it.shopProceedsLkr.toBigDecimalOrNull() ?: BigDecimal.ZERO }
}

object OwnerFinanceRepository {
    private val baseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val publishableKey: String get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun saveCommissionDraft(
        token: String,
        thirdPartyResellerPct: String,
        thirdPartyPlatformPct: String,
        ownShopResellerPct: String,
        refundReviewDays: Int,
        changeReason: String
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("p_third_party_reseller_pct", thirdPartyResellerPct.toBigDecimal())
            .put("p_third_party_platform_pct", thirdPartyPlatformPct.toBigDecimal())
            .put("p_own_shop_reseller_gross_profit_pct", ownShopResellerPct.toBigDecimal())
            .put("p_refund_review_days", refundReviewDays)
            .put("p_change_reason", changeReason)
        val connection = (URL("$baseUrl/rest/v1/rpc/useme_save_commission_policy_draft").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching {
                    val json = JSONObject(response)
                    json.optString("message").ifBlank { json.optString("details") }
                        .ifBlank { json.optString("hint") }.ifBlank { json.optString("code") }
                }.getOrDefault("")
                throw IllegalStateException(detail.ifBlank { "Could not save commission draft (HTTP $status)." })
            }
            JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun load(token: String): OwnerFinanceData = withContext(Dispatchers.IO) {
        val allocations = request(
            "order_financial_allocations?select=id,ownership_type,eligible_merchandise_lkr,cost_snapshot_lkr,gross_profit_lkr,reseller_commission_lkr,platform_fee_lkr,shop_owner_proceeds_lkr,refund_status,payment_reconciled,settlement_status,orders(order_code)&order=delivered_at.desc&limit=200",
            token
        ) as JSONArray
        val ledger = request(
            "settlement_ledger?select=id,beneficiary_type,amount_lkr,entry_type,status,created_at&order=created_at.desc&limit=200",
            token
        ) as JSONArray
        val batches = request(
            "settlement_batches?select=id,batch_week_start,batch_week_end,status,created_at,payout_method,payout_reference&order=created_at.desc&limit=30",
            token
        ) as JSONArray

        OwnerFinanceData(
            allocations = (0 until allocations.length()).map { i ->
                val row = allocations.getJSONObject(i)
                FinanceAllocation(
                    id = row.optString("id"),
                    orderCode = row.optJSONObject("orders")?.optString("order_code").orEmpty(),
                    ownershipType = row.optString("ownership_type"),
                    revenueLkr = row.optString("eligible_merchandise_lkr", "0"),
                    costLkr = row.optString("cost_snapshot_lkr", "0"),
                    grossProfitLkr = row.optString("gross_profit_lkr", "0"),
                    resellerCommissionLkr = row.optString("reseller_commission_lkr", "0"),
                    platformFeeLkr = row.optString("platform_fee_lkr", "0"),
                    shopProceedsLkr = row.optString("shop_owner_proceeds_lkr", "0"),
                    refundStatus = row.optString("refund_status"),
                    paymentReconciled = row.optBoolean("payment_reconciled"),
                    settlementStatus = row.optString("settlement_status")
                )
            },
            ledger = (0 until ledger.length()).map { i ->
                val row = ledger.getJSONObject(i)
                FinanceLedgerEntry(
                    id = row.optString("id"),
                    beneficiaryType = row.optString("beneficiary_type"),
                    amountLkr = row.optString("amount_lkr"),
                    entryType = row.optString("entry_type"),
                    status = row.optString("status"),
                    createdAt = row.optString("created_at")
                )
            },
            // Payout confirmation metadata is stored on settlement batches, not ledger entries.
            batches = (0 until batches.length()).map { i ->
                val row = batches.getJSONObject(i)
                FinanceSettlementBatch(
                    id = row.optString("id"),
                    weekStart = row.optString("batch_week_start"),
                    weekEnd = row.optString("batch_week_end"),
                    status = row.optString("status"),
                    createdAt = row.optString("created_at"),
                    payoutMethod = row.optString("payout_method"),
                    payoutReference = row.optString("payout_reference")
                )
            }
        )
    }

    suspend fun approveSettlementBatch(token: String, batchId: String): JSONObject =
        callRpc(token, "useme_approve_weekly_settlement", JSONObject().put("p_batch_id", batchId))

    suspend fun recordSettlementPaid(
        token: String,
        batchId: String,
        method: String,
        reference: String,
        note: String
    ): JSONObject = callRpc(
        token,
        "useme_record_weekly_settlement_paid",
        JSONObject()
            .put("p_batch_id", batchId)
            .put("p_payout_method", method)
            .put("p_payout_reference", reference)
            .put("p_payout_note", note)
    )

    private suspend fun callRpc(token: String, function: String, payload: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            val connection = (URL("$baseUrl/rest/v1/rpc/$function").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("apikey", publishableKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            try {
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    val detail = runCatching {
                        val json = JSONObject(response)
                        json.optString("message").ifBlank { json.optString("details") }
                            .ifBlank { json.optString("hint") }.ifBlank { json.optString("code") }
                    }.getOrDefault("")
                    throw IllegalStateException(detail.ifBlank { "Settlement action failed (HTTP $status)." })
                }
                JSONObject(response)
            } finally {
                connection.disconnect()
            }
        }

    private fun request(path: String, token: String): Any {
        val connection = (URL("$baseUrl/rest/v1/$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching {
                    val json = JSONObject(response)
                    json.optString("message").ifBlank { json.optString("details") }
                        .ifBlank { json.optString("hint") }.ifBlank { json.optString("code") }
                }.getOrDefault("")
                throw IllegalStateException(
                    detail.ifBlank {
                        if (status == 404 || status == 400) "Finance tables are not installed on this backend yet. No production changes were made."
                        else "Finance data request failed (HTTP $status)."
                    }
                )
            }
            return JSONArray(response)
        } finally {
            connection.disconnect()
        }
    }
}
