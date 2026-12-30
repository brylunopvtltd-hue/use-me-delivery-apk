# USE ME Owner Approval System — Draft 03

**Status: draft only. Not deployed. Not applied to the production database.**

## Current verified baseline

- Supabase project: USE ME production project (Postgres 17.x).
- `profiles` currently has `role` and `is_active`; approval fields did not exist at review time.
- Existing roles: `owner`, `shop_owner`, `reseller`, `staff`, `rider`.
- Existing auth trigger: `useme_on_auth_user_created` on `auth.users`.
- Existing trigger function is SECURITY DEFINER. Its EXECUTE permission for PUBLIC, anon, and authenticated was previously revoked and verified; the trigger remained enabled.
- Existing Owner profile is active. No Owner account identifiers or secrets are included in these drafts.

## Files

- `owner_approval_schema_draft_03.sql`: adds requested-role/approval fields, an internal active-role RLS helper, role-policy guards, and a second signup-normalization trigger.
- `owner-approval/index.ts`: Edge Function for Owner approve/reject actions. It keeps the service-role key server-side.
- This README: review and rollout requirements.

## Workflow

1. A new signup requests one of `shop_owner`, `reseller`, `staff`, or `rider`.
2. The existing signup trigger runs first. The new `zz_` trigger runs afterward and normalizes every non-Owner profile to role `reseller`, inactive, and `pending`; the requested role is stored only for display.
3. The existing Owner bootstrap path is preserved because its trigger function is not replaced.
4. The Owner reviews the pending request through the Edge Function.
5. Approve assigns the Owner-selected role, marks the profile active/approved, then updates trusted Auth `app_metadata.role`. The RLS helper requires active profile role and JWT role to match.
6. Reject leaves the profile inactive with role `reseller` and status `rejected`.
7. The user refreshes the session or signs in again to receive the new trusted role claim.

## Critical review notes

- **Do not deploy the Edge Function before the SQL migration is reviewed and applied.**
- The SQL migration replaces the current role policies with guarded equivalents. Compare every policy against the live database immediately before any migration; if policies have changed since the captured snapshot, stop and reconcile rather than applying this draft unchanged.
- The existing product read policy contains a condition requiring `shops.status` to be both `approved` and `active`. This draft intentionally preserves that existing expression rather than silently changing unrelated shop visibility behavior.
- The migration creates a `private` schema. Confirm it is not listed among exposed Data API schemas.
- The signup normalization trigger depends on PostgreSQL's alphabetical ordering of same-event triggers: `zz_useme_normalize_new_signup_profile` runs after `useme_on_auth_user_created`. Verify this in staging.
- Edge Function CORS requires exact origins in `ALLOWED_ORIGINS`; do not use `*`. Native Android calls without an Origin header still require a valid user JWT.
- Never put `SUPABASE_SERVICE_ROLE_KEY` in Android, web frontend, GitHub Actions artifacts, or public source. Configure it only as an Edge Function secret.
- Auth Admin updates and Postgres updates are not one atomic transaction. The function uses fail-closed ordering and compensating updates; staging tests must include simulated Auth and audit failures.
- Existing access tokens do not automatically receive new `app_metadata` claims. Users must refresh their session or sign in again.
- The current Owner account must be tested before rollout. Do not alter Owner bootstrap/recovery logic as part of this draft.

## Required staging tests before production approval

1. New signup requesting each allowed role: profile must be `role=reseller`, `is_active=false`, `approval_status=pending`, and requested role stored separately.
2. Tampered request such as `owner`, unknown role, or missing role: must remain pending reseller.
3. Pending account cannot read/write business tables through REST even if it forges user metadata.
4. Pending account can read only its own profile to display pending status.
5. Active Owner can list and approve/reject pending requests.
6. Non-Owner, inactive Owner, and expired/invalid JWT cannot approve.
7. Owner cannot approve/reject itself or alter another Owner account.
8. Rejected account remains inactive and cannot use business tables.
9. Approved user receives matching profile role and Auth `app_metadata.role` after session refresh.
10. Every successful decision creates an activity log.
11. Simulate Auth Admin failure and audit insert failure; verify compensating updates leave the account inactive.
12. Run Supabase Security Advisor and full role-by-role RLS tests.

## Not included

- No production deployment.
- No migration execution.
- No signup test against production.
- No Owner password or account identifier.
- No service-role key or other backend secret.
