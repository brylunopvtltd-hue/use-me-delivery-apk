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
  if pg_catalog.lower(COALESCE(new.email, '')) =
     pg_catalog.lower('Bryluno.pvt.ltd@gmail.com') then
    assigned_role := 'owner';
    active_state := true;
  else
    assigned_role := 'reseller';
    active_state := false;
  end if;

  update auth.users
     set raw_app_meta_data =
       COALESCE(raw_app_meta_data, '{}'::jsonb)
       || pg_catalog.jsonb_build_object('role', assigned_role)
   where id = new.id;

  insert into public.profiles (id, full_name, phone, role, is_active)
  values (
    new.id,
    COALESCE(new.raw_user_meta_data ->> 'full_name', ''),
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

-- Riders may read only orders linked to an unassigned waiting job or
-- to a job already assigned to them. This enables the job card without
-- exposing other riders' customer details.
-- Avoid an RLS recursion cycle: rider job visibility is based only on the
-- job row. The orders policy below separately limits customer details to
-- waiting jobs or jobs assigned to the current rider.
drop policy if exists "delivery jobs scoped" on public.delivery_jobs;
create policy "delivery jobs scoped"
on public.delivery_jobs
for select
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
  or rider_id = (select auth.uid())
  or (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'rider'
    and rider_id is null
    and status = 'waiting'
  )
);

