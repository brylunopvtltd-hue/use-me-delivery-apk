-- Disposable PostgreSQL fixture approximating the Supabase schemas used by
-- the USE ME hardening migration. This is test-only; never run against Supabase.
create role anon nologin;
create role authenticated nologin;
create role service_role nologin bypassrls;

create schema extensions;
create extension pgcrypto with schema extensions;
create schema auth;
create schema storage;

grant usage on schema public, auth, storage, extensions to anon, authenticated, service_role;

create table auth.users (
  id uuid primary key,
  email text unique,
  raw_user_meta_data jsonb not null default '{}'::jsonb,
  raw_app_meta_data jsonb not null default '{}'::jsonb
);

create or replace function auth.uid()
returns uuid
language sql stable
as $$
  select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid
$$;

create or replace function auth.jwt()
returns jsonb
language sql stable
as $$
  select coalesce(nullif(current_setting('request.jwt.claims', true), '')::jsonb, '{}'::jsonb)
$$;

create table public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  full_name text not null default '',
  phone text,
  role text not null check (role in ('owner','shop_owner','reseller','staff','rider')),
  is_active boolean not null default true,
  created_at timestamptz not null default now()
);

create table public.shops (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid not null references public.profiles(id),
  name text not null,
  description text not null default '',
  phone text,
  address text,
  status text not null default 'pending' check (status in ('pending','approved','suspended')),
  created_at timestamptz not null default now()
);

create table public.products (
  id uuid primary key default gen_random_uuid(),
  shop_id uuid not null references public.shops(id),
  name text not null,
  description text not null default '',
  price_lkr numeric not null check (price_lkr >= 0),
  stock integer not null default 0 check (stock >= 0),
  image_url text,
  status text not null default 'draft' check (status in ('draft','active','out_of_stock','archived')),
  created_at timestamptz not null default now()
);

