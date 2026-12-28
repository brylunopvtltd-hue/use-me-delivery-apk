\set ON_ERROR_STOP on
-- Commission integration tests run only against the disposable PostgreSQL fixture.

set role authenticated;
select set_config('request.jwt.claim.sub', :'owner_id', false);
select set_config(
  'request.jwt.claims',
  jsonb_build_object('sub', :'owner_id', 'app_metadata', jsonb_build_object('role','owner'))::text,
  false
);

select (public.useme_save_commission_policy_draft(5,5,20,3,'Integration test draft') ).id as commission_policy_id \gset
select public.useme_activate_commission_policy(:'commission_policy_id'::uuid);
select public.useme_set_shop_commission_type(:'shop_id'::uuid,'third_party');

-- Third-party shop: 5% reseller, 5% platform, 90% merchant proceeds.
select set_config('request.jwt.claim.sub', :'reseller_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'reseller_id', 'app_metadata', jsonb_build_object('role','reseller'))::text, false);
select result ->> 'id' as commission_order_id, result ->> 'delivery_otp' as commission_otp
from (select public.create_reseller_order(
  :'shop_id'::uuid,'Commission Test Customer','0700000201','Test settlement address','',100,
  jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid,'quantity',1))
) as result) created
\gset
select set_config('test.commission_order_id', :'commission_order_id', false);