drop policy if exists "orders read scoped" on public.orders;
create policy "orders read scoped"
on public.orders
for select
to authenticated
using (
  reseller_id = (select auth.uid())
  or rider_id = (select auth.uid())
  or (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
  or exists (
    select 1
    from public.shops s
    where s.id = orders.shop_id
      and s.owner_id = (select auth.uid())
  )
  or (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'rider'
    and orders.status in ('ready', 'assigned')
    and exists (
      select 1
      from public.delivery_jobs dj
      where dj.order_id = orders.id
        and (
          (dj.status = 'waiting' and dj.rider_id is null)
          or dj.rider_id = (select auth.uid())
        )
    )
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
)
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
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

  if p_role is null or p_role not in ('shop_owner', 'reseller', 'staff', 'rider') then
    raise exception 'Unsupported team role';
  end if;

  update auth.users
     set raw_app_meta_data =
       COALESCE(raw_app_meta_data, '{}'::jsonb)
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
  v_role text := auth.jwt() -> 'app_metadata' ->> 'role';
  v_order_id uuid;
  v_order public.orders;
begin
  if v_uid is null
     or v_role not in ('owner', 'rider')
     or not exists (
       select 1 from public.profiles p
       where p.id = v_uid and p.role = v_role and p.is_active = true
     )
  then
    raise exception 'Only an active Owner or Rider can claim delivery jobs';
  end if;

  select dj.order_id into v_order_id
  from public.delivery_jobs dj
  where dj.id = p_job_id
    and dj.rider_id is null
    and dj.status = 'waiting';

  if not found then
    raise exception 'Delivery job is no longer available';
  end if;

  -- Lock the order first. Cancellation uses the same order -> job lock order.
  select * into v_order
  from public.orders o
  where o.id = v_order_id
    and o.status = 'ready'
  for update;

  if not found then
    raise exception 'Order is not ready for rider assignment';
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
   where id = v_order_id
     and status = 'ready';

  if not found then
    raise exception 'Order is no longer ready for rider assignment';
  end if;

  return v_job;
end;
$$;

revoke all on function public.claim_delivery_job(uuid) from public, anon;
grant execute on function public.claim_delivery_job(uuid) to authenticated;

-- Rider status changes are limited to their own accepted job and valid
-- accepted -> picked_up -> delivered transitions.
create table if not exists public.order_delivery_secrets (
  order_id uuid primary key references public.orders(id) on delete cascade,
  otp_hash text not null,
  created_at timestamptz not null default now()
);
alter table public.order_delivery_secrets enable row level security;
revoke all on table public.order_delivery_secrets from public, anon, authenticated;

create or replace function public.update_rider_delivery_status(
  p_job_id uuid,
  p_new_status text,
  p_delivery_otp text default null
)
returns public.delivery_jobs
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_role text := auth.jwt() -> 'app_metadata' ->> 'role';
  v_expected_status text;
  v_order_status text;
  v_otp_hash text;
  v_job public.delivery_jobs;
begin
  if v_uid is null
     or v_role not in ('owner', 'rider')
     or not exists (
       select 1 from public.profiles p
       where p.id = v_uid and p.role = v_role and p.is_active = true
     )
  then
    raise exception 'Only an active Owner or Rider can update delivery status';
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

  if p_new_status = 'delivered' then
    select s.otp_hash into v_otp_hash
    from public.order_delivery_secrets s
    join public.orders o on o.id = s.order_id
    where o.id = v_job.order_id
      and o.rider_id = v_uid
      and o.status = 'picked_up';

    if not found
       or v_otp_hash is null
       or p_delivery_otp is null
       or extensions.crypt(p_delivery_otp, v_otp_hash) <> v_otp_hash
    then
      raise exception 'The customer delivery code is incorrect';
    end if;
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

revoke all on function public.update_rider_delivery_status(uuid, text, text)
  from public, anon;
grant execute on function public.update_rider_delivery_status(uuid, text, text)
  to authenticated;


-- Reseller order creation is atomic: verify role/shop/product/stock, reserve
-- stock, create the order, and create its line items in one transaction.
create or replace function public.create_reseller_order(
  p_shop_id uuid,
  p_customer_name text,
  p_customer_phone text,
  p_delivery_address text,
  p_notes text,
  p_delivery_fee_lkr numeric,
  p_items jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_role text := auth.jwt() -> 'app_metadata' ->> 'role';
  v_order public.orders;
  v_item jsonb;
  v_random_bytes bytea;
  v_delivery_otp text;
  v_product_id uuid;
  v_quantity integer;
  v_price numeric;
  v_stock integer;
  v_subtotal numeric := 0;
begin
  if v_uid is null
     or v_role not in ('owner', 'reseller')
     or not exists (
       select 1 from public.profiles p
       where p.id = v_uid and p.role = v_role and p.is_active = true
     )
  then
    raise exception 'Only an active Reseller or Owner can submit marketplace orders';
  end if;

  if p_shop_id is null
     or pg_catalog.btrim(COALESCE(p_customer_name, '')) = ''
     or pg_catalog.btrim(COALESCE(p_customer_phone, '')) = ''
     or pg_catalog.btrim(COALESCE(p_delivery_address, '')) = ''
     or p_delivery_fee_lkr is null
     or p_delivery_fee_lkr < 0
  then
    raise exception 'Complete the customer, delivery, and fee details';
  end if;

  if p_items is null
     or pg_catalog.jsonb_typeof(p_items) <> 'array'
     or pg_catalog.jsonb_array_length(p_items) = 0
  then
    raise exception 'Add at least one product to the order';
  end if;

  if exists (
    select 1
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    where (e.value ->> 'product_id') is null
       or COALESCE(e.value ->> 'quantity', '') !~ '^[1-9][0-9]*$'
  ) then
    raise exception 'Each product may appear only once in an order';
  end if;

  if not exists (
    select 1 from public.shops s
    where s.id = p_shop_id and s.status = 'approved'
  ) then
    raise exception 'This shop is not approved for marketplace orders';
  end if;

  -- Stable lock order avoids deadlocks when orders contain multiple products.
  for v_item in
    select e.value
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    order by e.value ->> 'product_id'
  loop
    v_product_id := (v_item ->> 'product_id')::uuid;
    v_quantity := (v_item ->> 'quantity')::integer;

    select p.price_lkr, p.stock
      into v_price, v_stock
    from public.products p
    where p.id = v_product_id
      and p.shop_id = p_shop_id
      and p.status = 'active'
    for update;

    if not found then
      raise exception 'A selected product is no longer available';
    end if;

    if v_stock < v_quantity then
      raise exception 'Insufficient stock for a selected product';
    end if;

    update public.products
       set stock = stock - v_quantity,
           status = case when stock - v_quantity = 0
                         then 'out_of_stock' else 'active' end
     where id = v_product_id;

    v_subtotal := v_subtotal + (v_price * v_quantity);
  end loop;

  v_random_bytes := extensions.gen_random_bytes(4);
  v_delivery_otp := (
    10000000 + (
      (
        pg_catalog.get_byte(v_random_bytes, 0)::bigint * 16777216
        + pg_catalog.get_byte(v_random_bytes, 1)::bigint * 65536
        + pg_catalog.get_byte(v_random_bytes, 2)::bigint * 256
        + pg_catalog.get_byte(v_random_bytes, 3)::bigint
      ) % 90000000
    )
  )::text;

  insert into public.orders (
    reseller_id, shop_id, customer_name, customer_phone, delivery_address,
    notes, status, subtotal_lkr, delivery_fee_lkr, commission_lkr
  )
  values (
    v_uid, p_shop_id, pg_catalog.btrim(p_customer_name),
    pg_catalog.btrim(p_customer_phone), pg_catalog.btrim(p_delivery_address),
    COALESCE(p_notes, ''), 'submitted', v_subtotal,
    p_delivery_fee_lkr, 0
  )
  returning * into v_order;

  insert into public.order_delivery_secrets (order_id, otp_hash)
  values (v_order.id, extensions.crypt(v_delivery_otp, extensions.gen_salt('bf')));

  for v_item in
    select e.value
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    order by e.value ->> 'product_id'
  loop
    v_product_id := (v_item ->> 'product_id')::uuid;
    v_quantity := (v_item ->> 'quantity')::integer;

    select p.price_lkr into v_price
    from public.products p
    where p.id = v_product_id and p.shop_id = p_shop_id;

    insert into public.order_items (order_id, product_id, quantity, unit_price_lkr)
    values (v_order.id, v_product_id, v_quantity, v_price);
  end loop;

  return pg_catalog.to_jsonb(v_order) || pg_catalog.jsonb_build_object('delivery_otp', v_delivery_otp);
end;
$$;

revoke all on function public.create_reseller_order(uuid, text, text, text, text, numeric, jsonb)
  from public, anon;
grant execute on function public.create_reseller_order(uuid, text, text, text, text, numeric, jsonb)
  to authenticated;

-- Staff advances submitted -> processing -> ready. The ready transition also
-- creates the rider queue row. Owner may additionally cancel an uncompleted
-- order; cancellation restores its reserved product stock exactly once.
create or replace function public.staff_set_order_status(
  p_order_id uuid,
  p_new_status text
)
returns public.orders
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_role text := auth.jwt() -> 'app_metadata' ->> 'role';
  v_order public.orders;
  v_item record;
begin
  if v_uid is null
     or v_role not in ('owner', 'staff')
     or not exists (
       select 1 from public.profiles p
       where p.id = v_uid and p.role = v_role and p.is_active = true
     )
  then
    raise exception 'Only active Owner or Staff accounts can process orders';
  end if;

  select * into v_order
  from public.orders o
  where o.id = p_order_id
  for update;

  if not found then
    raise exception 'Order was not found';
  end if;

  if v_role = 'staff' and not (
    (v_order.status = 'submitted' and p_new_status = 'processing')
    or (v_order.status = 'processing' and p_new_status = 'ready')
  ) then
    raise exception 'Staff may only advance submitted -> processing -> ready';
  end if;

  if v_role = 'owner' and not (
    (v_order.status = 'submitted' and p_new_status in ('processing', 'cancelled'))
    or (v_order.status = 'processing' and p_new_status in ('ready', 'cancelled'))
    or (v_order.status = 'ready' and p_new_status = 'cancelled')
  ) then
    raise exception 'This Owner order transition is not allowed';
  end if;

  if p_new_status = 'ready' then
    insert into public.delivery_jobs (order_id, status)
    values (v_order.id, 'waiting')
    on conflict (order_id) do nothing;
  elsif p_new_status = 'cancelled' then
    delete from public.delivery_jobs
    where order_id = v_order.id
      and status = 'waiting'
      and rider_id is null;

    for v_item in
      select oi.product_id, oi.quantity
      from public.order_items oi
      where oi.order_id = v_order.id
    loop
      update public.products
         set stock = stock + v_item.quantity,
             status = 'active'
       where id = v_item.product_id;
    end loop;
  end if;

  update public.orders
     set status = p_new_status,
         updated_at = pg_catalog.now()
   where id = v_order.id
  returning * into v_order;

  return v_order;
end;
$$;

revoke all on function public.staff_set_order_status(uuid, text)
  from public, anon;
grant execute on function public.staff_set_order_status(uuid, text)
  to authenticated;


-- Product image gallery metadata. Image files live in the public product-only
-- bucket; no customer, identity, or private business documents belong here.
create table if not exists public.product_images (
  id uuid primary key default gen_random_uuid(),
  product_id uuid not null references public.products(id) on delete cascade,
  storage_path text not null unique,
  sort_order integer not null default 0 check (sort_order >= 0),
  created_at timestamptz not null default now()
);

create index if not exists product_images_product_sort_idx
  on public.product_images(product_id, sort_order, created_at);

alter table public.product_images enable row level security;

drop policy if exists "product images scoped read" on public.product_images;
create policy "product images scoped read"
on public.product_images
for select
to authenticated
using (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
        or s.owner_id = (select auth.uid())
        or (
          p.status = 'active'
          and s.status = 'approved'
          and (select auth.jwt() -> 'app_metadata' ->> 'role') in ('reseller', 'rider')
        )
      )
  )
);

drop policy if exists "product images owner shop owner insert" on public.product_images;
create policy "product images owner shop owner insert"
on public.product_images
for insert
to authenticated
with check (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
);

drop policy if exists "product images owner shop owner update" on public.product_images;
create policy "product images owner shop owner update"
on public.product_images
for update
to authenticated
using (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
)
with check (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
);

drop policy if exists "product images owner shop owner delete" on public.product_images;
create policy "product images owner shop owner delete"
on public.product_images
for delete
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
  or exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and s.owner_id = (select auth.uid())
      and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
  )
);

