\\set ON_ERROR_STOP on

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
\\gset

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

-- Verify that requested roles never grant access before Owner approval.
do $$
begin
  if exists (
    select 1 from public.profiles
    where id in (:'shop_owner_id'::uuid, :'reseller_id'::uuid, :'staff_id'::uuid, :'rider_id'::uuid)
      and (is_active or role <> 'reseller')
  ) then
    raise exception 'A new team signup received active or elevated access';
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
\\gset

select set_config('request.jwt.claim.sub', :'owner_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'owner_id', 'app_metadata', jsonb_build_object('role','owner'))::text,
  false
);
update public.shops set status = 'approved' where id = :'shop_id'::uuid;

-- Shop Owner creates an active product and uploads a scoped gallery image.
select set_config('request.jwt.claim.sub', :'shop_owner_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'shop_owner_id', 'app_metadata', jsonb_build_object('role','shop_owner'))::text,
  false
);
insert into public.products(shop_id, name, description, price_lkr, stock, status)
values (:'shop_id'::uuid, 'Integration Test Product', 'Disposable fixture', 100, 20, 'active')
returning id as product_id
\\gset

insert into storage.objects(bucket_id, name)
values ('useme-products', :'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp');

insert into public.product_images(product_id, storage_path, sort_order)
values (:'product_id'::uuid, :'shop_id' || '/' || :'shop_owner_id' || '/fixture.webp', 0);

-- Reseller sees only the active product from the approved shop.
select set_config('request.jwt.claim.sub', :'reseller_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'reseller_id', 'app_metadata', jsonb_build_object('role','reseller'))::text,
  false
);
do $$
begin
  if (select count(*) from public.products where id = :'product_id'::uuid) <> 1 then
    raise exception 'Approved active product is missing from reseller catalogue';
  end if;
  if (select count(*) from public.product_images where product_id = :'product_id'::uuid) <> 1 then
    raise exception 'Product gallery image is not visible to reseller';
  end if;
end
$$;

-- Reseller creates order 1; stock is reserved atomically and OTP is returned once.
select
  (public.create_reseller_order(
    :'shop_id'::uuid,
    'Test Customer One',
    '0700000101',
    'Test delivery address one',
    '',
    100,
    jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid, 'quantity', 2))
  ) ->> 'id') as order1_id,
  (public.create_reseller_order(
    :'shop_id'::uuid,
    'Test Customer One',
    '0700000101',
    'Test delivery address one',
    '',
    100,
    jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid, 'quantity', 2))
  ) ->> 'delivery_otp') as unused_duplicate_otp
\\gset

-- Replace the duplicate test order above with one actual order and cancel the
-- extra order, so the test keeps the stock math deterministic.
select id as duplicate_order_id
from public.orders
where customer_name = 'Test Customer One'
order by created_at desc
limit 1
\\gset
select public.staff_set_order_status(:'duplicate_order_id'::uuid, 'cancelled');

select
  (public.create_reseller_order(
    :'shop_id'::uuid,
    'Test Customer One',
    '0700000101',
    'Test delivery address one',
    '',
    100,
    jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid, 'quantity', 2))
  ) ->> 'id') as order1_id,
  (public.create_reseller_order(
    :'shop_id'::uuid,
    'Test Customer One',
    '0700000101',
    'Test delivery address one',
    '',
    100,
    jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid, 'quantity', 2))
  ) ->> 'delivery_otp') as otp1
\\gset
