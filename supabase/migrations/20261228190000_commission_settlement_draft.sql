-- USE ME commission policy, immutable order allocation snapshots, and settlement ledger.
-- REVIEW ONLY: do not apply to the live Supabase project without separate Owner approval.
begin;

create table if not exists public.commission_policy_versions (
  id uuid primary key default gen_random_uuid(),
  version_no integer not null unique,
  status text not null default 'draft' check (status in ('draft','active','superseded')),
  third_party_reseller_pct numeric(7,4) not null check (third_party_reseller_pct between 0 and 100),
  third_party_platform_pct numeric(7,4) not null check (third_party_platform_pct between 0 and 100),
  own_shop_reseller_gross_profit_pct numeric(7,4) not null check (own_shop_reseller_gross_profit_pct between 0 and 100),
  refund_review_days integer not null check (refund_review_days between 0 and 60),
  settlement_cadence text not null check (settlement_cadence = 'weekly'),
  currency_code text not null default 'LKR' check (currency_code = 'LKR'),
  created_by uuid references public.profiles(id),
  created_at timestamptz not null default now(),
  activated_by uuid references public.profiles(id),
  activated_at timestamptz,
  change_reason text not null default ''
);

create unique index if not exists commission_policy_one_active
  on public.commission_policy_versions ((status))
  where status = 'active';

insert into public.commission_policy_versions (
  version_no, status, third_party_reseller_pct, third_party_platform_pct,
  own_shop_reseller_gross_profit_pct, refund_review_days,
  settlement_cadence, change_reason
)
values (1, 'draft', 5, 5, 20, 3, 'weekly',
        'Initial USE ME commission policy draft; not active.')
on conflict (version_no) do nothing;

create table if not exists public.shop_commission_profiles (
  shop_id uuid primary key references public.shops(id) on delete cascade,
  ownership_type text not null default 'third_party'
    check (ownership_type in ('third_party','useme_owned')),
  updated_by uuid references public.profiles(id),
  updated_at timestamptz not null default now()
);