select set_config('request.jwt.claim.sub', :'staff_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'staff_id', 'app_metadata', jsonb_build_object('role','staff'))::text, false);
select public.staff_set_order_status(:'commission_order_id'::uuid,'processing');
select public.staff_set_order_status(:'commission_order_id'::uuid,'ready');
select id as commission_job_id from public.delivery_jobs where order_id = :'commission_order_id'::uuid \gset

select set_config('request.jwt.claim.sub', :'rider_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'rider_id', 'app_metadata', jsonb_build_object('role','rider'))::text, false);
select public.claim_delivery_job(:'commission_job_id'::uuid);
select public.update_rider_delivery_status(:'commission_job_id'::uuid,'picked_up',null);
select public.update_rider_delivery_status(:'commission_job_id'::uuid,'delivered',:'commission_otp');

-- Reconcile payment and apply a partial refund adjustment as Owner.
select set_config('request.jwt.claim.sub', :'owner_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'owner_id', 'app_metadata', jsonb_build_object('role','owner'))::text, false);
select public.useme_reconcile_order_payment(:'commission_order_id'::uuid,'cod','COD-HANDOVER-TEST');
select public.useme_record_refund_review(:'commission_order_id'::uuid,10,'partial','Test partial refund');
do $$
declare
  a public.order_financial_allocations;
begin
  select * into a from public.order_financial_allocations
   where order_id = current_setting('test.commission_order_id')::uuid;
  if a.ownership_type <> 'third_party'
     or a.reseller_commission_lkr <> 5
     or a.platform_fee_lkr <> 5
     or a.shop_owner_proceeds_lkr <> 90 then
    raise exception 'Third-party commission allocation does not equal 5/5/90';
  end if;
  if a.refund_amount_lkr <> 10 or a.refund_status <> 'partial' then
    raise exception 'Partial refund was not recorded on the allocation';
  end if;
  if not exists (select 1 from public.settlement_ledger sl
      where sl.allocation_id = a.id and sl.beneficiary_type = 'reseller'
        and sl.entry_type = 'refund_adjustment' and sl.amount_lkr = -0.50) then
    raise exception 'Partial refund reseller adjustment is missing';
  end if;
end
$$;

-- USE ME-owned shop: gross profit 100 - 40 = 60; reseller receives 20% = 12.
select public.useme_set_shop_commission_type(:'shop_id'::uuid,'useme_owned');
select public.useme_set_product_cost(:'product_id'::uuid,40);

select set_config('request.jwt.claim.sub', :'reseller_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'reseller_id', 'app_metadata', jsonb_build_object('role','reseller'))::text, false);
select result ->> 'id' as own_shop_order_id, result ->> 'delivery_otp' as own_shop_otp
from (select public.create_reseller_order(
  :'shop_id'::uuid,'Own Shop Test Customer','0700000202','Test own shop address','',100,
  jsonb_build_array(jsonb_build_object('product_id', :'product_id'::uuid,'quantity',1))
) as result) created
\gset
select set_config('test.own_shop_order_id', :'own_shop_order_id', false);

select set_config('request.jwt.claim.sub', :'staff_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'staff_id', 'app_metadata', jsonb_build_object('role','staff'))::text, false);
select public.staff_set_order_status(:'own_shop_order_id'::uuid,'processing');
select public.staff_set_order_status(:'own_shop_order_id'::uuid,'ready');
select id as own_shop_job_id from public.delivery_jobs where order_id = :'own_shop_order_id'::uuid \gset

select set_config('request.jwt.claim.sub', :'rider_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'rider_id', 'app_metadata', jsonb_build_object('role','rider'))::text, false);
select public.claim_delivery_job(:'own_shop_job_id'::uuid);
select public.update_rider_delivery_status(:'own_shop_job_id'::uuid,'picked_up',null);
select public.update_rider_delivery_status(:'own_shop_job_id'::uuid,'delivered',:'own_shop_otp');

select set_config('request.jwt.claim.sub', :'owner_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'owner_id', 'app_metadata', jsonb_build_object('role','owner'))::text, false);
select public.useme_reconcile_order_payment(:'own_shop_order_id'::uuid,'online','GATEWAY-RECEIPT-TEST');

-- Move the review expiry into the past in the disposable fixture only.
reset role;
update public.order_financial_allocations
   set review_expires_at = now() - interval '1 minute'
 where order_id in (:'commission_order_id'::uuid, :'own_shop_order_id'::uuid);
set role authenticated;
select set_config('request.jwt.claim.sub', :'owner_id', false);
select set_config('request.jwt.claims',
  jsonb_build_object('sub', :'owner_id', 'app_metadata', jsonb_build_object('role','owner'))::text, false);
select public.useme_prepare_weekly_settlement(current_date - 6);

do $$
declare
  a public.order_financial_allocations;
begin
  select * into a from public.order_financial_allocations
   where order_id = current_setting('test.own_shop_order_id')::uuid;
  if a.ownership_type <> 'useme_owned'
     or a.gross_profit_lkr <> 60
     or a.reseller_commission_lkr <> 12
     or a.platform_fee_lkr <> 0
     or a.shop_owner_proceeds_lkr <> 48 then
    raise exception 'USE ME-owned gross-profit commission calculation is incorrect';
  end if;
  if not exists (select 1 from public.settlement_ledger sl
      where sl.allocation_id = a.id and sl.beneficiary_type = 'reseller'
        and sl.amount_lkr = 12 and sl.status = 'batched') then
    raise exception 'Own-shop reseller commission was not added to weekly settlement batch';
  end if;
  if exists (select 1 from public.settlement_ledger sl
      join public.order_financial_allocations x on x.id = sl.allocation_id
      where x.order_id = current_setting('test.commission_order_id')::uuid
        and sl.entry_type = 'allocation' and sl.beneficiary_type = 'platform'
        and sl.amount_lkr <> 5) then
    raise exception 'Third-party platform allocation is incorrect';
  end if;
end
$$;

select id as final_batch_id from public.settlement_batches
where batch_week_start = current_date - 6
\gset
select set_config('test.final_batch_id', :'final_batch_id', false);
select public.useme_approve_weekly_settlement(:'final_batch_id'::uuid);
select public.useme_record_weekly_settlement_paid(
  :'final_batch_id'::uuid, 'other', 'TEST-REF-2026', 'Disposable test only'
);
do $test$
begin
  if not exists (select 1 from public.settlement_batches
    where id = current_setting('test.final_batch_id')::uuid and status = 'paid') then
    raise exception 'Final settlement confirmation missing';
  end if;
  if exists (select 1 from public.settlement_ledger
    where batch_id = current_setting('test.final_batch_id')::uuid and status = 'batched') then
    raise exception 'Settlement ledger contains unpaid batched entries';
  end if;
end $test$;

reset role;
select 'USEME_COMMISSION_SETTLEMENT_INTEGRATION_OK' as result;
