# USE ME completion — phase 1 security and workflow acceptance

This checklist is the release gate for the native Android app and candidate Supabase project.
The migration in `supabase/migrations/20261228180000_role_delivery_workflow_hardening.sql`
is a review artifact only. It has **not** been applied to any Supabase project.

## Zero-cost safety rules

- Do not create a paid Supabase branch.
- Do not apply migrations to the live candidate or legacy project without explicit Owner approval.
- Do not commit passwords, access tokens, service-role keys, OAuth secrets, or personal test-account data.
- Do not create demo business records in the live project.
- Build and test in GitHub Actions; use disposable local/test fixtures for database tests.

## Phase 1 implementation scope

- Ignore user-editable signup role metadata; new non-owner users are inactive pending accounts.
- Store only the rotating Supabase refresh token encrypted with Android Keystore; restore sessions at startup, refresh access tokens while active, and clear the secure session on sign-out.
- Allow an active Owner to approve a profile and assign one of the four team roles.
- Correct catalogue visibility: resellers/riders see active products only from approved shops.
- Remove broad direct rider updates to jobs and orders.
- Claim delivery jobs atomically, so only one rider can claim a waiting job.
- Permit rider status transitions only for the rider's own job: accepted -> picked_up -> delivered, with an 8-digit customer OTP required for completion.
- Generate delivery OTPs using cryptographic randomness, store only a password-hash-derived value, and show the plaintext code only to the order creator once.
- Create reseller orders atomically, validate approved shop/product/stock, reserve stock, and create line items.
- Let Staff move orders submitted -> processing -> ready; creating a waiting rider job is part of the same transaction.
- Let Owner cancel an uncompleted order and restore its reserved stock.
- Permit Owner order creation, order-item creation, and Owner/Staff delivery-job creation.
- Connect native Reseller, Staff, and Rider screens to the corresponding secure RPC workflows.
- Add a product image gallery table and a public product-only image bucket with owner/shop-owner path-scoped upload, update, and delete rules; connect the Android gallery picker and upload UI.
- Add privacy-safe append-only audit triggers for profile, shop, product, order, order-item, delivery-job, commission, and product-image changes.

## Required database tests before any production application

1. New signup with requested_role=owner/staff/rider/shop_owner remains inactive and receives no elevated role.
2. Relaunch restores a valid session, rotates the refresh token, and sign-out clears encrypted session data.
3. Only an active Owner can approve another profile.
3. An Owner cannot accidentally disable or demote their own profile through the approval RPC.
4. Reseller sees only active products belonging to approved shops.
5. Shop Owner sees and manages only their own shop and products.
6. Rider A cannot claim a job already claimed by Rider B.
7. Two concurrent claims for the same job produce exactly one success.
8. Failed order assignment rolls back the delivery-job claim.
9. Rider A cannot update Rider B's job or order.
10. Rider transitions are limited to accepted -> picked_up -> delivered.
11. Owner can perform Owner, Shop Owner, Reseller, Staff, and Rider workflows.
12. Anonymous users cannot read or mutate private business data.
13. Order creation rejects inactive products, unapproved shops, duplicate product lines, and insufficient stock.
14. A failed order submission rolls back stock reservations and order records.
15. Cancelling an eligible order restores reserved stock exactly once and removes an unclaimed waiting job.
16. Staff cannot skip processing stages or cancel orders through the staff RPC.
17. Marking an order ready creates exactly one waiting delivery job.
18. Product image records must reference the authenticated uploader's shop-scoped storage path.
19. An incorrect delivery OTP cannot complete a job; a correct 8-digit OTP completes only the assigned rider's picked-up job.
20. The plaintext delivery OTP is not stored in the database or exposed in staff/rider list queries.
21. Audit entries omit customer names, phone numbers, delivery addresses, passwords, and auth tokens.
22. Storage bucket and object policies are independently audited before product photo upload is enabled.

## App-level release gates

- Login, forgot-password, recovery callback, and new-password login all work.
- OAuth is not shown as enabled until Supabase Google provider and Android OAuth configuration are completed and tested.
- Shop Owner can manage their shop/products; Reseller can create customer orders; Staff can process orders; Rider can claim and update assigned deliveries; Owner can access all role workflows.
- All writes show loading, success, and actionable error states; no success message before backend confirmation.
- Owner can inspect and manage users, shops, products, orders, delivery, commissions, audit events, and reports.
- Commission calculation and ledger settlement remain blocked until the Owner's commission-rate policy is defined; no rate is invented.
- No sample/demo records are created.
- Android debug build, unit tests, static checks, and F-Droid dependency/license checks pass.
- A final release-signed APK is built only after signing-key ownership and release configuration are verified.
