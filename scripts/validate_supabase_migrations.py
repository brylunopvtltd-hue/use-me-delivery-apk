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

    if failed:
        return 1
    print("Migration syntax and static security checks passed. No database was modified.")
    return 0

if __name__ == "__main__":
    sys.exit(main())
