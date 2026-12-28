\set ON_ERROR_STOP on

-- Install the auth.users trigger supplied by the hardening migration.
drop trigger if exists useme_on_auth_user_created on auth.users;
create trigger useme_on_auth_user_created
after insert on auth.users
for each row execute function public.useme_handle_new_auth_user();

select gen_random_uuid() as owner_id,
       gen_random_uuid() as shop_owner_id,
       gen_random_uuid() as reseller_id,
       gen_random_uuid() as staff_id,
       gen_random_uuid() as rider_id
\gset

insert into auth.users(id, email, raw_user_meta_data, raw_app_meta_data) values
  (:'owner_id'::uuid, 'Bryluno.pvt.ltd@gmail.com', '{}'::jsonb, '{}'::jsonb),
  (:'shop_owner_id'::uuid, 'shop-owner@example.test',
    '{"full_name":"Shop Owner","phone":"0700000001","requested_role":"shop_owner"}'::jsonb, '{}'::jsonb),
  (:'reseller_id'::uuid, 'reseller@example.test',
    '{"full_name":"Reseller","phone":"0700000002","requested_role":"reseller"}'::jsonb, '{}'::jsonb),
  (:'staff_id'::uuid, 'staff@example.test',
    '{"full_name":"Staff","phone":"0700000003","requested_role":"staff"}'::jsonb, '{}'::jsonb),
  (:'rider_id'::uuid, 'rider@example.test',
    '{"full_name":"Rider","phone":"0700000004","requested_role":"rider"}'::jsonb, '{}'::jsonb);

select set_config('test.owner_id', :'owner_id', false);
select set_config('test.shop_owner_id', :'shop_owner_id', false);
select set_config('test.reseller_id', :'reseller_id', false);
select set_config('test.staff_id', :'staff_id', false);
select set_config('test.rider_id', :'rider_id', false);

-- New signup role metadata is a request only, never a grant.
do $$
begin
  if exists (
    select 1 from public.profiles
    where id in (
      current_setting('test.shop_owner_id')::uuid,
      current_setting('test.reseller_id')::uuid,
      current_setting('test.staff_id')::uuid,
      current_setting('test.rider_id')::uuid
    )
    and (is_active or role <> 'reseller')
  ) then
    raise exception 'A new team signup received active or elevated access';
  end if;
  if (select requested_role from public.profiles where id = current_setting('test.shop_owner_id')::uuid) <> 'shop_owner' then
    raise exception 'The requested role was not retained for Owner review';
  end if;
end
$$;

set role authenticated;
select set_config('request.jwt.claim.sub', :'owner_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'owner_id', 'app_metadata', jsonb_build_object('role','owner'))::text,
  false
);

select public.useme_approve_profile(:'shop_owner_id'::uuid, 'shop_owner', true);
select public.useme_approve_profile(:'reseller_id'::uuid, 'reseller', true);
select public.useme_approve_profile(:'staff_id'::uuid, 'staff', true);
select public.useme_approve_profile(:'rider_id'::uuid, 'rider', true);

-- Shop Owner creates a shop; Owner approves it.
select set_config('request.jwt.claim.sub', :'shop_owner_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'shop_owner_id', 'app_metadata', jsonb_build_object('role','shop_owner'))::text,
  false
);
insert into public.shops(owner_id, name, description, status)
values (:'shop_owner_id'::uuid, 'Integration Test Shop', 'Disposable test shop', 'pending')
returning id as shop_id
\gset
select set_config('test.shop_id', :'shop_id', false);

select set_config('request.jwt.claim.sub', :'owner_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'owner_id', 'app_metadata', jsonb_build_object('role','owner'))::text,
  false
);
update public.shops set status = 'approved' where id = :'shop_id'::uuid;

-- Shop Owner creates a product and one scoped gallery object.
select set_config('request.jwt.claim.sub', :'shop_owner_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'shop_owner_id', 'app_metadata', jsonb_build_object('role','shop_owner'))::text,
  false
);
insert into public.products(shop_id, name, description, price_lkr, stock, status)
values (:'shop_id'::uuid, 'Integration Test Product', 'Disposable fixture', 100, 20, 'active')
returning id as product_id
\gset
select set_config('test.product_id', :'product_id', false);

