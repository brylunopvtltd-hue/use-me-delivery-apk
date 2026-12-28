# USE ME Supabase security migration — review draft

**Status: NOT APPLIED.** This file is a proposed change set for review and staging only.
Do not paste into production until the owner identity, current schema, backups, and role test accounts have been verified.

Target candidate project: `uejnjznuzkwlmmqqvkma`.
Legacy project `woytuayeuyfvucttvosw` remains a protected archive and is not changed.

## Findings confirmed by read-only inspection

1. All eight current public tables have RLS enabled.
2. New Auth users are assigned a profile role using `raw_user_meta_data.requested_role`, which is user-editable. That must not grant staff, rider, shop-owner, or owner access.
3. The trigger currently updates `app_metadata.role` only for the special owner-email branch. RLS reads `app_metadata.role`, so profile role and JWT role can diverge for other users.
4. The products SELECT policy requires `shops.status = 'approved'` and `shops.status = 'active'` simultaneously. The shops status constraint permits only pending/approved/suspended, so the active comparison is invalid.
5. Riders currently have a broad UPDATE policy on delivery_jobs. A rider can potentially update a job that is assigned to another rider.
6. Orders and order_items currently have reseller-only INSERT policies. Owner INSERT access is missing. delivery_jobs has no INSERT policy in the inspected policy set.
7. Schema verification confirms `shops.status` is constrained to `pending`, `approved`, or `suspended`; `products.status` is constrained to `draft`, `active`, `out_of_stock`, or `archived`; `delivery_jobs.status` is constrained to `waiting`, `accepted`, `picked_up`, or `delivered`; and `orders.status` is constrained to `submitted`, `processing`, `ready`, `assigned`, `picked_up`, `delivered`, or `cancelled`. The proposed rider claim transition `waiting -> accepted` and `ready -> assigned` matches these constraints.
8. `delivery_jobs.order_id` is unique and references `orders(id)`; `rider_id` references `profiles(id)`. The proposed claim RPC can therefore use one atomic update path for a single job per order.
9. Current candidate project contains one profile row and zero business records in the inspected tables. Confirm the profile's owner role and Auth account before any trigger or policy changes.

## Proposed policy corrections (review before execution)

The following SQL is a draft. Policy names are based on the inspected schema and must be rechecked immediately before migration.

```sql
begin;

-- Product catalogue: shop owner sees own products; owner/staff see all;
-- reseller/rider access is limited to active products in approved shops.
drop policy if exists "products role read" on public.products;
create policy "products role read"
on public.products
for select
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
  or exists (
    select 1
    from public.shops s
    where s.id = products.shop_id
      and s.owner_id = (select auth.uid())
  )
  or (
    products.status = 'active'
    and exists (
      select 1
      from public.shops s
      where s.id = products.shop_id
        and s.status = 'approved'
    )
    and (select auth.jwt() -> 'app_metadata' ->> 'role') in ('reseller', 'rider')
  )
);

-- Owner must be able to create orders as part of universal role access.
drop policy if exists "owner create order" on public.orders;
create policy "owner create order"
on public.orders
for insert
to authenticated
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
);

-- Prevent direct RPC execution of the Auth trigger function.
-- PostgreSQL trigger execution does not require callers to have EXECUTE
-- permission; this closes the exposed PostgREST RPC surface.
revoke execute on function public.useme_handle_new_auth_user() from public, anon, authenticated;

-- Owner must be able to create delivery jobs for Owner-operated workflows.
drop policy if exists "owner create delivery jobs" on public.delivery_jobs;
create policy "owner create delivery jobs"
on public.delivery_jobs
for insert
to authenticated
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
);

-- Owner must also be able to add order line items.
drop policy if exists "owner insert order items" on public.order_items;
create policy "owner insert order items"
on public.order_items
for insert
to authenticated
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
);

-- Remove broad direct rider updates. Owner retains direct management.
drop policy if exists "rider accept or owner manage jobs" on public.delivery_jobs;
create policy "owner manage delivery jobs"
on public.delivery_jobs
for update
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
)
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
);

commit;
```

