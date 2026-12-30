\set ON_ERROR_STOP on

-- 1. Trigger ordering and hardened grants.
do $$
begin
  if not exists (
    select 1 from pg_trigger
    where tgname='useme_on_auth_user_created' and not tgisinternal
  ) then raise exception 'Original signup trigger missing'; end if;
  if not exists (
    select 1 from pg_trigger
    where tgname='zz_useme_normalize_new_signup_profile' and not tgisinternal
  ) then raise exception 'Signup normalization trigger missing'; end if;
  if has_function_privilege('anon','private.useme_has_active_role(text[])','EXECUTE') then
    raise exception 'anon can execute private authorization helper';
  end if;
  if has_function_privilege('authenticated','public.useme_finalize_owner_approval(uuid,uuid,text,text)','EXECUTE') then
    raise exception 'authenticated can execute approval finalizer';
  end if;
  if not has_function_privilege('service_role','public.useme_finalize_owner_approval(uuid,uuid,text,text)','EXECUTE') then
    raise exception 'service_role cannot execute approval finalizer';
  end if;
end $$;

-- 2. Signup metadata is treated as a request, never as an active permission.
insert into auth.users(id,raw_user_meta_data)
values ('10000000-0000-0000-0000-000000000001','{"requested_role":"shop_owner"}');

do $$
begin
  if not exists (
    select 1 from public.profiles
    where id='10000000-0000-0000-0000-000000000001'
      and role='reseller' and is_active=false
      and requested_role='shop_owner' and approval_status='pending'
  ) then raise exception 'Signup was not normalized to pending reseller'; end if;
end $$;

-- Owner account used only by this disposable test database.
insert into auth.users(id,raw_user_meta_data)
values ('20000000-0000-0000-0000-000000000002','{"requested_role":"owner"}');

-- 3. Pending user can read own profile but cannot read business data.
select set_config('request.jwt.claims',
  '{"sub":"10000000-0000-0000-0000-000000000001","app_metadata":{"role":"reseller"}}',false);
set role authenticated;
do $$
begin
  if (select count(*) from public.profiles where id=auth.uid()) <> 1 then
    raise exception 'Pending user cannot read own profile';
  end if;
  if (select count(*) from public.shops) <> 0 then
    raise exception 'Pending user can read shops';
  end if;
end $$;
reset role;

-- 4. Active reseller can read catalogue products only for approved shops.
insert into auth.users(id,raw_user_meta_data)
values ('30000000-0000-0000-0000-000000000003','{"requested_role":"reseller"}');
update public.profiles set is_active=true, approval_status='approved'
where id='30000000-0000-0000-0000-000000000003';
insert into public.shops(id,owner_id,name,status)
values ('40000000-0000-0000-0000-000000000004',
        '20000000-0000-0000-0000-000000000002','Test shop','approved');
insert into public.products(id,shop_id,name,price_lkr,stock,status)
values ('50000000-0000-0000-0000-000000000005',
        '40000000-0000-0000-0000-000000000004','Active test product',100,5,'active');

select set_config('request.jwt.claims',
  '{"sub":"30000000-0000-0000-0000-000000000003","app_metadata":{"role":"reseller"}}',false);
set role authenticated;
do $$
begin
  if (select count(*) from public.products) <> 1 then
    raise exception 'Active reseller cannot read approved active catalogue product';
  end if;
end $$;
reset role;

-- A forged/mismatched JWT role must not pass the active-profile helper.
select set_config('request.jwt.claims',
  '{"sub":"30000000-0000-0000-0000-000000000003","app_metadata":{"role":"staff"}}',false);
set role authenticated;
do $$
begin
  if (select count(*) from public.products) <> 0 then
    raise exception 'Mismatched JWT role passed RLS';
  end if;
end $$;
reset role;

-- 5. Service-role-only finalizer updates profile and writes audit atomically.
insert into auth.users(id,raw_user_meta_data)
values ('60000000-0000-0000-0000-000000000006','{"requested_role":"staff"}');
update public.profiles set approval_status='reviewing'
where id='60000000-0000-0000-0000-000000000006';

set role service_role;
select public.useme_finalize_owner_approval(
  '20000000-0000-0000-0000-000000000002',
  '60000000-0000-0000-0000-000000000006',
  'approve',
  'staff'
);
reset role;

do $$
begin
  if not exists (
    select 1 from public.profiles
    where id='60000000-0000-0000-0000-000000000006'
      and role='staff' and is_active=true and approval_status='approved'
  ) then raise exception 'Approval finalizer did not activate staff profile'; end if;
  if not exists (
    select 1 from public.activity_logs
    where actor_id='20000000-0000-0000-0000-000000000002'
      and entity_id='60000000-0000-0000-0000-000000000006'
      and action='registration.approved'
  ) then raise exception 'Approval audit event missing'; end if;
end $$;

-- 6. Rejection keeps account inactive and records audit.
insert into auth.users(id,raw_user_meta_data)
values ('70000000-0000-0000-0000-000000000007','{"requested_role":"rider"}');
update public.profiles set approval_status='reviewing'
where id='70000000-0000-0000-0000-000000000007';
set role service_role;
select public.useme_finalize_owner_approval(
  '20000000-0000-0000-0000-000000000002',
  '70000000-0000-0000-0000-000000000007',
  'reject',
  'reseller'
);
reset role;

do $$
begin
  if not exists (
    select 1 from public.profiles
    where id='70000000-0000-0000-0000-000000000007'
      and role='reseller' and is_active=false and approval_status='rejected'
  ) then raise exception 'Rejected profile is not safely inactive'; end if;
  if not exists (
    select 1 from public.activity_logs
    where entity_id='70000000-0000-0000-0000-000000000007'
      and action='registration.rejected'
  ) then raise exception 'Rejection audit event missing'; end if;
end $$;

select 'PASS: Draft 04 disposable PostgreSQL security assertions' as result;
