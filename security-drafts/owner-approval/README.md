# USE ME Owner Approval System — Draft 04

**Status: source draft only. Not deployed. No production database changes made.**

## Verified live baseline (2026-12-30)

- Production Supabase project is active and healthy (Postgres 17).
- `profiles` currently contains `role` and `is_active`; `requested_role` and `approval_status` are not yet columns.
- Current roles: `owner`, `shop_owner`, `reseller`, `staff`, `rider`.
- One active Owner profile exists. No account identifiers or credentials are included here.
- Existing auth trigger `useme_on_auth_user_created` remains enabled. It creates non-Owner profiles inactive and currently assigns their requested role directly to `profiles.role`.
- Its function is SECURITY DEFINER; EXECUTE was previously revoked from PUBLIC, anon and authenticated. Do not remove or replace the existing Owner bootstrap logic.
- Current RLS policies mostly trust JWT role and do not consistently verify `profiles.is_active`.
- The existing auth trigger already marks new non-Owner profiles inactive, but stores the requested role directly in `profiles.role`; Draft 04 normalizes that to reseller and keeps the request separately.
- Existing product-read policy incorrectly checks `shops.status` against both `approved` and `active`, although the shop status constraint allows only `pending`, `approved`, and `suspended`.

## Draft 04 files

- `owner_approval_schema_draft_04.sql`: approval fields, active-profile RLS guard, corrected product visibility, signup normalization trigger, and an internal finalize-and-audit RPC.
- `owner-approval/index.ts`: Owner-only Edge Function, using a pinned Supabase JS SDK version.
- This README: test and rollout plan.

## Intended workflow

1. New signup requests `shop_owner`, `reseller`, `staff`, or `rider`.
2. Existing auth trigger remains first and preserves Owner bootstrap. The second `zz_` trigger runs after it and forces every non-Owner profile to `role=reseller`, `is_active=false`, `approval_status=pending`; requested role is stored only for display.
3. The second `zz_` trigger preserves any Owner profile (including an inactive Owner needing recovery) and normalizes only non-Owner signups. Pending users can read only their own profile status. Restrictive policies block inactive/pending/rejected users from business tables.
4. An active Owner authenticates through Supabase Auth. The Edge Function checks the verified user, trusted `app_metadata.role`, and active Owner profile.
5. The function atomically claims a pending request as `reviewing`, updates trusted Auth metadata, then calls a service-role-only database RPC.
6. The RPC finalizes profile role/status and writes the audit event in one database transaction.
7. If Auth or RPC finalization fails, the account remains inactive; compensation attempts restore the previous Auth metadata and pending state.
8. Approved users must refresh their session or sign in again to receive the trusted role claim. Rejected users remain inactive.

## Security design decisions

- Existing business ownership/row-scope policies are preserved. A new **restrictive** active-profile policy is layered over them, rather than dropping and recreating all policies. The `profiles` backfill keeps inactive users pending and does not auto-reactivate an inactive Owner.
- The existing product read policy alone is replaced to use `shops.status='approved'` and `products.status='active'` as separate checks.
- Authorization reads signed `app_metadata` and the live profile. User-editable `raw_user_meta_data` is display-only and never grants access.
- Internal helper is in the non-exposed `private` schema with a fixed empty search path and restricted EXECUTE.
- Finalize RPC is in `public` only because PostgREST RPC is used by the Edge Function. EXECUTE is revoked from PUBLIC, anon and authenticated and granted only to service_role. It uses a fixed empty search path and schema-qualified objects.
- Edge Function requires JWT verification, validates the token with Auth `getUser`, restricts browser origins to exact allowlist entries, rejects self-review, protects Owner accounts, and prevents concurrent decisions with a `reviewing` claim.
- Supabase JS dependency is pinned to `2.121.0`.
- Never place the service-role key in Android, browser code, public GitHub source, or build artifacts. Configure it only as an Edge Function secret.

## Staging limitation

