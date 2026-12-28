# USE ME Commission & Settlement Policy — Draft v1.0

**Status:** Draft only. Not approved for production activation.
**Effective date:** Not set. No live Supabase or production configuration has been changed.

## 1. Scope and ownership

This policy applies to marketplace orders fulfilled through USE ME. The Owner is the only role permitted to create, edit, activate, or deactivate commission rules. Every change must record the actor, timestamp, previous values, new values, and reason in the audit log.

Rules are versioned. Each order snapshots the applicable rule version and calculated amounts at order creation. Later rule changes must never recalculate historical orders.

## 2. Third-party Shop Owner products

For eligible merchandise subtotal after item-level and order-level discounts, excluding delivery charges and separately stated taxes:

- Reseller commission: 5% of eligible merchandise subtotal.
- USE ME platform fee: 5% of eligible merchandise subtotal.
- Shop Owner merchandise proceeds: 90% of eligible merchandise subtotal.

Example for LKR 1,000 eligible merchandise subtotal: reseller LKR 50; USE ME platform fee LKR 50; Shop Owner proceeds LKR 900.

The platform fee and reseller commission are separate allocations. Gateway fees, taxes, delivery costs, packaging, promotions funded by a party, and other adjustments must be recorded separately and must not be silently deducted from these allocations. Their payer and accounting treatment require a separate Owner-approved setting/agreement.

## 3. USE ME-owned Shop products

- No additional marketplace platform fee is charged to USE ME.
- Reseller commission: 20% of positive gross profit for the eligible items.
- Gross profit for this draft means discounted merchandise revenue less recorded unit purchase cost multiplied by fulfilled quantity.
- Remaining gross profit after reseller commission belongs to USE ME before other operating expenses.

Example: purchase cost LKR 100, eligible selling price LKR 170, gross profit LKR 70, reseller commission LKR 14, remaining gross profit LKR 56.

Packaging, payment fees, delivery costs, taxes, and overhead are tracked separately and are not silently included in product purchase cost. If gross profit is zero or negative, commission is zero; do not create a negative commission.

## 4. Currency and rounding

All ledger amounts are stored in LKR with exact decimal arithmetic (never binary floating-point). The final payable amount is rounded to the nearest LKR 0.01. Percentage calculations are performed on the eligible subtotal before rounding. The sum of allocations must reconcile exactly to the eligible merchandise subtotal; any fractional-cent residual is assigned to Shop Owner proceeds so no value is created or lost.

## 5. Delivery, returns, and refund review

- Return/refund review window: 3 calendar days from the delivered timestamp.
- The window is a settlement hold, not a promise that every item is returnable; applicable consumer/merchant return rules still apply.
- A refund or dispute opened during the review window places the affected amount on hold until resolved.
- Full refund: reverse the related reseller commission and platform fee and reduce Shop Owner proceeds by the refunded eligible merchandise amount.
- Partial refund: recompute allocations on the retained eligible merchandise amount and post adjustment ledger entries; never edit/delete original ledger entries.
- Cancelled or undelivered orders: no commission or platform fee is earned. Release reserved stock and reverse provisional allocations as applicable.
- Chargebacks, fraud, and post-settlement refunds create traceable negative adjustment entries; they must not silently rewrite paid settlement history.

## 6. Weekly settlement

- Settlement cadence: weekly.
- The exact weekday, cutoff timezone, and payout execution time remain Owner-configurable and are not set by this draft.
- Only delivered orders whose 3-calendar-day review window has expired and whose payment has been reconciled are eligible.
- COD orders are eligible only after cash collection and handover/reconciliation are confirmed.
- Online orders are eligible only after the payment gateway confirms receipt/settlement.
- Unpaid, disputed, refunded, or unreconciled amounts remain pending or on hold.
- Shop Owner payouts, reseller commission payable, USE ME platform revenue, COD cash, gateway receipts, and refunds must have separate ledger balances and settlement records.
- A settlement batch must be idempotent: rerunning it cannot pay or post the same order allocation twice.

## 7. Required ledger dimensions

Persist, at minimum: order ID, order line ID where applicable, shop ID, product ownership type (third-party / USE ME-owned), reseller ID, rule version, eligible merchandise subtotal, discount allocation, purchase cost snapshot for USE ME-owned products, reseller commission, platform fee, Shop Owner proceeds, delivery fee, tax, gateway fee, payment method/status, delivery timestamp, review-window expiry, refund/chargeback adjustments, settlement batch ID/status, and audit metadata.

## 8. Owner Finance views

Provide separate views for gross merchandise sales, reseller commission payable/paid, platform fee revenue, Shop Owner payable/paid, own-shop gross profit, COD collected/handed over, online payments received, refunds/chargebacks, pending holds, and weekly settlement history. Do not display sample/demo financial transactions as real data.

## 9. Activation gate

This document is a draft implementation specification only. Do not apply migrations to production, alter live commission settings, initiate payouts, or activate the policy without explicit Owner approval after code review and tests.