insert into storage.buckets (
  id, name, public, file_size_limit, allowed_mime_types
)
values (
  'useme-products',
  'useme-products',
  true,
  5242880,
  array['image/jpeg', 'image/png', 'image/webp']
)
on conflict (id) do update
set public = excluded.public,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists "USE ME product image upload" on storage.objects;
create policy "USE ME product image upload"
on storage.objects
for insert
to authenticated
with check (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

drop policy if exists "USE ME product image update" on storage.objects;
create policy "USE ME product image update"
on storage.objects
for update
to authenticated
using (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
)
with check (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

drop policy if exists "USE ME product image delete" on storage.objects;
create policy "USE ME product image delete"
on storage.objects
for delete
to authenticated
using (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);


-- Append-only operational audit trail. Details intentionally omit customer
-- names, phone numbers, delivery addresses, passwords, and authentication data.
create index if not exists activity_logs_created_at_idx
  on public.activity_logs(created_at desc);
create index if not exists activity_logs_entity_idx
  on public.activity_logs(entity_type, entity_id, created_at desc);
create index if not exists activity_logs_actor_idx
  on public.activity_logs(actor_id, created_at desc);

create or replace function public.useme_log_activity()
returns trigger
language plpgsql
security definer
set search_path = ''
as $
declare
  v_row jsonb;
  v_entity_id uuid;
  v_details jsonb;
begin
  if tg_op = 'DELETE' then
    v_row := pg_catalog.to_jsonb(old);
  else
    v_row := pg_catalog.to_jsonb(new);
  end if;

  v_entity_id := nullif(v_row ->> 'id', '')::uuid;
  v_details := pg_catalog.jsonb_build_object('operation', tg_op);

  if v_row ? 'status' then
    v_details := v_details || pg_catalog.jsonb_build_object('status', v_row ->> 'status');
  end if;
  if v_row ? 'role' then
    v_details := v_details || pg_catalog.jsonb_build_object('role', v_row ->> 'role');
  end if;
  if v_row ? 'stock' then
    v_details := v_details || pg_catalog.jsonb_build_object('stock', v_row ->> 'stock');
  end if;
  if v_row ? 'order_code' then
    v_details := v_details || pg_catalog.jsonb_build_object('order_code', v_row ->> 'order_code');
  end if;

  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (auth.uid(), pg_catalog.lower(tg_op), tg_table_name, v_entity_id, v_details);

  if tg_op = 'DELETE' then
    return old;
  end if;
  return new;
end;
$;

revoke execute on function public.useme_log_activity()
  from public, anon, authenticated;

drop trigger if exists useme_audit_profiles on public.profiles;
create trigger useme_audit_profiles
after insert or update or delete on public.profiles
for each row execute function public.useme_log_activity();

drop trigger if exists useme_audit_shops on public.shops;
create trigger useme_audit_shops
after insert or update or delete on public.shops
for each row execute function public.useme_log_activity();

drop trigger if exists useme_audit_products on public.products;
create trigger useme_audit_products
after insert or update or delete on public.products
for each row execute function public.useme_log_activity();

drop trigger if exists useme_audit_orders on public.orders;
create trigger useme_audit_orders
after insert or update or delete on public.orders
for each row execute function public.useme_log_activity();

drop trigger if exists useme_audit_order_items on public.order_items;
create trigger useme_audit_order_items
after insert or update or delete on public.order_items
for each row execute function public.useme_log_activity();

drop trigger if exists useme_audit_delivery_jobs on public.delivery_jobs;
create trigger useme_audit_delivery_jobs
after insert or update or delete on public.delivery_jobs
for each row execute function public.useme_log_activity();

drop trigger if exists useme_audit_commission_ledger on public.commission_ledger;
create trigger useme_audit_commission_ledger
after insert or update or delete on public.commission_ledger
for each row execute function public.useme_log_activity();

drop trigger if exists useme_audit_product_images on public.product_images;
create trigger useme_audit_product_images
after insert or update or delete on public.product_images
for each row execute function public.useme_log_activity();

commit;

  ) then
    raise exception 'Each order item needs a valid product and positive quantity';
  end if;

  if (
    select pg_catalog.count(*)
    from pg_catalog.jsonb_array_elements(p_items)
  ) <> (
    select pg_catalog.count(distinct ((e.value ->> 'product_id')::uuid))
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
  ) then
    raise exception 'Each product may appear only once in an order';
  end if;

  if not exists (
    select 1 from public.shops s
    where s.id = p_shop_id and s.status = 'approved'
  ) then
    raise exception 'This shop is not approved for marketplace orders';
  end if;

  -- Stable lock order avoids deadlocks when orders contain multiple products.
  for v_item in
    select e.value
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    order by e.value ->> 'product_id'
  loop
    v_product_id := (v_item ->> 'product_id')::uuid;
    v_quantity := (v_item ->> 'quantity')::integer;

    select p.price_lkr, p.stock
      into v_price, v_stock
    from public.products p
    where p.id = v_product_id
      and p.shop_id = p_shop_id
      and p.status = 'active'
    for update;

    if not found then
      raise exception 'A selected product is no longer available';
    end if;

    if v_stock < v_quantity then
      raise exception 'Insufficient stock for a selected product';
    end if;

    update public.products
       set stock = stock - v_quantity,
           status = case when stock - v_quantity = 0
                         then 'out_of_stock' else 'active' end
     where id = v_product_id;

    v_subtotal := v_subtotal + (v_price * v_quantity);
  end loop;

  v_random_bytes := extensions.gen_random_bytes(4);
  v_delivery_otp := (
    10000000 + (
      (
        pg_catalog.get_byte(v_random_bytes, 0)::bigint * 16777216
        + pg_catalog.get_byte(v_random_bytes, 1)::bigint * 65536
        + pg_catalog.get_byte(v_random_bytes, 2)::bigint * 256
        + pg_catalog.get_byte(v_random_bytes, 3)::bigint
      ) % 90000000
    )
  )::text;

  insert into public.orders (
    reseller_id, shop_id, customer_name, customer_phone, delivery_address,
    notes, status, subtotal_lkr, delivery_fee_lkr, commission_lkr,
    delivery_otp_hash
  )
  values (
    v_uid, p_shop_id, pg_catalog.btrim(p_customer_name),
    pg_catalog.btrim(p_customer_phone), pg_catalog.btrim(p_delivery_address),
    COALESCE(p_notes, ''), 'submitted', v_subtotal,
    p_delivery_fee_lkr, 0,
    extensions.crypt(v_delivery_otp, extensions.gen_salt('bf'))
  )
  returning * into v_order;

  for v_item in
    select e.value
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    order by e.value ->> 'product_id'
  loop
    v_product_id := (v_item ->> 'product_id')::uuid;
    v_quantity := (v_item ->> 'quantity')::integer;

    select p.price_lkr into v_price
    from public.products p
    where p.id = v_product_id and p.shop_id = p_shop_id;

    insert into public.order_items (order_id, product_id, quantity, unit_price_lkr)
    values (v_order.id, v_product_id, v_quantity, v_price);
  end loop;

  return pg_catalog.to_jsonb(v_order) || pg_catalog.jsonb_build_object('delivery_otp', v_delivery_otp);
end;
$$;

revoke all on function public.create_reseller_order(uuid, text, text, text, text, numeric, jsonb)
  from public, anon;
grant execute on function public.create_reseller_order(uuid, text, text, text, text, numeric, jsonb)
  to authenticated;

-- Staff advances submitted -> processing -> ready. The ready transition also
-- creates the rider queue row. Owner may additionally cancel an uncompleted
-- order; cancellation restores its reserved product stock exactly once.
create or replace function public.staff_set_order_status(
  p_order_id uuid,
  p_new_status text
)
returns public.orders
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_role text := auth.jwt() -> 'app_metadata' ->> 'role';
  v_order public.orders;
  v_item record;
begin
  if v_uid is null
     or v_role not in ('owner', 'staff')
     or not exists (
       select 1 from public.profiles p
       where p.id = v_uid and p.role = v_role and p.is_active = true
     )
  then
    raise exception 'Only active Owner or Staff accounts can process orders';
  end if;

  select * into v_order
  from public.orders o
  where o.id = p_order_id
  for update;

  if not found then
    raise exception 'Order was not found';
  end if;

  if v_role = 'staff' and not (
    (v_order.status = 'submitted' and p_new_status = 'processing')
    or (v_order.status = 'processing' and p_new_status = 'ready')
  ) then
    raise exception 'Staff may only advance submitted -> processing -> ready';
  end if;

  if v_role = 'owner' and not (
    (v_order.status = 'submitted' and p_new_status in ('processing', 'cancelled'))
    or (v_order.status = 'processing' and p_new_status in ('ready', 'cancelled'))
    or (v_order.status = 'ready' and p_new_status = 'cancelled')
  ) then
    raise exception 'This Owner order transition is not allowed';
  end if;

  if p_new_status = 'ready' then
    insert into public.delivery_jobs (order_id, status)
    values (v_order.id, 'waiting')
    on conflict (order_id) do nothing;
  elsif p_new_status = 'cancelled' then
    delete from public.delivery_jobs
    where order_id = v_order.id
      and status = 'waiting'
      and rider_id is null;

    for v_item in
      select oi.product_id, oi.quantity
      from public.order_items oi
      where oi.order_id = v_order.id
    loop
      update public.products
         set stock = stock + v_item.quantity,
             status = 'active'
       where id = v_item.product_id;
    end loop;
  end if;

  update public.orders
     set status = p_new_status,
         updated_at = pg_catalog.now()
   where id = v_order.id
  returning * into v_order;

  return v_order;
end;
$$;

revoke all on function public.staff_set_order_status(uuid, text)
  from public, anon;
grant execute on function public.staff_set_order_status(uuid, text)
  to authenticated;


-- Product image gallery metadata. Image files live in the public product-only
-- bucket; no customer, identity, or private business documents belong here.
create table if not exists public.product_images (
  id uuid primary key default gen_random_uuid(),
  product_id uuid not null references public.products(id) on delete cascade,
  storage_path text not null unique,
  sort_order integer not null default 0 check (sort_order >= 0),
  created_at timestamptz not null default now()
);

create index if not exists product_images_product_sort_idx
  on public.product_images(product_id, sort_order, created_at);

alter table public.product_images enable row level security;

drop policy if exists "product images scoped read" on public.product_images;
create policy "product images scoped read"
on public.product_images
for select
to authenticated
using (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
        or s.owner_id = (select auth.uid())
        or (
          p.status = 'active'
          and s.status = 'approved'
          and (select auth.jwt() -> 'app_metadata' ->> 'role') in ('reseller', 'rider')
        )
      )
  )
);