There is currently no verified dedicated staging project. The other active USE ME Supabase project may be an older live backend, so it must **not** be treated as disposable staging. Inactive projects must not be restored or repurposed without first confirming their ownership and contents. Do not apply this draft to production as a substitute for staging.

## Required staging tests

1. Signup requesting each allowed role: `role=reseller`, inactive, pending, and requested role stored separately.
2. Tampered `owner`, unknown, or missing requested role: still inactive reseller/pending.
3. Pending, reviewing, and rejected accounts cannot access any business table even with forged user metadata.
4. Pending user can read only their own profile status.
5. Owner can read pending requests and approve/reject; non-Owner, inactive Owner, invalid JWT, and expired JWT cannot.
6. Owner cannot self-approve or modify another Owner.
7. Approved user has matching profile role and Auth `app_metadata.role` after re-login.
8. Reject leaves account inactive and inaccessible.
9. Concurrent approvals: only one request claim succeeds.
10. Auth Admin failure: profile remains inactive and returns to pending where possible.
11. Finalize RPC or audit insert failure: transaction rolls back; account remains inactive; Auth metadata compensation is checked.
12. Product visibility: reseller sees only active products from approved shops; Owner/staff and shop owner retain intended access.
13. Run Security Advisor and verify each table's RLS policies and grants.
14. Verify the existing Owner can sign in and access all Owner pages before and after rollout.

## Rollout order

1. Obtain a disposable staging environment.
2. Apply Draft 04 SQL there and inspect trigger order, grants, RLS and advisors.
3. Deploy Edge Function to staging with exact `ALLOWED_ORIGINS` and server-side secrets; keep `verify_jwt=true`.
4. Run every staging test above.
5. Back up production schema and capture current policies/triggers.
6. Only then schedule the production migration, verify Owner access, deploy function, and test with controlled test accounts.

## Explicitly not done

- No migration applied to production.
- No Edge Function deployed.
- No signup test against production.
- No service-role key or password stored in GitHub.
- No inactive/legacy Supabase project restored or repurposed.


## Read-only production security audit (2026-12-30)

No production writes were performed during this audit.

- The private schema does not currently exist in production; none of the Draft 04 helper/finalize functions are deployed.
- The auth.users table has exactly one non-internal trigger: useme_on_auth_user_created. It remains enabled and calls the existing SECURITY DEFINER bootstrap function. The Draft 04 zz_ trigger is not installed, so live trigger ordering has not yet been exercised.
- The existing bootstrap function's EXECUTE ACL is limited to postgres and service_role; PUBLIC, anon, and authenticated do not have EXECUTE.
- All eight current public business tables inspected have RLS enabled. Existing policies still rely in places on JWT app_metadata.role without a live active-profile check; Draft 04 restrictive guards are not deployed.
- The existing product read policy contains the known shop-status condition defect (shops.status='approved' and shops.status='active' against the same status column). Draft 04's corrected policy remains a draft.
- The database currently contains one profile (the active Owner) and zero rows in shops, products, orders, order_items, delivery_jobs, commission_ledger, and activity_logs. A read-only Owner-claim simulation could see the Owner profile; business-table access could not be meaningfully validated because those tables are empty. This is not an end-to-end Owner login test.
- Security Advisor currently reports the previously known leaked-password-protection warning only.
- The live Data API exposed-schema configuration could not be conclusively read from the database connection. Before any deployment, verify in the Supabase Dashboard that private is not in the exposed schema list. Do not assume that the schema name alone guarantees non-exposure.
- Existing public table ACLs include anon, authenticated, and service_role; RLS is enabled on each inspected table. Review and minimize grants separately only after mapping the Android app's real API needs, to avoid breaking login or app workflows.

## Audit outcome and blockers

**Draft 04 remains unapproved for production.** Before deployment, verify the Data API schema allowlist in the Dashboard, create a genuinely disposable staging environment, run signup/trigger-order tests there, and test Owner sign-in and every role's real data access with representative test rows. The GitHub PostgreSQL fixture is a useful approximation, not a substitute for a Supabase staging project.