create table public.orders (
  id uuid primary key default gen_random_uuid(),
  order_code text not null unique default ('UM-' || upper(substr(replace(gen_random_uuid()::text, '-', ''), 1, 8))),
  reseller_id uuid not null references public.profiles(id),
  shop_id uuid not null references public.shops(id),
  customer_name text not null,
  customer_phone text not null,
  delivery_address text not null,
  notes text not null default '',
  status text not null default 'submitted' check (status in ('submitted','processing','ready','assigned','picked_up','delivered','cancelled')),
  subtotal_lkr numeric not null default 0,
  delivery_fee_lkr numeric not null default 0,
  commission_lkr numeric not null default 0,
  rider_id uuid references public.profiles(id),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table public.order_items (
  id uuid primary key default gen_random_uuid(),
  order_id uuid not null references public.orders(id) on delete cascade,
  product_id uuid not null references public.products(id),
  quantity integer not null check (quantity > 0),
  unit_price_lkr numeric not null check (unit_price_lkr >= 0)
);

create table public.delivery_jobs (
  id uuid primary key default gen_random_uuid(),
  order_id uuid not null unique references public.orders(id) on delete cascade,
  rider_id uuid references public.profiles(id),
  status text not null default 'waiting' check (status in ('waiting','accepted','picked_up','delivered')),
  accepted_at timestamptz,
  delivered_at timestamptz
);

create table public.commission_ledger (
  id uuid primary key default gen_random_uuid(),
  reseller_id uuid not null references public.profiles(id),
  order_id uuid not null references public.orders(id),
  amount_lkr numeric not null check (amount_lkr >= 0),
  status text not null default 'pending' check (status in ('pending','approved','paid')),
  created_at timestamptz not null default now()
);

create table public.activity_logs (
  id bigint generated always as identity primary key,
  actor_id uuid references public.profiles(id),
  action text not null,
  entity_type text not null,
  entity_id uuid,
  details jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now()
);

alter table public.profiles enable row level security;
alter table public.shops enable row level security;
alter table public.products enable row level security;
alter table public.orders enable row level security;
alter table public.order_items enable row level security;
alter table public.delivery_jobs enable row level security;
alter table public.commission_ledger enable row level security;
alter table public.activity_logs enable row level security;

create policy "profiles own or owner" on public.profiles
for select to authenticated
using (id = (select auth.uid()) or (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

create policy "shops role access" on public.shops
for select to authenticated
using (
  owner_id = (select auth.uid())
  or (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','staff')
  or (status = 'approved' and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'reseller')
);

create policy "shop owner or owner insert" on public.shops
for insert to authenticated
with check (
  (owner_id = (select auth.uid()) and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner')
  or (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
);

create policy "shop owner or owner update" on public.shops
for update to authenticated
using (
  owner_id = (select auth.uid())
  or (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
)
with check (
  owner_id = (select auth.uid())
  or (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
);

create policy "products role read" on public.products
for select to authenticated
using (
  exists (
    select 1 from public.shops s
    where s.id = products.shop_id
      and (
        s.owner_id = (select auth.uid())
        or (s.status = 'approved' and s.status = 'active')
        or (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','staff')
      )
  )
);

create policy "shop owner manage products" on public.products
for all to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
  or exists (
    select 1 from public.shops s
    where s.id = products.shop_id and s.owner_id = (select auth.uid())
  )
)
with check (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
  or exists (
    select 1 from public.shops s
    where s.id = products.shop_id and s.owner_id = (select auth.uid())
  )
);

create policy "orders read scoped" on public.orders
for select to authenticated
using (
  reseller_id = (select auth.uid())
  or rider_id = (select auth.uid())
  or (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','staff')
  or exists (
    select 1 from public.shops s
    where s.id = orders.shop_id and s.owner_id = (select auth.uid())
  )
);

create policy "operations update orders" on public.orders
for update to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','staff') or rider_id = (select auth.uid()))
with check ((select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','staff','rider'));

create policy "reseller create order" on public.orders
for insert to authenticated
with check (reseller_id = (select auth.uid()) and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'reseller');

create policy "order items scoped read" on public.order_items
for select to authenticated
using (
  exists (
    select 1 from public.orders o
    where o.id = order_items.order_id
      and (
        o.reseller_id = (select auth.uid())
        or o.rider_id = (select auth.uid())
        or (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','staff')
        or exists (select 1 from public.shops s where s.id = o.shop_id and s.owner_id = (select auth.uid()))
      )
  )
);

create policy "order items reseller insert" on public.order_items
for insert to authenticated
with check (
  exists (
    select 1 from public.orders o
    where o.id = order_items.order_id
      and o.reseller_id = (select auth.uid())
      and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'reseller'
  )
);

create policy "delivery jobs scoped" on public.delivery_jobs
for select to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','staff')
  or rider_id = (select auth.uid())
  or exists (
    select 1 from public.orders o
    where o.id = delivery_jobs.order_id and o.status = 'ready'
      and (select auth.jwt() -> 'app_metadata' ->> 'role') = 'rider'
  )
);

create policy "rider accept or owner manage jobs" on public.delivery_jobs
for update to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','rider'))
with check ((select auth.jwt() -> 'app_metadata' ->> 'role') in ('owner','rider'));

create policy "commission own or owner" on public.commission_ledger
for select to authenticated
using (reseller_id = (select auth.uid()) or (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

create policy "commission owner manage" on public.commission_ledger
for all to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner')
with check ((select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

create policy "activity authenticated insert" on public.activity_logs
for insert to authenticated
with check (actor_id = (select auth.uid()));

create policy "activity owner read" on public.activity_logs
for select to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

create table storage.buckets (
  id text primary key,
  name text not null,
  public boolean not null default false,
  file_size_limit bigint,
  allowed_mime_types text[]
);

create table storage.objects (
  id uuid primary key default gen_random_uuid(),
  bucket_id text not null references storage.buckets(id),
  name text not null,
  created_at timestamptz not null default now(),
  unique(bucket_id, name)
);
alter table storage.objects enable row level security;

create or replace function storage.foldername(object_name text)
returns text[]
language sql immutable
as $$
  select case
    when cardinality(string_to_array(object_name, '/')) > 1
      then (string_to_array(object_name, '/'))[1:cardinality(string_to_array(object_name, '/')) - 1]
    else array[]::text[]
  end
$$;

grant select, insert, update, delete on all tables in schema public to authenticated;
grant select, insert, update, delete on all tables in schema storage to authenticated;
grant usage, select on all sequences in schema public to authenticated;
grant execute on all functions in schema auth to anon, authenticated;
grant execute on all functions in schema storage to authenticated;
alter default privileges in schema public grant select, insert, update, delete on tables to authenticated;
alter default privileges in schema storage grant select, insert, update, delete on tables to authenticated;