select
  auth.uid() as storage_test_uid,
  auth.jwt() -> 'app_metadata' ->> 'role' as storage_test_role,
  storage.foldername(:'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp') as storage_test_folders,
  (storage.foldername(:'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp'))[2] = auth.uid()::text as storage_test_folder_match,
  'useme-products' = 'useme-products' as storage_test_bucket_match,
  exists (select 1 from storage.buckets where id = 'useme-products') as storage_test_bucket_exists,
  exists (
    select 1 from public.shops s
    where s.id::text = (storage.foldername(:'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp'))[1]
      and s.owner_id = auth.uid()
  ) as storage_test_shop_match,
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner' as storage_test_role_match,
  current_user as storage_test_current_user,
  has_table_privilege(current_user, 'storage.objects', 'INSERT') as storage_test_insert_grant,
  (
    'useme-products' = 'useme-products'
    and (storage.foldername(:'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp'))[2] = (select auth.uid())::text
    and (
      (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
      or (
        (select auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner'
        and exists (
          select 1 from public.shops s
          where s.id::text = (storage.foldername(:'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp'))[1]
            and s.owner_id = (select auth.uid())
        )
      )
    )
  ) as storage_test_full_policy_expression;
select policyname, permissive, roles, cmd, qual, with_check
from pg_policies where schemaname = 'storage' and tablename = 'objects';

insert into storage.objects(bucket_id, name)
values ('useme-products', :'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp');

insert into public.product_images(product_id, storage_path, sort_order)
values (:'product_id'::uuid, :'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp', 0);

-- Reseller sees only active products from approved shops and their image gallery.
select set_config('request.jwt.claim.sub', :'reseller_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'reseller_id', 'app_metadata', jsonb_build_object('role','reseller'))::text,
  false
);
do $$
begin
  if (select count(*) from public.products where id = current_setting('test.product_id')::uuid) <> 1 then
    raise exception 'Approved active product is missing from reseller catalogue';
  end if;
  if (select count(*) from public.product_images where product_id = current_setting('test.product_id')::uuid) <> 1 then
    raise exception 'Product gallery image is not visible to reseller';
  end if;
end
$$;

-- Duplicate product lines are rejected without reserving any stock.
do $$
begin
  begin
    perform public.create_reseller_order(
      current_setting('test.shop_id')::uuid,
      'Duplicate Test Customer',
      '0700000199',
      'Test duplicate address',
      '',
      100,
      jsonb_build_array(
        jsonb_build_object('product_id', current_setting('test.product_id')::uuid, 'quantity', 1),
        jsonb_build_object('product_id', current_setting('test.product_id')::uuid, 'quantity', 1)
      )
    );
    raise exception 'Duplicate product lines were accepted';
  exception when raise_exception then
    if sqlerrm = 'Duplicate product lines were accepted' then
      raise;
    end if;
  end;
end
$$;

-- Reseller creates first order; stock is reserved and the plaintext OTP is returned.
select
  result ->> 'id' as order1_id,
  result ->> 'delivery_otp' as otp1
from (
  select public.create_reseller_order(
    :'shop_id'::uuid,
    'Test Customer One',
    '0700000101',
    'Test delivery address one',
    '',
    100,
    jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid, 'quantity', 2))
  ) as result
) created
\gset
select set_config('test.order1_id', :'order1_id', false);
select set_config('test.otp1', :'otp1', false);

-- Staff moves order 1 through processing and ready; one waiting job is created.
select set_config('request.jwt.claim.sub', :'staff_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'staff_id', 'app_metadata', jsonb_build_object('role','staff'))::text,
  false
);
select public.staff_set_order_status(:'order1_id'::uuid, 'processing');
select public.staff_set_order_status(:'order1_id'::uuid, 'ready');
select id as job1_id from public.delivery_jobs where order_id = :'order1_id'::uuid \gset
select set_config('test.job1_id', :'job1_id', false);

-- Rider claims the waiting job and confirms pickup.
select set_config('request.jwt.claim.sub', :'rider_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'rider_id', 'app_metadata', jsonb_build_object('role','rider'))::text,
  false
);
select public.claim_delivery_job(:'job1_id'::uuid);
select (public.update_rider_delivery_status(:'job1_id'::uuid, 'picked_up', null) ->> 'ok') as pickup_ok \gset

-- Five wrong OTP attempts must persist and lock verification for 15 minutes.
do $$
declare
  attempt integer;
  result jsonb;
  job_id uuid := current_setting('test.job1_id')::uuid;
begin
  if current_setting('test.otp1') = '00000000' then
    raise exception 'Test OTP unexpectedly equals the invalid code';
  end if;
  for attempt in 1..5 loop
    result := public.update_rider_delivery_status(job_id, 'delivered', '00000000');
    if result ->> 'ok' <> 'false' then
      raise exception 'Incorrect OTP unexpectedly completed the delivery';
    end if;
  end loop;