drop policy if exists "product images owner shop owner insert" on public.product_images;
create policy "product images owner shop owner insert"
on public.product_images
for insert
to authenticated
with check (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
);

drop policy if exists "product images owner shop owner update" on public.product_images;
create policy "product images owner shop owner update"
on public.product_images
for update
to authenticated
using (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
)
with check (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
);

drop policy if exists "product images owner shop owner delete" on public.product_images;
create policy "product images owner shop owner delete"
on public.product_images
for delete
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
  or exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and s.owner_id = (select auth.uid())
      and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
  )
);

insert into storage.buckets (
  id, name, public, file_size_limit, allowed_mime_types
)
values (
  'useme-products',
  'useme-products',
  true,
  5242880,
  array['image/jpeg', 'image/png', 'image/webp']
)
on conflict (id) do update
set public = excluded.public,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists "USE ME product image upload" on storage.objects;
create policy "USE ME product image upload"
on storage.objects
for insert
to authenticated
with check (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

drop policy if exists "USE ME product image update" on storage.objects;
create policy "USE ME product image update"
on storage.objects
for update
to authenticated
using (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
)
with check (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

drop policy if exists "USE ME product image delete" on storage.objects;
create policy "USE ME product image delete"
on storage.objects
for delete
to authenticated
using (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

commit;

  ) then
    raise exception 'Each order item needs a valid product and positive quantity';
  end if;

  if (
    select pg_catalog.count(*)
    from pg_catalog.jsonb_array_elements(p_items)
  ) <> (
    select pg_catalog.count(distinct ((e.value ->> 'product_id')::uuid))
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
  ) then
    raise exception 'Each product may appear only once in an order';
  end if;

  if not exists (
    select 1 from public.shops s
    where s.id = p_shop_id and s.status = 'approved'
  ) then
    raise exception 'This shop is not approved for marketplace orders';
  end if;

  -- Stable lock order avoids deadlocks when orders contain multiple products.
  for v_item in
    select e.value
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    order by e.value ->> 'product_id'
  loop
    v_product_id := (v_item ->> 'product_id')::uuid;
    v_quantity := (v_item ->> 'quantity')::integer;

    select p.price_lkr, p.stock
      into v_price, v_stock
    from public.products p
    where p.id = v_product_id
      and p.shop_id = p_shop_id
      and p.status = 'active'
    for update;

    if not found then
      raise exception 'A selected product is no longer available';
    end if;

    if v_stock < v_quantity then
      raise exception 'Insufficient stock for a selected product';
    end if;

    update public.products
       set stock = stock - v_quantity,
           status = case when stock - v_quantity = 0
                         then 'out_of_stock' else 'active' end
     where id = v_product_id;

    v_subtotal := v_subtotal + (v_price * v_quantity);
  end loop;

  v_random_bytes := extensions.gen_random_bytes(4);
  v_delivery_otp := (
    10000000 + (
      (
        pg_catalog.get_byte(v_random_bytes, 0)::bigint * 16777216
        + pg_catalog.get_byte(v_random_bytes, 1)::bigint * 65536
        + pg_catalog.get_byte(v_random_bytes, 2)::bigint * 256
        + pg_catalog.get_byte(v_random_bytes, 3)::bigint
      ) % 90000000
    )
  )::text;

  insert into public.orders (
    reseller_id, shop_id, customer_name, customer_phone, delivery_address,
    notes, status, subtotal_lkr, delivery_fee_lkr, commission_lkr,
    delivery_otp_hash
  )
  values (
    v_uid, p_shop_id, pg_catalog.btrim(p_customer_name),
    pg_catalog.btrim(p_customer_phone), pg_catalog.btrim(p_delivery_address),
    COALESCE(p_notes, ''), 'submitted', v_subtotal,
    p_delivery_fee_lkr, 0
  )
  returning * into v_order;

  insert into public.order_delivery_secrets (order_id, otp_hash)
  values (v_order.id, extensions.crypt(v_delivery_otp, extensions.gen_salt('bf')));

  for v_item in
    select e.value
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    order by e.value ->> 'product_id'
  loop
    v_product_id := (v_item ->> 'product_id')::uuid;
    v_quantity := (v_item ->> 'quantity')::integer;

    select p.price_lkr into v_price
    from public.products p
    where p.id = v_product_id and p.shop_id = p_shop_id;

    insert into public.order_items (order_id, product_id, quantity, unit_price_lkr)
    values (v_order.id, v_product_id, v_quantity, v_price);
  end loop;

  return (pg_catalog.to_jsonb(v_order) - 'delivery_otp_hash') || pg_catalog.jsonb_build_object('delivery_otp', v_delivery_otp);
end;
$$;

revoke all on function public.create_reseller_order(uuid, text, text, text, text, numeric, jsonb)
  from public, anon;
grant execute on function public.create_reseller_order(uuid, text, text, text, text, numeric, jsonb)
  to authenticated;

-- Staff advances submitted -> processing -> ready. The ready transition also
-- creates the rider queue row. Owner may additionally cancel an uncompleted
-- order; cancellation restores its reserved product stock exactly once.
create or replace function public.staff_set_order_status(
  p_order_id uuid,
  p_new_status text
)
returns public.orders
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_role text := auth.jwt() -> 'app_metadata' ->> 'role';
  v_order public.orders;
  v_item record;
begin
  if v_uid is null
     or v_role not in ('owner', 'staff')
     or not exists (
       select 1 from public.profiles p
       where p.id = v_uid and p.role = v_role and p.is_active = true
     )
  then
    raise exception 'Only active Owner or Staff accounts can process orders';
  end if;

  select * into v_order
  from public.orders o
  where o.id = p_order_id
  for update;

  if not found then
    raise exception 'Order was not found';
  end if;

  if v_role = 'staff' and not (
    (v_order.status = 'submitted' and p_new_status = 'processing')
    or (v_order.status = 'processing' and p_new_status = 'ready')
  ) then
    raise exception 'Staff may only advance submitted -> processing -> ready';
  end if;

  if v_role = 'owner' and not (
    (v_order.status = 'submitted' and p_new_status in ('processing', 'cancelled'))
    or (v_order.status = 'processing' and p_new_status in ('ready', 'cancelled'))
    or (v_order.status = 'ready' and p_new_status = 'cancelled')
  ) then
    raise exception 'This Owner order transition is not allowed';
  end if;

  if p_new_status = 'ready' then
    insert into public.delivery_jobs (order_id, status)
    values (v_order.id, 'waiting')
    on conflict (order_id) do nothing;
  elsif p_new_status = 'cancelled' then
    delete from public.delivery_jobs
    where order_id = v_order.id
      and status = 'waiting'
      and rider_id is null;

    for v_item in
      select oi.product_id, oi.quantity
      from public.order_items oi
      where oi.order_id = v_order.id
    loop
      update public.products
         set stock = stock + v_item.quantity,
             status = 'active'
       where id = v_item.product_id;
    end loop;
  end if;

  update public.orders
     set status = p_new_status,
         updated_at = pg_catalog.now()
   where id = v_order.id
  returning * into v_order;

  return v_order;
end;
$$;

revoke all on function public.staff_set_order_status(uuid, text)
  from public, anon;
grant execute on function public.staff_set_order_status(uuid, text)
  to authenticated;


-- Product image gallery metadata. Image files live in the public product-only
-- bucket; no customer, identity, or private business documents belong here.
create table if not exists public.product_images (
  id uuid primary key default gen_random_uuid(),
  product_id uuid not null references public.products(id) on delete cascade,
  storage_path text not null unique,
  sort_order integer not null default 0 check (sort_order >= 0),
  created_at timestamptz not null default now()
);

create index if not exists product_images_product_sort_idx
  on public.product_images(product_id, sort_order, created_at);

alter table public.product_images enable row level security;

drop policy if exists "product images scoped read" on public.product_images;
create policy "product images scoped read"
on public.product_images
for select
to authenticated
using (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
        or s.owner_id = (select auth.uid())
        or (
          p.status = 'active'
          and s.status = 'approved'
          and (select auth.jwt() -> 'app_metadata' ->> 'role') in ('reseller', 'rider')
        )
      )
  )
);

