-- DRAFT ONLY — DO NOT APPLY TO PRODUCTION YET.
-- USE ME Owner Approval System / Draft 03
-- Reviewed against the current schema and RLS policy snapshot on 2026-12-30.
-- This migration deliberately preserves the existing auth.users trigger and
-- adds a second alphabetically-later trigger to normalize new signups.

begin;

create schema if not exists private;
revoke all on schema private from public, anon, authenticated;
grant usage on schema private to authenticated;

alter table public.profiles
  add column if not exists requested_role text,
  add column if not exists approval_status text not null default 'pending';

do $$
begin
  if not exists (
    select 1 from pg_constraint
    where conname = 'profiles_requested_role_check'
      and conrelid = 'public.profiles'::regclass
  ) then
    alter table public.profiles
      add constraint profiles_requested_role_check
      check (requested_role is null or requested_role in ('shop_owner','reseller','staff','rider'));
  end if;

  if not exists (
    select 1 from pg_constraint
    where conname = 'profiles_approval_status_check'
      and conrelid = 'public.profiles'::regclass
  ) then
    alter table public.profiles
      add constraint profiles_approval_status_check
      check (approval_status in ('pending','approved','rejected'));
  end if;
end $$;

-- Preserve active existing accounts; inactive accounts remain pending.
-- Owner does not need a requested role.
update public.profiles
set
  requested_role = case
    when role = 'owner' then null
    when role in ('shop_owner','reseller','staff','rider') then role
    else 'reseller'
  end,
  approval_status = case when is_active then 'approved' else 'pending' end;

-- RLS guard: authorization requires a live profile AND a matching trusted
-- app_metadata role. Pending/inactive accounts cannot use role-based policies.
create or replace function private.useme_has_active_role(allowed_roles text[])
returns boolean
language sql
stable
security definer
set search_path = ''
as $function$
  select exists (
    select 1
    from public.profiles p
    where p.id = (select auth.uid())
      and p.is_active = true
      and p.role = any (allowed_roles)
      and p.role = coalesce((select auth.jwt())->'app_metadata'->>'role', '')
  );
$function$;

revoke all on function private.useme_has_active_role(text[]) from public, anon;
grant execute on function private.useme_has_active_role(text[]) to authenticated;

-- Keep the pending user's own profile readable so the app can show its status.
drop policy if exists "profiles own or owner" on public.profiles;
create policy "profiles own or owner"
on public.profiles for select to authenticated
using (
  id = (select auth.uid())
  or private.useme_has_active_role(array['owner'])
);

-- Add the active-profile guard to every current role/ownership policy.
drop policy if exists "activity authenticated insert" on public.activity_logs;
create policy "activity authenticated insert"
on public.activity_logs for insert to authenticated
with check (
  actor_id = (select auth.uid())
  and private.useme_has_active_role(array['owner','shop_owner','reseller','staff','rider'])
);

drop policy if exists "activity owner read" on public.activity_logs;
create policy "activity owner read"
on public.activity_logs for select to authenticated
using (private.useme_has_active_role(array['owner']));

drop policy if exists "commission own or owner" on public.commission_ledger;
create policy "commission own or owner"
on public.commission_ledger for select to authenticated
using (
  private.useme_has_active_role(array['owner','reseller'])
  and (
    reseller_id = (select auth.uid())
    or (select auth.jwt())->'app_metadata'->>'role' = 'owner'
  )
);

drop policy if exists "commission owner manage" on public.commission_ledger;
create policy "commission owner manage"
on public.commission_ledger for all to authenticated
using (private.useme_has_active_role(array['owner']))
with check (private.useme_has_active_role(array['owner']));

drop policy if exists "delivery jobs scoped" on public.delivery_jobs;
create policy "delivery jobs scoped"
on public.delivery_jobs for select to authenticated
using (
  private.useme_has_active_role(array['owner','staff','rider'])
  and (
    (select auth.jwt())->'app_metadata'->>'role' in ('owner','staff')
    or rider_id = (select auth.uid())
    or exists (
      select 1 from public.orders o
      where o.id = delivery_jobs.order_id
        and o.status = 'ready'
        and (select auth.jwt())->'app_metadata'->>'role' = 'rider'
    )
  )
);

drop policy if exists "rider accept or owner manage jobs" on public.delivery_jobs;
create policy "rider accept or owner manage jobs"
on public.delivery_jobs for update to authenticated
using (
  private.useme_has_active_role(array['owner','rider'])
)
with check (
  private.useme_has_active_role(array['owner','rider'])
);

drop policy if exists "order items reseller insert" on public.order_items;
create policy "order items reseller insert"
on public.order_items for insert to authenticated
with check (
  private.useme_has_active_role(array['reseller'])
  and exists (
    select 1 from public.orders o
    where o.id = order_items.order_id
      and o.reseller_id = (select auth.uid())
      and (select auth.jwt())->'app_metadata'->>'role' = 'reseller'
  )
);

drop policy if exists "order items scoped read" on public.order_items;
create policy "order items scoped read"
on public.order_items for select to authenticated
using (
  private.useme_has_active_role(array['owner','staff','reseller','rider','shop_owner'])
  and exists (
    select 1
    from public.orders o
    where o.id = order_items.order_id
      and (
        o.reseller_id = (select auth.uid())
        or o.rider_id = (select auth.uid())
        or (select auth.jwt())->'app_metadata'->>'role' in ('owner','staff')
        or exists (
          select 1 from public.shops s
          where s.id = o.shop_id
            and s.owner_id = (select auth.uid())
        )
      )
  )
);

