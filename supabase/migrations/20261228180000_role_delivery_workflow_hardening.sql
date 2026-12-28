-- USE ME role and delivery workflow hardening.
-- REVIEW ONLY: do not apply to the live Supabase project until staging tests pass
-- and the Owner explicitly approves the production migration.

begin;

-- Signup metadata is user-editable. New non-owner accounts therefore receive
-- a safe inactive reseller profile until an authenticated Owner approves them.
create or replace function public.useme_handle_new_auth_user()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  assigned_role text;
  active_state boolean;
begin
  if pg_catalog.lower(pg_catalog.coalesce(new.email, '')) =
     pg_catalog.lower('Bryluno.pvt.ltd@gmail.com') then
    assigned_role := 'owner';
    active_state := true;
  else
    assigned_role := 'reseller';
    active_state := false;
  end if;

  update auth.users
     set raw_app_meta_data =
       pg_catalog.coalesce(raw_app_meta_data, '{}'::jsonb)
       || pg_catalog.jsonb_build_object('role', assigned_role)
   where id = new.id;

  insert into public.profiles (id, full_name, phone, role, is_active)
  values (
    new.id,
    pg_catalog.coalesce(new.raw_user_meta_data ->> 'full_name', ''),
    nullif(new.raw_user_meta_data ->> 'phone', ''),
    assigned_role,
    active_state
  )
  on conflict (id) do update
    set full_name = excluded.full_name,
        phone = excluded.phone,
        role = excluded.role,
        is_active = excluded.is_active;

  return new;
end;
$$;

-- The function is a trigger target, not a public RPC endpoint.
revoke execute on function public.useme_handle_new_auth_user()
  from public, anon, authenticated;

-- Fix the impossible approved AND active shop condition. Only active products
-- from approved shops appear in the reseller/rider catalogue.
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

-- Owner and staff may create jobs for ready orders.
drop policy if exists "owner create delivery jobs" on public.delivery_jobs;
create policy "owner create delivery jobs"
on public.delivery_jobs
for insert
to authenticated
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
);

-- Owner can create order headers and line items as part of universal access.
drop policy if exists "owner create order" on public.orders;
create policy "owner create order"
on public.orders
for insert
to authenticated
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
);

drop policy if exists "owner insert order items" on public.order_items;
create policy "owner insert order items"
on public.order_items
for insert
to authenticated
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
);

-- Riders must not directly edit delivery_jobs or orders. Owner/staff retain
-- operational control; rider changes are performed through atomic RPCs below.
drop policy if exists "rider accept or owner manage jobs" on public.delivery_jobs;
drop policy if exists "owner manage delivery jobs" on public.delivery_jobs;
create policy "owner staff manage delivery jobs"
on public.delivery_jobs
for update
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
)
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
);

drop policy if exists "operations update orders" on public.orders;
create policy "operations update orders"
on public.orders
for update
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
  or exists (
    select 1
    from public.shops s
    where s.id = orders.shop_id
      and s.owner_id = (select auth.uid())
  )
)
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
  or exists (
    select 1
    from public.shops s
    where s.id = orders.shop_id
      and s.owner_id = (select auth.uid())
  )
);

-- Owner approval is the only path that can assign a trusted team role.
create or replace function public.useme_approve_profile(
  p_user_id uuid,
  p_role text,
  p_is_active boolean default true
)
returns public.profiles
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_profile public.profiles;
  v_actor uuid := auth.uid();
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (
       select 1 from public.profiles p
       where p.id = v_actor and p.role = 'owner' and p.is_active = true
     )
  then
    raise exception 'Only an active Owner can approve team accounts';
  end if;

  if p_user_id is null or p_user_id = v_actor then
    raise exception 'Owner cannot change their own access through this action';
  end if;

  if p_role not in ('shop_owner', 'reseller', 'staff', 'rider') then
    raise exception 'Unsupported team role';
  end if;

  update auth.users
     set raw_app_meta_data =
       pg_catalog.coalesce(raw_app_meta_data, '{}'::jsonb)
       || pg_catalog.jsonb_build_object('role', p_role)
   where id = p_user_id;

  if not found then
    raise exception 'Auth account was not found';
  end if;

  update public.profiles
     set role = p_role,
         is_active = p_is_active
   where id = p_user_id
  returning * into v_profile;

  if not found then
    raise exception 'Team profile was not found';
  end if;

  return v_profile;
end;
$$;

revoke all on function public.useme_approve_profile(uuid, text, boolean)
  from public, anon;
grant execute on function public.useme_approve_profile(uuid, text, boolean)
  to authenticated;

-- A rider can claim only an unassigned waiting job. Updating the job and order
-- is one transaction: any failed order transition rolls back the job claim.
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
       select 1 from public.profiles p
       where p.id = v_uid and p.role = 'rider' and p.is_active = true
     )
  then
    raise exception 'Only an active Rider can claim delivery jobs';
  end if;

  update public.delivery_jobs
     set rider_id = v_uid,
         status = 'accepted',
         accepted_at = pg_catalog.now()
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
         updated_at = pg_catalog.now()
   where id = v_job.order_id
     and status = 'ready';

  if not found then
    raise exception 'Order is not ready for rider assignment';
  end if;

  return v_job;
end;
$$;

revoke all on function public.claim_delivery_job(uuid) from public, anon;
grant execute on function public.claim_delivery_job(uuid) to authenticated;

-- Rider status changes are limited to their own accepted job and valid
-- accepted -> picked_up -> delivered transitions.
create or replace function public.update_rider_delivery_status(
  p_job_id uuid,
  p_new_status text
)
returns public.delivery_jobs
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_expected_status text;
  v_order_status text;
  v_job public.delivery_jobs;
begin
  if v_uid is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'rider'
     or not exists (
       select 1 from public.profiles p
       where p.id = v_uid and p.role = 'rider' and p.is_active = true
     )
  then
    raise exception 'Only an active Rider can update delivery status';
  end if;

  if p_new_status = 'picked_up' then
    v_expected_status := 'accepted';
    v_order_status := 'picked_up';
  elsif p_new_status = 'delivered' then
    v_expected_status := 'picked_up';
    v_order_status := 'delivered';
  else
    raise exception 'Unsupported rider status transition';
  end if;

  update public.delivery_jobs
     set status = p_new_status,
         delivered_at = case when p_new_status = 'delivered'
                             then pg_catalog.now()
                             else delivered_at end
   where id = p_job_id
     and rider_id = v_uid
     and status = v_expected_status
  returning * into v_job;

  if not found then
    raise exception 'This delivery is not assigned to you or its status has changed';
  end if;

  update public.orders
     set status = v_order_status,
         updated_at = pg_catalog.now()
   where id = v_job.order_id
     and rider_id = v_uid
     and status = case when p_new_status = 'picked_up'
                       then 'assigned' else 'picked_up' end;

  if not found then
    raise exception 'The related order is not in the expected state';
  end if;

  return v_job;
end;
$$;

revoke all on function public.update_rider_delivery_status(uuid, text)
  from public, anon;
grant execute on function public.update_rider_delivery_status(uuid, text)
  to authenticated;

commit;
