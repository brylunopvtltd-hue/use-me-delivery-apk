-- Disposable PostgreSQL fixture for USE ME Owner Approval Draft 04.
-- Never run against a real Supabase project.
\set ON_ERROR_STOP on

create role anon nologin;
create role authenticated nologin;
create role service_role nologin bypassrls;

create schema auth;
grant usage on schema auth to anon, authenticated, service_role;
create table auth.users (
  id uuid primary key,
  raw_user_meta_data jsonb not null default '{}'::jsonb,
  raw_app_meta_data jsonb not null default '{}'::jsonb
);

create or replace function auth.uid()
returns uuid language sql stable
as $$
  select nullif(current_setting('request.jwt.claims', true)::jsonb->>'sub','')::uuid
$$;

create or replace function auth.jwt()
returns jsonb language sql stable
as $$
  select coalesce(nullif(current_setting('request.jwt.claims', true), '')::jsonb, '{}'::jsonb)
$$;

create table public.profiles (
  id uuid primary key references auth.users(id),
  full_name text not null default '',
  phone text,
  role text not null check (role in ('owner','shop_owner','reseller','staff','rider')),
  is_active boolean not null default true,
  created_at timestamptz not null default now()
);
create table public.shops (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid references public.profiles(id),
  name text not null,
  description text,
  phone text,
  address text,
  status text not null default 'pending' check (status in ('pending','approved','suspended'))
);
create table public.products (
  id uuid primary key default gen_random_uuid(),
  shop_id uuid not null references public.shops(id),
  name text not null,
  description text,
  price_lkr numeric not null default 0 check (price_lkr >= 0),
  stock integer not null default 0 check (stock >= 0),
  image_url text,
  status text not null default 'draft' check (status in ('draft','active','out_of_stock','archived'))
);
create table public.orders (
  id uuid primary key default gen_random_uuid(),
  order_code text,
  reseller_id uuid references public.profiles(id),
  shop_id uuid references public.shops(id),
  customer_name text,
  customer_phone text,
  customer_address text,
  notes text,
  status text not null default 'submitted',
  subtotal_lkr numeric not null default 0,
  delivery_fee_lkr numeric not null default 0,
  commission_lkr numeric not null default 0,
  rider_id uuid references public.profiles(id)
);
create table public.order_items (
  id uuid primary key default gen_random_uuid(),
  order_id uuid not null references public.orders(id),
  product_id uuid not null references public.products(id),
  quantity integer not null default 1
);
create table public.delivery_jobs (
  id uuid primary key default gen_random_uuid(),
  order_id uuid not null unique references public.orders(id),
  rider_id uuid references public.profiles(id),
  status text not null default 'waiting',
  accepted_at timestamptz,
  delivered_at timestamptz
);
create table public.commission_ledger (
  id uuid primary key default gen_random_uuid(),
  reseller_id uuid references public.profiles(id),
  order_id uuid references public.orders(id),
  amount_lkr numeric not null default 0,
  status text not null default 'pending'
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

-- Minimal approximation of the pre-existing signup trigger in the live schema.
create or replace function public.useme_handle_new_auth_user()
returns trigger language plpgsql security definer set search_path=''
as $$
declare r text;
begin
  r := coalesce(new.raw_user_meta_data->>'requested_role','reseller');
  if r not in ('owner','shop_owner','reseller','staff','rider') then r := 'reseller'; end if;
  insert into public.profiles(id, role, is_active)
  values(new.id, r, (r = 'owner'))
  on conflict(id) do update set role=excluded.role, is_active=excluded.is_active;
  return new;
end;
$$;
create trigger useme_on_auth_user_created
after insert on auth.users
for each row execute function public.useme_handle_new_auth_user();

alter table public.profiles enable row level security;
create policy "profiles own read" on public.profiles
for select to authenticated using (id = (select auth.uid()));
create policy "profiles owner read" on public.profiles
for select to authenticated using ((select auth.jwt())->'app_metadata'->>'role' = 'owner');

do $$
declare t text;
begin
 foreach t in array array['shops','products','orders','order_items','delivery_jobs','commission_ledger','activity_logs'] loop
   execute format('alter table public.%I enable row level security',t);
   execute format('create policy %I on public.%I for all to authenticated using (true) with check (true)', t||'_baseline_allow',t);
 end loop;
end $$;

-- Mirror the basic Data API table privileges granted in Supabase.
grant usage on schema public to anon, authenticated, service_role;
grant select on all tables in schema public to authenticated;
grant insert, update, delete on all tables in schema public to authenticated;
grant usage, select on all sequences in schema public to authenticated;
grant execute on function auth.uid() to authenticated, anon, service_role;
grant execute on function auth.jwt() to authenticated, anon, service_role;

create policy "products role read" on public.products
for select to authenticated using (
  exists(select 1 from public.shops s where s.id=products.shop_id and s.status='approved' and products.status='active')
);