drop policy if exists "operations update orders" on public.orders;
create policy "operations update orders"
on public.orders for update to authenticated
using (
  private.useme_has_active_role(array['owner','staff','rider','shop_owner'])
  and (
    (select auth.jwt())->'app_metadata'->>'role' in ('owner','staff')
    or rider_id = (select auth.uid())
    or exists (
      select 1 from public.shops s
      where s.id = orders.shop_id and s.owner_id = (select auth.uid())
    )
  )
)
with check (
  private.useme_has_active_role(array['owner','staff','rider','shop_owner'])
  and (
    (select auth.jwt())->'app_metadata'->>'role' in ('owner','staff','rider')
    or exists (
      select 1 from public.shops s
      where s.id = orders.shop_id and s.owner_id = (select auth.uid())
    )
  )
);

drop policy if exists "orders read scoped" on public.orders;
create policy "orders read scoped"
on public.orders for select to authenticated
using (
  private.useme_has_active_role(array['owner','staff','reseller','rider','shop_owner'])
  and (
    reseller_id = (select auth.uid())
    or rider_id = (select auth.uid())
    or (select auth.jwt())->'app_metadata'->>'role' in ('owner','staff')
    or exists (
      select 1 from public.shops s
      where s.id = orders.shop_id and s.owner_id = (select auth.uid())
    )
  )
);

drop policy if exists "reseller create order" on public.orders;
create policy "reseller create order"
on public.orders for insert to authenticated
with check (
  private.useme_has_active_role(array['reseller'])
  and reseller_id = (select auth.uid())
  and (select auth.jwt())->'app_metadata'->>'role' = 'reseller'
);

drop policy if exists "products role read" on public.products;
create policy "products role read"
on public.products for select to authenticated
using (
  private.useme_has_active_role(array['owner','staff','shop_owner','reseller'])
  and exists (
    select 1 from public.shops s
    where s.id = products.shop_id
      and (
        s.owner_id = (select auth.uid())
        or (s.status = 'approved' and s.status = 'active')
        or (select auth.jwt())->'app_metadata'->>'role' in ('owner','staff')
      )
  )
);

drop policy if exists "shop owner manage products" on public.products;
create policy "shop owner manage products"
on public.products for all to authenticated
using (
  private.useme_has_active_role(array['owner','shop_owner'])
  and (
    (select auth.jwt())->'app_metadata'->>'role' = 'owner'
    or exists (
      select 1 from public.shops s
      where s.id = products.shop_id and s.owner_id = (select auth.uid())
    )
  )
)
with check (
  private.useme_has_active_role(array['owner','shop_owner'])
  and (
    (select auth.jwt())->'app_metadata'->>'role' = 'owner'
    or exists (
      select 1 from public.shops s
      where s.id = products.shop_id and s.owner_id = (select auth.uid())
    )
  )
);

drop policy if exists "shop owner or owner insert" on public.shops;
create policy "shop owner or owner insert"
on public.shops for insert to authenticated
with check (
  private.useme_has_active_role(array['owner','shop_owner'])
  and (
    (owner_id = (select auth.uid()) and (select auth.jwt())->'app_metadata'->>'role' = 'shop_owner')
    or (select auth.jwt())->'app_metadata'->>'role' = 'owner'
  )
);

drop policy if exists "shop owner or owner update" on public.shops;
create policy "shop owner or owner update"
on public.shops for update to authenticated
using (
  private.useme_has_active_role(array['owner','shop_owner'])
  and (
    owner_id = (select auth.uid())
    or (select auth.jwt())->'app_metadata'->>'role' = 'owner'
  )
)
with check (
  private.useme_has_active_role(array['owner','shop_owner'])
  and (
    owner_id = (select auth.uid())
    or (select auth.jwt())->'app_metadata'->>'role' = 'owner'
  )
);

drop policy if exists "shops role access" on public.shops;
create policy "shops role access"
on public.shops for select to authenticated
using (
  private.useme_has_active_role(array['owner','staff','shop_owner','reseller'])
  and (
    owner_id = (select auth.uid())
    or (select auth.jwt())->'app_metadata'->>'role' in ('owner','staff')
    or (
      status = 'approved'
      and (select auth.jwt())->'app_metadata'->>'role' = 'reseller'
    )
  )
);

-- A second trigger runs after the existing useme_on_auth_user_created trigger
-- (Postgres orders same-event triggers alphabetically by trigger name).
-- The original Owner bootstrap branch remains intact.
create or replace function private.useme_normalize_new_signup_profile()
returns trigger
language plpgsql
security definer
set search_path = ''
as $function$
declare
  requested text;
begin
  if exists (
    select 1
    from public.profiles p
    where p.id = new.id
      and p.role = 'owner'
      and p.is_active = true
  ) then
    update public.profiles
    set requested_role = null,
        approval_status = 'approved'
    where id = new.id;
    return new;
  end if;

  requested := coalesce(new.raw_user_meta_data->>'requested_role', 'reseller');
  if requested not in ('shop_owner','reseller','staff','rider') then
    requested := 'reseller';
  end if;

  update public.profiles
  set requested_role = requested,
      role = 'reseller',
      is_active = false,
      approval_status = 'pending'
  where id = new.id;

  return new;
end;
$function$;

revoke all on function private.useme_normalize_new_signup_profile()
  from public, anon, authenticated;
grant execute on function private.useme_normalize_new_signup_profile()
  to postgres, service_role;

drop trigger if exists zz_useme_normalize_new_signup_profile on auth.users;
create trigger zz_useme_normalize_new_signup_profile
after insert on auth.users
for each row execute function private.useme_normalize_new_signup_profile();

commit;

-- PRE-DEPLOY CHECKLIST:
-- 1. Verify trigger firing order and all policies in staging.
-- 2. Confirm private schema is not exposed through the Supabase Data API.
-- 3. Run Supabase Security Advisor and role-by-role RLS tests.
-- 4. Do not deploy the Edge Function until this migration is reviewed and applied.
