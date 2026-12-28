from pathlib import Path
import sys

from pglast import parse_sql

ROOT = Path(__file__).resolve().parents[1]
MIGRATIONS = ROOT / "supabase" / "migrations"

def main() -> int:
    files = sorted(MIGRATIONS.glob("*.sql"))
    if not files:
        print("No Supabase migration SQL files found.")
        return 1

    failed = False
    for path in files:
        sql = path.read_text(encoding="utf-8")
        try:
            parse_sql(sql)
        except Exception as exc:
            print(f"SQL parse failed: {path.relative_to(ROOT)}: {exc}")
            failed = True
            continue
        print(f"SQL syntax OK: {path.relative_to(ROOT)}")

    target = MIGRATIONS / "20261228180000_role_delivery_workflow_hardening.sql"
    if target.exists():
        sql = target.read_text(encoding="utf-8")
        required = {
            "safe signup role": "assigned_role := 'reseller';",
            "requested role separated from trusted role": "add column if not exists requested_role text",
            "inactive signup": "active_state := false;",
            "catalogue shop approval": "s.status = 'approved'",
            "atomic rider claim": "create or replace function public.claim_delivery_job",
            "rider-owned status changes": "create or replace function public.update_rider_delivery_status",
            "RPC-only order writes": "revoke insert, update, delete on public.orders from authenticated",
            "RPC-only item writes": "revoke insert, update, delete on public.order_items from authenticated",
            "RPC-only delivery job writes": "revoke insert, update, delete on public.delivery_jobs from authenticated",
            "owner approval RPC": "create or replace function public.useme_approve_profile",
            "atomic reseller order": "create or replace function public.create_reseller_order",
            "staff fulfilment transition": "create or replace function public.staff_set_order_status",
            "rider order detail scope": 'create policy "orders read scoped"',
            "stock reservation": "set stock = stock - v_quantity",
            "duplicate product lines rejected": "count(distinct (e.value ->> 'product_id')::uuid)",
            "order item cap": "jsonb_array_length(p_items) > 50",
            "stock restoration on cancellation": "set stock = stock + v_item.quantity",
            "product gallery table": "create table if not exists public.product_images",
            "product image bucket": "'useme-products'",
            "storage upload policy": 'create policy "USE ME product image upload"',
            "qualified storage object path": "storage.foldername(storage.objects.name)",
            "hashed delivery OTP": "extensions.crypt(v_delivery_otp, extensions.gen_salt('bf'))",
            "private OTP storage": "create table if not exists public.order_delivery_secrets",
            "private OTP table access revoked": "revoke all on table public.order_delivery_secrets from public, anon, authenticated",
            "OTP verification before delivery": "extensions.crypt(p_delivery_otp, v_otp_hash) <> v_otp_hash",
            "OTP failed attempt tracking": "failed_attempts = failed_attempts + 1",
            "OTP temporary lockout": "interval '15 minutes'",
            "no direct rider job update": 'drop policy if exists "rider accept or owner manage jobs"',
            "trigger RPC execution revoked": "revoke execute on function public.useme_handle_new_auth_user()",
            "privacy-safe audit function": "create or replace function public.useme_log_activity",
            "audit trigger for order writes": "create trigger useme_audit_orders",
        }
        for label, fragment in required.items():
            if fragment not in sql:
                print(f"Missing security invariant: {label}")
                failed = True
        if "pg_catalog.coalesce(" in sql.lower():
            print("Invalid schema-qualified COALESCE expression found.")
            failed = True

        if sql.count("commit;") != 1:
            print("Migration must contain exactly one transaction commit.")
            failed = True
        if sql.count("create or replace function public.staff_set_order_status") != 1:
            print("Duplicate or missing staff order transition function.")
            failed = True
        if sql.count("create table if not exists public.product_images") != 1:
            print("Duplicate or missing product image gallery table.")
            failed = True
        if sql.count("as $") != sql.count("$;"):
            print("Unbalanced PL/pgSQL dollar-quote delimiters.")
            failed = True
        if "service_role" in sql.lower():
            print("Service-role references are not allowed in this client migration.")
            failed = True

    commission = MIGRATIONS / "20261228190000_commission_settlement_draft.sql"
    if commission.exists():
        sql = commission.read_text(encoding="utf-8")
        required_commission = {
            "draft policy defaults": "values (1, 'draft', 5, 5, 20, 3, 'weekly'",
            "single active policy": "commission_policy_one_active",
            "owner-only draft save": "create or replace function public.useme_save_commission_policy_draft",
            "separate explicit activation": "create or replace function public.useme_activate_commission_policy",
            "shop ownership classification": "create or replace function public.useme_set_shop_commission_type",
            "private product cost table": "create table if not exists public.product_costs",
            "private order cost snapshots": "create table if not exists public.order_item_cost_snapshots",
            "cost snapshot trigger": "create trigger useme_order_item_cost_snapshot",
            "delivered-order allocation snapshot": "create or replace function public.useme_snapshot_order_financials",
            "three-day review hold": "review_expires_at",
            "refund adjustment ledger": "refund_adjustment",
            "owner payment reconciliation": "create or replace function public.useme_reconcile_order_payment",
            "weekly settlement preparation": "create or replace function public.useme_prepare_weekly_settlement",
            "settlement never auto-pays": "status text not null default 'prepared'",
            "no client direct financial writes": "revoke insert, update, delete on public.commission_policy_versions",
        }
        for label, fragment in required_commission.items():
            if fragment not in sql:
                print(f"Missing commission/settlement invariant: {label}")
                failed = True
        if "create or replace function public.useme_activate_commission_policy" in sql:
            activation = sql.split("create or replace function public.useme_activate_commission_policy",1)[1]
            if "grant execute" not in activation:
                print("Commission activation RPC must be owner-authenticated only.")
                failed = True
        if sql.count("commit;") != 1:
            print("Commission migration must contain exactly one transaction commit.")
            failed = True

    settlement = MIGRATIONS / "20261228200000_manual_settlement_approval.sql"
    if settlement.exists():
        sql = settlement.read_text(encoding="utf-8")
        required_settlement = {
            "Owner-only batch approval": "create or replace function public.useme_approve_weekly_settlement",
            "prepared batch required": "v_batch.status <> 'prepared'",
            "eligible reconciled ledger required": "a.payment_reconciled",
            "explicit manual payout confirmation": "create or replace function public.useme_record_weekly_settlement_paid",
            "external payout reference required": "length(v_reference) < 3",
            "approved batch required before paid": "v_batch.status <> 'approved'",
            "ledger paid only after confirmation": "update public.settlement_ledger set status = 'paid'",
            "payout never executed automatically": "payout_reference = v_reference",
        }
        for label, fragment in required_settlement.items():
            if fragment not in sql:
                print(f"Missing settlement approval invariant: {label}")
                failed = True
        for signature in (
            "public.useme_approve_weekly_settlement(uuid)",
            "public.useme_record_weekly_settlement_paid(uuid,text,text,text)",
        ):
            if f"grant execute on function {signature} to authenticated" not in sql:
                print(f"Settlement RPC missing authenticated grant: {signature}")
                failed = True
        if sql.count("commit;") != 1:
            print("Manual settlement migration must contain exactly one transaction commit.")
            failed = True

    if failed:
        return 1
    print("Migration syntax and static security checks passed. No database was modified.")
    return 0

if __name__ == "__main__":
    sys.exit(main())