## Atomic rider claim — separate RPC proposal

Riders should claim only an unassigned waiting job. The claim and related order assignment must happen in one database transaction. Do not restore broad rider UPDATE access.

Before using this function, verify whether the desired order transition is `ready -> assigned`, and whether a job row is always created for every ready order.

```sql
create or replace function public.claim_delivery_job(p_job_id uuid)
returns public.delivery_jobs
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_job public.delivery_jobs;
  v_uid uuid := auth.uid();
begin
  if v_uid is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'rider'
     or not exists (
       select 1
       from public.profiles p
       where p.id = v_uid
         and p.role = 'rider'
         and p.is_active = true
     )
  then
    raise exception 'Not authorized to claim delivery jobs';
  end if;

  update public.delivery_jobs
     set rider_id = v_uid,
         status = 'accepted',
         accepted_at = now()
   where id = p_job_id
     and rider_id is null
     and status = 'waiting'
  returning * into v_job;

  if not found then
    raise exception 'Delivery job is no longer available';
  end if;

  update public.orders
     set rider_id = v_uid,
         status = 'assigned',
         updated_at = now()
   where id = v_job.order_id
     and status = 'ready';

  if not found then
    raise exception 'Order is not ready for rider assignment';
  end if;

  return v_job;
end;
$$;

revoke all on function public.claim_delivery_job(uuid) from public;
grant execute on function public.claim_delivery_job(uuid) to authenticated;
```

**Important:** This RPC is only a proposal. Before deployment, test transaction rollback if the order update fails, ensure the function owner is a trusted database role, and confirm that function execution cannot expose rows or bypass intended constraints. Revoke direct rider UPDATE grants/policies as part of the same reviewed release.

## Auth role assignment — required design, not yet scripted

- Stop reading `requested_role` from user-editable metadata for authorization.
- Public signup must never be able to self-assign owner, staff, rider, or shop_owner.
- Assign a safe pending role at signup, then let an authenticated Owner-only server-side action approve and set trusted `app_metadata.role`.
- The profile role and `app_metadata.role` must be changed together by a trusted server-side operation.
- Remove the hardcoded email-based Owner promotion only after the existing Owner account is verified and a recovery Owner path is tested. Never lock out the current Owner.
- Harden the Auth trigger with schema-qualified object names and a fixed empty search_path where compatible with the Auth trigger context.

## Required tests before production

- Anonymous user cannot read or mutate business records.
- Each role can read only its own permitted rows.
- A user cannot change their own role through signup metadata, profile updates, or client API calls.
- Owner can perform every Shop Owner, Reseller, Staff, and Rider workflow, including creating delivery jobs, while audit records retain the real Owner actor.
- Shop Owner can manage only their own shop/products/orders.
- Reseller can see active products from approved shops and create only their own orders.
- Staff can process only permitted orders and cannot change role/finance audit data.
- Rider A cannot claim a job already claimed by Rider B or update B's job.
- Two simultaneous rider claims for one job result in exactly one successful claim.
- Failed claim leaves both delivery_jobs and orders unchanged.
- RLS is enabled and verified on every exposed table; Storage policies are separately audited.
- No secret/service-role key is present in Android source, app assets, or public GitHub history.

## Release sequence

1. Export and verify a recoverable backup of the candidate project.
2. Confirm current Owner profile/Auth identity and test-account IDs without exposing personal data in this repository.
3. Apply reviewed changes to a disposable Supabase branch/staging project first.
4. Run the complete role/RLS/concurrency test suite.
5. Review Supabase security and performance advisors.
6. Obtain explicit Owner approval before applying the same migration to production.
7. Keep the legacy project untouched until data/schema migration has a separate approved plan.
