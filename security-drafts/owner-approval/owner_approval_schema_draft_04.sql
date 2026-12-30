-- USE ME Owner Approval System — Draft 04
-- DRAFT ONLY. Do not apply to production until staging tests pass.
-- Preserves existing row-scope policies; adds restrictive active-profile guards.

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
      check (approval_status in ('pending','reviewing','approved','rejected'));
  end if;
end $$;

-- Preserve existing active accounts. Owner stays active and approved.
update public.profiles
set requested_role = case
      when role = 'owner' then null
      when role in ('shop_owner','reseller','staff','rider') then role
      else 'reseller'
    end,
    role = case
      when role = 'owner' or is_active is true then role
      else 'reseller'
    end,
    approval_status = case when is_active then 'approved' else 'pending' end;

-- Trusted authorization check: profile must be active and role must match
-- the signed app_metadata claim. User-editable raw_user_meta_data is ignored.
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
      and p.is_active is true
      and p.role = any (allowed_roles)
      and p.role = coalesce((select auth.jwt())->'app_metadata'->>'role', '')
  );
$function$;

revoke all on function private.useme_has_active_role(text[])
  from public, anon;
grant execute on function private.useme_has_active_role(text[])
  to authenticated;

-- Keep pending users able to read only their own profile status.
-- Existing permissive profile policy remains; this restrictive policy narrows it.
drop policy if exists "useme profile read guard" on public.profiles;
create policy "useme profile read guard"
on public.profiles as restrictive
for select to authenticated
using (
  id = (select auth.uid())
  or private.useme_has_active_role(array['owner'])
);

-- Add a restrictive guard without replacing existing business ownership policies.
-- This prevents pending/rejected/inactive profiles from using business tables.
do $$
declare
  table_name text;
begin
  foreach table_name in array array[
    'activity_logs',
    'commission_ledger',
    'delivery_jobs',
    'order_items',
    'orders',
    'products',
    'shops'
  ]
  loop
    execute format('drop policy if exists %I on public.%I',
      'useme active profile guard', table_name);
    execute format(
      'create policy %I on public.%I as restrictive for all to authenticated using (private.useme_has_active_role(array[''owner'',''shop_owner'',''reseller'',''staff'',''rider''])) with check (private.useme_has_active_role(array[''owner'',''shop_owner'',''reseller'',''staff'',''rider'']))',
      'useme active profile guard', table_name
    );
  end loop;
end $$;

-- Correct the existing product catalogue condition:
-- shop status is 'approved'; product status is 'active'.
drop policy if exists "products role read" on public.products;
create policy "products role read"
on public.products for select to authenticated
using (
  private.useme_has_active_role(array['owner','staff','shop_owner','reseller'])
  and exists (
    select 1
    from public.shops s
    where s.id = products.shop_id
      and (
        s.owner_id = (select auth.uid())
        or ((s.status = 'approved') and (products.status = 'active'))
        or (select auth.jwt())->'app_metadata'->>'role' in ('owner','staff')
      )
  )
);

-- The existing auth trigger remains untouched and continues to perform
-- the Owner bootstrap. This second trigger normalizes non-Owner signups.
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
  ) then
    update public.profiles
    set requested_role = null,
        approval_status = case when is_active then 'approved' else 'pending' end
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
  from public, anon, authenticated, service_role;
grant execute on function private.useme_normalize_new_signup_profile()
  to postgres;

drop trigger if exists zz_useme_normalize_new_signup_profile on auth.users;
create trigger zz_useme_normalize_new_signup_profile
after insert on auth.users
for each row execute function private.useme_normalize_new_signup_profile();

-- Finalize the database decision and its audit event in one transaction.
-- Only the Edge Function's service_role client can execute this RPC.
create or replace function public.useme_finalize_owner_approval(
  p_actor_id uuid,
  p_target_user_id uuid,
  p_action text,
  p_assigned_role text
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $function$
declare
  requested text;
  final_status text;
begin
  if p_actor_id is null or p_target_user_id is null or p_actor_id = p_target_user_id then
    raise exception 'Invalid actor or target';
  end if;

  if p_action is null or p_action not in ('approve','reject') then
    raise exception 'Invalid approval action';
  end if;

  if p_assigned_role is null or p_assigned_role not in ('shop_owner','reseller','staff','rider') then
    raise exception 'Invalid assigned role';
  end if;

  if p_action = 'reject' and p_assigned_role <> 'reseller' then
    raise exception 'Rejected accounts must remain reseller/inactive';
  end if;

  update public.profiles
  set role = p_assigned_role,
      is_active = (p_action = 'approve'),
      approval_status = case when p_action = 'approve' then 'approved' else 'rejected' end
  where id = p_target_user_id
    and role = 'reseller'
    and is_active is false
    and approval_status = 'reviewing'
  returning requested_role, approval_status into requested, final_status;

  if not found then
    raise exception 'Registration is no longer in reviewing state';
  end if;

  insert into public.activity_logs (
    actor_id, action, entity_type, entity_id, details
  ) values (
    p_actor_id,
    case when p_action = 'approve' then 'registration.approved' else 'registration.rejected' end,
    'profile',
    p_target_user_id,
    jsonb_build_object(
      'requested_role', requested,
      'assigned_role', p_assigned_role,
      'decision', p_action
    )
  );

  return jsonb_build_object(
    'user_id', p_target_user_id,
    'assigned_role', p_assigned_role,
    'approval_status', final_status
  );
end;
$function$;

revoke all on function public.useme_finalize_owner_approval(uuid,uuid,text,text)
  from public, anon, authenticated;
grant execute on function public.useme_finalize_owner_approval(uuid,uuid,text,text)
  to service_role;

commit;

-- REQUIRED BEFORE PRODUCTION:
-- 1. Confirm the private schema is not exposed through the Data API.
-- 2. Confirm the existing trigger and Owner bootstrap in a disposable staging project.
-- 3. Test all roles, pending/reviewing/rejected states, and RLS across every table.
-- 4. Test concurrent approvals, Auth Admin failure, and audit/RPC failure.
-- 5. Run Supabase Security Advisor and verify Owner sign-in before rollout.