end
$$;

-- Create order 2 and prove the correct OTP completes a picked-up job.
select set_config('request.jwt.claim.sub', :'reseller_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'reseller_id', 'app_metadata', jsonb_build_object('role','reseller'))::text,
  false
);
select
  result ->> 'id' as order2_id,
  result ->> 'delivery_otp' as otp2
from (
  select public.create_reseller_order(
    :'shop_id'::uuid,
    'Test Customer Two',
    '0700000102',
    'Test delivery address two',
    '',
    100,
    jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid, 'quantity', 1))
  ) as result
) created
\gset
select set_config('test.order2_id', :'order2_id', false);

select set_config('request.jwt.claim.sub', :'staff_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'staff_id', 'app_metadata', jsonb_build_object('role','staff'))::text,
  false
);
select public.staff_set_order_status(:'order2_id'::uuid, 'processing');
select public.staff_set_order_status(:'order2_id'::uuid, 'ready');
select id as job2_id from public.delivery_jobs where order_id = :'order2_id'::uuid \gset

select set_config('request.jwt.claim.sub', :'rider_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'rider_id', 'app_metadata', jsonb_build_object('role','rider'))::text,
  false
);
select public.claim_delivery_job(:'job2_id'::uuid);
select public.update_rider_delivery_status(:'job2_id'::uuid, 'picked_up', null);
select (
  public.update_rider_delivery_status(:'job2_id'::uuid, 'delivered', :'otp2') ->> 'ok'
) as delivery_ok \gset
select set_config('test.delivery_ok', :'delivery_ok', false);

do $$
begin
  if current_setting('test.delivery_ok') <> 'true' then
    raise exception 'Correct customer OTP did not complete delivery';
  end if;
end
$$;

-- A third order is cancelled by Owner; reserved stock must be restored once.
select set_config('request.jwt.claim.sub', :'reseller_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'reseller_id', 'app_metadata', jsonb_build_object('role','reseller'))::text,
  false
);
select
  result ->> 'id' as order3_id
from (
  select public.create_reseller_order(
    :'shop_id'::uuid,
    'Test Customer Three',
    '0700000103',
    'Test delivery address three',
    '',
    100,
    jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid, 'quantity', 1))
  ) as result
) created
\gset

select set_config('request.jwt.claim.sub', :'owner_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'owner_id', 'app_metadata', jsonb_build_object('role','owner'))::text,
  false
);
select public.staff_set_order_status(:'order3_id'::uuid, 'cancelled');

-- Direct REST writes to orders and direct reads of OTP hashes are blocked.
do $$
begin
  begin
    update public.orders
       set status = 'delivered'
     where id = current_setting('test.order2_id')::uuid;
    raise exception 'Direct order update unexpectedly succeeded';
  exception when insufficient_privilege then
    null;
  end;

  begin
    perform 1 from public.order_delivery_secrets;
    raise exception 'Authenticated user unexpectedly read private OTP hashes';
  exception when insufficient_privilege then
    null;
  end;
end
$$;

reset role;

do $$
declare
  expected_hash text;
  current_stock integer;
begin
  select otp_hash into expected_hash
  from public.order_delivery_secrets
  where order_id = current_setting('test.order1_id')::uuid;
  if expected_hash is null or expected_hash = current_setting('test.otp1') or length(expected_hash) < 30 then
    raise exception 'Delivery OTP was not stored as a one-way hash';
  end if;

  if not exists (
    select 1 from public.order_delivery_secrets
    where order_id = current_setting('test.order1_id')::uuid
      and failed_attempts = 5
      and locked_until > now()
  ) then
    raise exception 'Five incorrect OTP attempts did not activate lockout';
  end if;

  select stock into current_stock
  from public.products
  where id = current_setting('test.product_id')::uuid;
  if current_stock <> 17 then
    raise exception 'Cancelled order did not restore stock exactly once; expected 17, got %', current_stock;
  end if;

  if (select status from public.orders where id = current_setting('test.order2_id')::uuid) <> 'delivered' then
    raise exception 'Correct OTP did not persist delivered order status';
  end if;

  if not exists (select 1 from public.activity_logs where entity_type = 'orders') then
    raise exception 'Operational audit triggers did not record order changes';
  end if;
end
$$;

\\ir commission_settlement_integration.sql

select 'SUPABASE_WORKFLOW_INTEGRATION_OK' as result;