drop policy if exists "product images owner shop owner insert" on public.product_images;
create policy "product images owner shop owner insert"
on public.product_images
for insert
to authenticated
with check (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
);

drop policy if exists "product images owner shop owner update" on public.product_images;
create policy "product images owner shop owner update"
on public.product_images
for update
to authenticated
using (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
)
with check (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
);

drop policy if exists "product images owner shop owner delete" on public.product_images;
create policy "product images owner shop owner delete"
on public.product_images
for delete
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
  or exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and s.owner_id = (select auth.uid())
      and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
  )
);

insert into storage.buckets (
  id, name, public, file_size_limit, allowed_mime_types
)
values (
  'useme-products',
  'useme-products',
  true,
  5242880,
  array['image/jpeg', 'image/png', 'image/webp']
)
on conflict (id) do update
set public = excluded.public,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists "USE ME product image upload" on storage.objects;
create policy "USE ME product image upload"
on storage.objects
for insert
to authenticated
with check (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

drop policy if exists "USE ME product image update" on storage.objects;
create policy "USE ME product image update"
on storage.objects
for update
to authenticated
using (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
)
with check (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

drop policy if exists "USE ME product image delete" on storage.objects;
create policy "USE ME product image delete"
on storage.objects
for delete
to authenticated
using (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

commit;

  ) then
    raise exception 'Each order item needs a valid product and positive quantity';
  end if;

  if (
    select pg_catalog.count(*)
    from pg_catalog.jsonb_array_elements(p_items)
  ) <> (
    select pg_catalog.count(distinct ((e.value ->> 'product_id')::uuid))
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
  ) then
    raise exception 'Each product may appear only once in an order';
  end if;

  if not exists (
    select 1 from public.shops s
    where s.id = p_shop_id and s.status = 'approved'
  ) then
    raise exception 'This shop is not approved for marketplace orders';
  end if;

  -- Stable lock order avoids deadlocks when orders contain multiple products.
  for v_item in
    select e.value
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    order by e.value ->> 'product_id'
  loop
    v_product_id := (v_item ->> 'product_id')::uuid;
    v_quantity := (v_item ->> 'quantity')::integer;

    select p.price_lkr, p.stock
      into v_price, v_stock
    from public.products p
    where p.id = v_product_id
      and p.shop_id = p_shop_id
      and p.status = 'active'
    for update;

    if not found then
      raise exception 'A selected product is no longer available';
    end if;

    if v_stock < v_quantity then
      raise exception 'Insufficient stock for a selected product';
    end if;

    update public.products
       set stock = stock - v_quantity,
           status = case when stock - v_quantity = 0
                         then 'out_of_stock' else 'active' end
     where id = v_product_id;

    v_subtotal := v_subtotal + (v_price * v_quantity);
  end loop;

  v_random_bytes := extensions.gen_random_bytes(4);
  v_delivery_otp := (
    10000000 + (
      (
        pg_catalog.get_byte(v_random_bytes, 0)::bigint * 16777216
        + pg_catalog.get_byte(v_random_bytes, 1)::bigint * 65536
        + pg_catalog.get_byte(v_random_bytes, 2)::bigint * 256
        + pg_catalog.get_byte(v_random_bytes, 3)::bigint
      ) % 90000000
    )
  )::text;

  insert into public.orders (
    reseller_id, shop_id, customer_name, customer_phone, delivery_address,
    notes, status, subtotal_lkr, delivery_fee_lkr, commission_lkr,
    delivery_otp_hash
  )
  values (
    v_uid, p_shop_id, pg_catalog.btrim(p_customer_name),
    pg_catalog.btrim(p_customer_phone), pg_catalog.btrim(p_delivery_address),
    COALESCE(p_notes, ''), 'submitted', v_subtotal,
    p_delivery_fee_lkr, 0,
    extensions.crypt(v_delivery_otp, extensions.gen_salt('bf'))
  )
  returning * into v_order;

  for v_item in
    select e.value
    from pg_catalog.jsonb_array_elements(p_items) as e(value)
    order by e.value ->> 'product_id'
  loop
    v_product_id := (v_item ->> 'product_id')::uuid;
    v_quantity := (v_item ->> 'quantity')::integer;

    select p.price_lkr into v_price
    from public.products p
    where p.id = v_product_id and p.shop_id = p_shop_id;

    insert into public.order_items (order_id, product_id, quantity, unit_price_lkr)
    values (v_order.id, v_product_id, v_quantity, v_price);
  end loop;

  return pg_catalog.to_jsonb(v_order) || pg_catalog.jsonb_build_object('delivery_otp', v_delivery_otp);
end;
$$;

revoke all on function public.create_reseller_order(uuid, text, text, text, text, numeric, jsonb)
  from public, anon;
grant execute on function public.create_reseller_order(uuid, text, text, text, text, numeric, jsonb)
  to authenticated;

-- Staff advances submitted -> processing -> ready. The ready transition also
-- creates the rider queue row. Owner may additionally cancel an uncompleted
-- order; cancellation restores its reserved product stock exactly once.
create or replace function public.staff_set_order_status(
  p_order_id uuid,
  p_new_status text
)
returns public.orders
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_role text := auth.jwt() -> 'app_metadata' ->> 'role';
  v_order public.orders;
  v_item record;
begin
  if v_uid is null
     or v_role not in ('owner', 'staff')
     or not exists (
       select 1 from public.profiles p
       where p.id = v_uid and p.role = v_role and p.is_active = true
     )
  then
    raise exception 'Only active Owner or Staff accounts can process orders';
  end if;

  select * into v_order
  from public.orders o
  where o.id = p_order_id
  for update;

  if not found then
    raise exception 'Order was not found';
  end if;

  if v_role = 'staff' and not (
    (v_order.status = 'submitted' and p_new_status = 'processing')
    or (v_order.status = 'processing' and p_new_status = 'ready')
  ) then
    raise exception 'Staff may only advance submitted -> processing -> ready';
  end if;

  if v_role = 'owner' and not (
    (v_order.status = 'submitted' and p_new_status in ('processing', 'cancelled'))
    or (v_order.status = 'processing' and p_new_status in ('ready', 'cancelled'))
    or (v_order.status = 'ready' and p_new_status = 'cancelled')
  ) then
    raise exception 'This Owner order transition is not allowed';
  end if;

  if p_new_status = 'ready' then
    insert into public.delivery_jobs (order_id, status)
    values (v_order.id, 'waiting')
    on conflict (order_id) do nothing;
  elsif p_new_status = 'cancelled' then
    delete from public.delivery_jobs
    where order_id = v_order.id
      and status = 'waiting'
      and rider_id is null;

    for v_item in
      select oi.product_id, oi.quantity
      from public.order_items oi
      where oi.order_id = v_order.id
    loop
      update public.products
         set stock = stock + v_item.quantity,
             status = 'active'
       where id = v_item.product_id;
    end loop;
  end if;

  update public.orders
     set status = p_new_status,
         updated_at = pg_catalog.now()
   where id = v_order.id
  returning * into v_order;

  return v_order;
end;
$$;

revoke all on function public.staff_set_order_status(uuid, text)
  from public, anon;
grant execute on function public.staff_set_order_status(uuid, text)
  to authenticated;


-- Product image gallery metadata. Image files live in the public product-only
-- bucket; no customer, identity, or private business documents belong here.
create table if not exists public.product_images (
  id uuid primary key default gen_random_uuid(),
  product_id uuid not null references public.products(id) on delete cascade,
  storage_path text not null unique,
  sort_order integer not null default 0 check (sort_order >= 0),
  created_at timestamptz not null default now()
);

create index if not exists product_images_product_sort_idx
  on public.product_images(product_id, sort_order, created_at);

alter table public.product_images enable row level security;

drop policy if exists "product images scoped read" on public.product_images;
create policy "product images scoped read"
on public.product_images
for select
to authenticated
using (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner', 'staff')
        or s.owner_id = (select auth.uid())
        or (
          p.status = 'active'
          and s.status = 'approved'
          and (select auth.jwt() -> 'app_metadata' ->> 'role') in ('reseller', 'rider')
        )
      )
  )
);