-- Product costs are kept out of the public catalogue table so resellers cannot
-- read supplier purchase prices through the normal products SELECT policy.
create table if not exists public.product_costs (
  product_id uuid primary key references public.products(id) on delete cascade,
  cost_price_lkr numeric(14,2) not null default 0 check (cost_price_lkr >= 0),
  updated_by uuid references public.profiles(id),
  updated_at timestamptz not null default now()
);
alter table public.product_costs enable row level security;
create policy "product costs owner or shop owner read"
on public.product_costs for select to authenticated
using (
  (select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
  or exists (select 1 from public.products p join public.shops s on s.id = p.shop_id
             where p.id = product_costs.product_id and s.owner_id = (select auth.uid()))
);
revoke insert, update, delete on public.product_costs from anon, authenticated;

-- Keep order-line cost snapshots in a private table, never in order_items where
-- reseller read access could expose them.
create table if not exists public.order_item_cost_snapshots (
  order_item_id uuid primary key references public.order_items(id) on delete cascade,
  cost_price_lkr numeric(14,2) not null check (cost_price_lkr >= 0),
  created_at timestamptz not null default now()
);
alter table public.order_item_cost_snapshots enable row level security;
revoke all on table public.order_item_cost_snapshots from public, anon, authenticated;

create or replace function public.useme_snapshot_product_cost()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_cost numeric(14,2);
begin
  select coalesce(pc.cost_price_lkr, 0) into v_cost
  from public.products p
  left join public.product_costs pc on pc.product_id = p.id
  where p.id = new.product_id;
  if not found then raise exception 'Product was not found for cost snapshot'; end if;
  insert into public.order_item_cost_snapshots(order_item_id, cost_price_lkr)
  values (new.id, v_cost);
  return new;
end;
$$;
drop trigger if exists useme_order_item_cost_snapshot on public.order_items;
create trigger useme_order_item_cost_snapshot
after insert on public.order_items
for each row execute function public.useme_snapshot_product_cost();

create or replace function public.useme_set_product_cost(
  p_product_id uuid, p_cost_price_lkr numeric
)
returns public.product_costs
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_result public.product_costs;
begin
  if v_actor is null or p_cost_price_lkr is null or p_cost_price_lkr < 0 then
    raise exception 'A valid product cost is required';
  end if;
  if not (
    ((auth.jwt() -> 'app_metadata' ->> 'role') = 'owner'
      and exists (select 1 from public.profiles p where p.id = v_actor and p.role = 'owner' and p.is_active))
    or exists (select 1 from public.products p join public.shops s on s.id = p.shop_id
               where p.id = p_product_id and s.owner_id = v_actor
                 and (auth.jwt() -> 'app_metadata' ->> 'role') = 'shop_owner')
  ) then raise exception 'Only the Owner or owning Shop Owner can set product cost'; end if;
  insert into public.product_costs(product_id,cost_price_lkr,updated_by,updated_at)
  values (p_product_id,round(p_cost_price_lkr,2),v_actor,now())
  on conflict (product_id) do update set cost_price_lkr = excluded.cost_price_lkr,
    updated_by = v_actor, updated_at = now()
  returning * into v_result;
  insert into public.activity_logs(actor_id,action,entity_type,entity_id,details)
  values (v_actor,'product_cost_updated','products',p_product_id,
          jsonb_build_object('cost_price_lkr',round(p_cost_price_lkr,2)));
  return v_result;
end;
$$;
revoke all on function public.useme_set_product_cost(uuid,numeric) from public, anon;
grant execute on function public.useme_set_product_cost(uuid,numeric) to authenticated;

create table if not exists public.order_financial_allocations (
  id uuid primary key default gen_random_uuid(),
  order_id uuid not null unique references public.orders(id),
  reseller_id uuid not null references public.profiles(id),
  shop_id uuid not null references public.shops(id),
  policy_version_id uuid not null references public.commission_policy_versions(id),
  ownership_type text not null check (ownership_type in ('third_party','useme_owned')),
  eligible_merchandise_lkr numeric(14,2) not null check (eligible_merchandise_lkr >= 0),
  cost_snapshot_lkr numeric(14,2) not null default 0 check (cost_snapshot_lkr >= 0),
  gross_profit_lkr numeric(14,2) not null default 0,
  reseller_commission_lkr numeric(14,2) not null check (reseller_commission_lkr >= 0),
  platform_fee_lkr numeric(14,2) not null check (platform_fee_lkr >= 0),
  shop_owner_proceeds_lkr numeric(14,2) not null check (shop_owner_proceeds_lkr >= 0),
  delivery_fee_lkr numeric(14,2) not null default 0 check (delivery_fee_lkr >= 0),
  review_expires_at timestamptz not null,
  payment_method text not null default 'unrecorded'
    check (payment_method in ('cod','online','unrecorded')),
  payment_reconciled boolean not null default false,
  refund_status text not null default 'none'
    check (refund_status in ('none','pending','partial','full','disputed')),
  refund_amount_lkr numeric(14,2) not null default 0 check (refund_amount_lkr >= 0),
  payment_reference text not null default '',
  payment_reconciled_by uuid references public.profiles(id),
  payment_reconciled_at timestamptz,
  settlement_status text not null default 'held'
    check (settlement_status in ('held','eligible','batched','paid','cancelled')),
  created_at timestamptz not null default now(),
  delivered_at timestamptz not null
);

create table if not exists public.settlement_batches (
  id uuid primary key default gen_random_uuid(),
  batch_week_start date not null,
  batch_week_end date not null,
  status text not null default 'prepared'
    check (status in ('prepared','approved','paid','cancelled')),
  created_by uuid not null references public.profiles(id),
  created_at timestamptz not null default now(),
  approved_by uuid references public.profiles(id),
  approved_at timestamptz,
  unique (batch_week_start, batch_week_end),
  check (batch_week_end >= batch_week_start)
);

create table if not exists public.settlement_ledger (
  id uuid primary key default gen_random_uuid(),
  allocation_id uuid not null references public.order_financial_allocations(id),
  batch_id uuid references public.settlement_batches(id),
  beneficiary_type text not null
    check (beneficiary_type in ('reseller','platform','shop_owner')),
  beneficiary_id uuid references public.profiles(id),
  amount_lkr numeric(14,2) not null,
  entry_type text not null default 'allocation'
    check (entry_type in ('allocation','refund_adjustment','chargeback_adjustment','payout')),
  status text not null default 'pending'
    check (status in ('pending','batched','paid','void')),
  created_at timestamptz not null default now(),
  unique (allocation_id, beneficiary_type, entry_type)
);

alter table public.commission_policy_versions enable row level security;
alter table public.shop_commission_profiles enable row level security;
alter table public.order_financial_allocations enable row level security;
alter table public.settlement_batches enable row level security;
alter table public.settlement_ledger enable row level security;

create policy "commission policy owner read"
on public.commission_policy_versions for select to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

create policy "shop commission profile owner read"
on public.shop_commission_profiles for select to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

create policy "financial allocations owner read"
on public.order_financial_allocations for select to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

create policy "settlement batches owner read"
on public.settlement_batches for select to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

create policy "settlement ledger owner read"
on public.settlement_ledger for select to authenticated
using ((select auth.jwt() -> 'app_metadata' ->> 'role') = 'owner');

revoke insert, update, delete on public.commission_policy_versions,
  public.shop_commission_profiles, public.order_financial_allocations,
  public.settlement_batches, public.settlement_ledger
from anon, authenticated;

-- Save a new immutable draft version. It never activates or changes an existing order.
create or replace function public.useme_save_commission_policy_draft(
  p_third_party_reseller_pct numeric,
  p_third_party_platform_pct numeric,
  p_own_shop_reseller_gross_profit_pct numeric,
  p_refund_review_days integer,
  p_change_reason text default ''
)
returns public.commission_policy_versions
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_next_version integer;
  v_result public.commission_policy_versions;
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (select 1 from public.profiles p
                    where p.id = v_actor and p.role = 'owner' and p.is_active)
  then
    raise exception 'Only an active Owner can save commission drafts';
  end if;
  if p_third_party_reseller_pct < 0 or p_third_party_platform_pct < 0
     or p_third_party_reseller_pct + p_third_party_platform_pct > 100
     or p_own_shop_reseller_gross_profit_pct < 0
     or p_own_shop_reseller_gross_profit_pct > 100
     or p_refund_review_days < 0 or p_refund_review_days > 60
  then
    raise exception 'Commission or review settings are outside allowed limits';
  end if;
  select coalesce(max(version_no), 0) + 1 into v_next_version
  from public.commission_policy_versions;
  insert into public.commission_policy_versions (
    version_no, status, third_party_reseller_pct, third_party_platform_pct,
    own_shop_reseller_gross_profit_pct, refund_review_days, settlement_cadence,
    created_by, change_reason
  ) values (
    v_next_version, 'draft', p_third_party_reseller_pct, p_third_party_platform_pct,
    p_own_shop_reseller_gross_profit_pct, p_refund_review_days, 'weekly',
    v_actor, coalesce(p_change_reason, '')
  ) returning * into v_result;
  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (v_actor, 'commission_policy_draft_saved', 'commission_policy_versions',
          v_result.id, jsonb_build_object('version_no', v_next_version,
          'third_party_reseller_pct', p_third_party_reseller_pct,
          'third_party_platform_pct', p_third_party_platform_pct,
          'own_shop_reseller_gross_profit_pct', p_own_shop_reseller_gross_profit_pct,
          'refund_review_days', p_refund_review_days, 'settlement_cadence', 'weekly'));
  return v_result;
end;
$$;

revoke all on function public.useme_save_commission_policy_draft(numeric,numeric,numeric,integer,text)
  from public, anon;
grant execute on function public.useme_save_commission_policy_draft(numeric,numeric,numeric,integer,text)
  to authenticated;

-- Explicit activation is a separate Owner action and is intentionally not called by this app flow.
create or replace function public.useme_activate_commission_policy(p_policy_id uuid)
returns public.commission_policy_versions
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_result public.commission_policy_versions;
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (select 1 from public.profiles p
                    where p.id = v_actor and p.role = 'owner' and p.is_active)
  then raise exception 'Only an active Owner can activate commission policy'; end if;
  update public.commission_policy_versions set status = 'superseded'
    where status = 'active';
  update public.commission_policy_versions
     set status = 'active', activated_by = v_actor, activated_at = now()
   where id = p_policy_id and status = 'draft'
   returning * into v_result;
  if not found then raise exception 'Draft policy not found'; end if;
  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (v_actor, 'commission_policy_activated', 'commission_policy_versions',
          p_policy_id, jsonb_build_object('version_no', v_result.version_no));
  return v_result;
end;
$$;
revoke all on function public.useme_activate_commission_policy(uuid) from public, anon;
grant execute on function public.useme_activate_commission_policy(uuid) to authenticated;

-- Shop ownership classification is explicit; no shop is inferred to be USE ME-owned.
create or replace function public.useme_set_shop_commission_type(
  p_shop_id uuid, p_ownership_type text
)
returns public.shop_commission_profiles
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_result public.shop_commission_profiles;
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (select 1 from public.profiles p
                    where p.id = v_actor and p.role = 'owner' and p.is_active)
  then raise exception 'Only an active Owner can classify shop ownership'; end if;
  if p_ownership_type not in ('third_party','useme_owned') then
    raise exception 'Unsupported shop ownership type';
  end if;
  insert into public.shop_commission_profiles(shop_id, ownership_type, updated_by, updated_at)
  values (p_shop_id, p_ownership_type, v_actor, now())
  on conflict (shop_id) do update set ownership_type = excluded.ownership_type,
    updated_by = excluded.updated_by, updated_at = now()
  returning * into v_result;
  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (v_actor, 'shop_commission_type_changed', 'shops', p_shop_id,
          jsonb_build_object('ownership_type', p_ownership_type));
  return v_result;
end;
$$;
revoke all on function public.useme_set_shop_commission_type(uuid,text) from public, anon;
grant execute on function public.useme_set_shop_commission_type(uuid,text) to authenticated;

-- Financial snapshots are created only on delivery, only while an active policy exists.
-- Original allocations are immutable; later refunds are separate adjustment records.
create or replace function public.useme_snapshot_order_financials()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_policy public.commission_policy_versions;
  v_shop_type text;
  v_cost numeric(14,2);
  v_revenue numeric(14,2);
  v_reseller numeric(14,2);
  v_platform numeric(14,2);
  v_shop_owner numeric(14,2);
  v_profit numeric(14,2);
  v_shop_owner_id uuid;
  v_delivered_at timestamptz;
begin
  if new.status <> 'delivered' or old.status = 'delivered' then return new; end if;
  select * into v_policy from public.commission_policy_versions
   where status = 'active' order by version_no desc limit 1;
  if not found then return new; end if;

  select coalesce(scp.ownership_type, 'third_party'), s.owner_id
    into v_shop_type, v_shop_owner_id
  from public.shops s
  left join public.shop_commission_profiles scp on scp.shop_id = s.id
  where s.id = new.shop_id;

  select coalesce(sum(oi.quantity * oi.unit_price_lkr), 0),
         coalesce(sum(oi.quantity * coalesce(cs.cost_price_lkr,0)), 0)
    into v_revenue, v_cost
  from public.order_items oi
  left join public.order_item_cost_snapshots cs on cs.order_item_id = oi.id
  where oi.order_id = new.id;

  if v_shop_type = 'useme_owned' then
    v_profit := v_revenue - v_cost;
    v_reseller := greatest(v_profit, 0) * v_policy.own_shop_reseller_gross_profit_pct / 100;
    v_platform := 0;
    v_shop_owner := greatest(v_profit - v_reseller, 0);
  else
    v_reseller := v_revenue * v_policy.third_party_reseller_pct / 100;
    v_platform := v_revenue * v_policy.third_party_platform_pct / 100;
    v_shop_owner := v_revenue - v_reseller - v_platform;
    v_profit := 0;
  end if;

  v_reseller := round(v_reseller, 2);
  v_platform := round(v_platform, 2);
  v_shop_owner := round(v_shop_owner, 2);
  v_delivered_at := coalesce(new.updated_at, now());

  insert into public.order_financial_allocations(
    order_id, reseller_id, shop_id, policy_version_id, ownership_type,
    eligible_merchandise_lkr, cost_snapshot_lkr, gross_profit_lkr,
    reseller_commission_lkr, platform_fee_lkr, shop_owner_proceeds_lkr,
    delivery_fee_lkr, review_expires_at, delivered_at
  ) values (
    new.id, new.reseller_id, new.shop_id, v_policy.id, v_shop_type,
    round(v_revenue,2), round(v_cost,2), round(v_profit,2),
    v_reseller, v_platform, v_shop_owner, new.delivery_fee_lkr,
    v_delivered_at + make_interval(days => v_policy.refund_review_days),
    v_delivered_at
  ) on conflict (order_id) do nothing;

  insert into public.settlement_ledger(allocation_id, beneficiary_type, beneficiary_id, amount_lkr)
  select a.id, 'reseller', a.reseller_id, a.reseller_commission_lkr
  from public.order_financial_allocations a where a.order_id = new.id
  on conflict (allocation_id, beneficiary_type, entry_type) do nothing;

  insert into public.settlement_ledger(allocation_id, beneficiary_type, beneficiary_id, amount_lkr)
  select a.id, 'platform', null, a.platform_fee_lkr
  from public.order_financial_allocations a where a.order_id = new.id
  on conflict (allocation_id, beneficiary_type, entry_type) do nothing;

  insert into public.settlement_ledger(allocation_id, beneficiary_type, beneficiary_id, amount_lkr)
  select a.id, 'shop_owner', v_shop_owner_id, a.shop_owner_proceeds_lkr
  from public.order_financial_allocations a where a.order_id = new.id
  on conflict (allocation_id, beneficiary_type, entry_type) do nothing;

  return new;
end;
$$;

drop trigger if exists useme_order_financial_snapshot on public.orders;
create trigger useme_order_financial_snapshot
after update of status on public.orders
for each row execute function public.useme_snapshot_order_financials();

-- Refund requests are recorded as immutable adjustments and hold the affected order allocation.
create or replace function public.useme_record_refund_review(
  p_order_id uuid, p_refund_amount_lkr numeric, p_refund_status text, p_reason text default ''
)
returns public.order_financial_allocations
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_allocation public.order_financial_allocations;
  v_refund numeric(14,2);
  v_delta numeric(14,2);
  v_ratio numeric;
  v_reseller_adjustment numeric(14,2);
  v_platform_adjustment numeric(14,2);
  v_shop_adjustment numeric(14,2);
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (select 1 from public.profiles p
                    where p.id = v_actor and p.role = 'owner' and p.is_active)
  then raise exception 'Only an active Owner can record refund reviews'; end if;
  if p_refund_status not in ('pending','partial','full','disputed')
     or p_refund_amount_lkr is null or p_refund_amount_lkr < 0 then
    raise exception 'Invalid refund review details';
  end if;
  select * into v_allocation from public.order_financial_allocations
   where order_id = p_order_id for update;
  if not found then raise exception 'Delivered order allocation was not found'; end if;
  v_refund := round(p_refund_amount_lkr, 2);
  if v_refund > v_allocation.eligible_merchandise_lkr then
    raise exception 'Refund cannot exceed eligible merchandise amount';
  end if;
  if v_refund < v_allocation.refund_amount_lkr then
    raise exception 'Cumulative refund amount cannot be reduced';
  end if;
  v_delta := v_refund - v_allocation.refund_amount_lkr;

  if p_refund_status in ('partial','full') then
    if (p_refund_status = 'full' and v_refund <> v_allocation.eligible_merchandise_lkr)
       or (p_refund_status = 'partial' and v_refund >= v_allocation.eligible_merchandise_lkr) then
      raise exception 'Refund amount does not match the selected refund status';
    end if;
    if v_delta > 0 and v_allocation.eligible_merchandise_lkr > 0 then
      v_ratio := v_delta / v_allocation.eligible_merchandise_lkr;
      v_reseller_adjustment := round(v_allocation.reseller_commission_lkr * v_ratio, 2);
      v_platform_adjustment := round(v_allocation.platform_fee_lkr * v_ratio, 2);
      v_shop_adjustment := round(v_allocation.shop_owner_proceeds_lkr * v_ratio, 2);

      insert into public.settlement_ledger(
        allocation_id, beneficiary_type, beneficiary_id, amount_lkr, entry_type
      ) values
        (v_allocation.id, 'reseller', v_allocation.reseller_id, -v_reseller_adjustment, 'refund_adjustment'),
        (v_allocation.id, 'platform', null, -v_platform_adjustment, 'refund_adjustment'),
        (v_allocation.id, 'shop_owner',
          (select s.owner_id from public.shops s where s.id = v_allocation.shop_id),
          -v_shop_adjustment, 'refund_adjustment')
      on conflict (allocation_id, beneficiary_type, entry_type)
      do update set amount_lkr = public.settlement_ledger.amount_lkr + excluded.amount_lkr;
    end if;
  end if;

  update public.order_financial_allocations
     set refund_status = p_refund_status,
         refund_amount_lkr = case when p_refund_status in ('partial','full') then v_refund else refund_amount_lkr end,
         settlement_status = case
           when p_refund_status in ('pending','disputed') then 'held'
           when p_refund_status = 'full' then 'cancelled'
           else 'held' end
   where id = v_allocation.id returning * into v_allocation;

  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (v_actor, 'refund_review_recorded', 'orders', p_order_id,
          jsonb_build_object('refund_amount_lkr', v_refund,
          'refund_status', p_refund_status, 'reason', coalesce(p_reason,'')));
  return v_allocation;
end;
$$;
revoke all on function public.useme_record_refund_review(uuid,numeric,text,text) from public, anon;
grant execute on function public.useme_record_refund_review(uuid,numeric,text,text) to authenticated;

-- Owner records the verified COD handover or gateway receipt. This does not issue a payout.
create or replace function public.useme_reconcile_order_payment(
  p_order_id uuid, p_payment_method text, p_payment_reference text default ''
)
returns public.order_financial_allocations
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_result public.order_financial_allocations;
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (select 1 from public.profiles p
                    where p.id = v_actor and p.role = 'owner' and p.is_active)
  then raise exception 'Only an active Owner can reconcile order payments'; end if;
  if p_payment_method not in ('cod','online') then
    raise exception 'Payment method must be COD or online';
  end if;
  update public.order_financial_allocations
     set payment_method = p_payment_method,
         payment_reference = coalesce(p_payment_reference,''),
         payment_reconciled = true,
         payment_reconciled_by = v_actor,
         payment_reconciled_at = now()
   where order_id = p_order_id and refund_status in ('none','partial')
   returning * into v_result;
  if not found then raise exception 'Eligible delivered order allocation was not found or is on refund hold'; end if;
  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (v_actor, 'order_payment_reconciled', 'orders', p_order_id,
          jsonb_build_object('payment_method',p_payment_method,
          'payment_reference',coalesce(p_payment_reference,'')));
  return v_result;
end;
$$;
revoke all on function public.useme_reconcile_order_payment(uuid,text,text) from public, anon;
grant execute on function public.useme_reconcile_order_payment(uuid,text,text) to authenticated;

-- Weekly batch creation is a preview/queue only. It never executes a bank/mobile payout.
create or replace function public.useme_prepare_weekly_settlement(p_week_start date)
returns public.settlement_batches
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_batch public.settlement_batches;
  v_week_end date := p_week_start + 6;
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (select 1 from public.profiles p
                    where p.id = v_actor and p.role = 'owner' and p.is_active)
  then raise exception 'Only an active Owner can prepare settlement batches'; end if;
  insert into public.settlement_batches(batch_week_start,batch_week_end,created_by)
  values (p_week_start,v_week_end,v_actor)
  on conflict (batch_week_start,batch_week_end) do update
    set batch_week_end = excluded.batch_week_end
  returning * into v_batch;

  update public.order_financial_allocations
     set settlement_status = 'eligible'
   where settlement_status = 'held'
     and refund_status in ('none','partial')
     and review_expires_at <= now()
     and payment_reconciled = true
     and delivered_at::date between p_week_start and v_week_end;

  update public.settlement_ledger sl set batch_id = v_batch.id, status = 'batched'
  from public.order_financial_allocations a
  where sl.allocation_id = a.id
    and sl.batch_id is null
    and sl.status = 'pending'
    and a.settlement_status = 'eligible'
    and a.delivered_at::date between p_week_start and v_week_end;

  update public.order_financial_allocations a set settlement_status = 'batched'
  where a.settlement_status = 'eligible'
    and a.delivered_at::date between p_week_start and v_week_end
    and exists (select 1 from public.settlement_ledger sl
                where sl.allocation_id = a.id and sl.batch_id = v_batch.id);
  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (v_actor, 'weekly_settlement_batch_prepared', 'settlement_batches',
          v_batch.id, jsonb_build_object('week_start',p_week_start,'week_end',v_week_end));
  return v_batch;
end;
$$;
revoke all on function public.useme_prepare_weekly_settlement(date) from public, anon;
grant execute on function public.useme_prepare_weekly_settlement(date) to authenticated;

commit;