drop policy if exists "product images owner shop owner insert" on public.product_images;
create policy "product images owner shop owner insert"
on public.product_images
for insert
to authenticated
with check (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
);

drop policy if exists "product images owner shop owner update" on public.product_images;
create policy "product images owner shop owner update"
on public.product_images
for update
to authenticated
using (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
)
with check (
  exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and product_images.storage_path like (
        p.shop_id::text || '/' || (select auth.uid())::text || '/%'
      )
      and (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
        or (
          s.owner_id = (select auth.uid())
          and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        )
      )
  )
);

drop policy if exists "product images owner shop owner delete" on public.product_images;
create policy "product images owner shop owner delete"
on public.product_images
for delete
to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
  or exists (
    select 1
    from public.products p
    join public.shops s on s.id = p.shop_id
    where p.id = product_images.product_id
      and s.owner_id = (select auth.uid())
      and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
  )
);

insert into storage.buckets (
  id, name, public, file_size_limit, allowed_mime_types
)
values (
  'useme-products',
  'useme-products',
  true,
  5242880,
  array['image/jpeg', 'image/png', 'image/webp']
)
on conflict (id) do update
set public = excluded.public,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists "USE ME product image upload" on storage.objects;
create policy "USE ME product image upload"
on storage.objects
for insert
to authenticated
with check (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

drop policy if exists "USE ME product image update" on storage.objects;
create policy "USE ME product image update"
on storage.objects
for update
to authenticated
using (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
)
with check (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

drop policy if exists "USE ME product image delete" on storage.objects;
create policy "USE ME product image delete"
on storage.objects
for delete
to authenticated
using (
  bucket_id = 'useme-products'
  and (storage.foldername(name))[2] = (select auth.uid())::text
  and (
    (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
    or (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
      and exists (
        select 1
        from public.shops s
        where s.id::text = (storage.foldername(name))[1]
          and s.owner_id = (select auth.uid())
      )
    )
  )
);

commit;
