-- Manual settlement approval and payout confirmation only.
-- This migration never initiates a bank, wallet, or cash transfer.
begin;

alter table public.settlement_batches
  add column if not exists payout_method text,
  add column if not exists payout_reference text not null default '',
  add column if not exists payout_note text not null default '',
  add column if not exists paid_by uuid references public.profiles(id),
  add column if not exists paid_at timestamptz;

alter table public.settlement_batches
  drop constraint if exists settlement_batches_payout_method_check;
alter table public.settlement_batches
  add constraint settlement_batches_payout_method_check
  check (payout_method is null or payout_method in ('bank_transfer','cash','mobile_wallet','other'));

create or replace function public.useme_approve_weekly_settlement(p_batch_id uuid)
returns public.settlement_batches
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_batch public.settlement_batches;
  v_entry_count integer;
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (select 1 from public.profiles p
                    where p.id = v_actor and p.role = 'owner' and p.is_active)
  then raise exception 'Only an active Owner can approve settlements'; end if;

  select * into v_batch from public.settlement_batches
   where id = p_batch_id for update;
  if not found then raise exception 'Settlement batch not found'; end if;
  if v_batch.status <> 'prepared' then
    raise exception 'Only a prepared settlement batch can be approved';
  end if;

  select count(*) into v_entry_count from public.settlement_ledger
   where batch_id = p_batch_id and status = 'batched';
  if v_entry_count = 0 then raise exception 'Settlement batch has no payable ledger entries'; end if;

  if exists (
    select 1 from public.settlement_ledger sl
    join public.order_financial_allocations a on a.id = sl.allocation_id
    where sl.batch_id = p_batch_id
      and (not a.payment_reconciled
        or a.review_expires_at > now()
        or a.refund_status in ('pending','disputed','full')
        or a.settlement_status <> 'batched')
  ) then raise exception 'Settlement contains an unreconciled, unreviewed, or blocked order'; end if;

  update public.settlement_batches
     set status = 'approved', approved_by = v_actor, approved_at = now()
   where id = p_batch_id
   returning * into v_batch;

  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (v_actor, 'weekly_settlement_batch_approved', 'settlement_batches',
          p_batch_id, jsonb_build_object('ledger_entries',v_entry_count));
  return v_batch;
end;
$$;
revoke all on function public.useme_approve_weekly_settlement(uuid) from public, anon;
grant execute on function public.useme_approve_weekly_settlement(uuid) to authenticated;

create or replace function public.useme_record_weekly_settlement_paid(
  p_batch_id uuid,
  p_payout_method text,
  p_payout_reference text,
  p_payout_note text default ''
)
returns public.settlement_batches
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_actor uuid := auth.uid();
  v_batch public.settlement_batches;
  v_reference text := btrim(coalesce(p_payout_reference,''));
begin
  if v_actor is null
     or (auth.jwt() -> 'app_metadata' ->> 'role') <> 'owner'
     or not exists (select 1 from public.profiles p
                    where p.id = v_actor and p.role = 'owner' and p.is_active)
  then raise exception 'Only an active Owner can record settlement payment'; end if;
  if p_payout_method is null or p_payout_method not in ('bank_transfer','cash','mobile_wallet','other') then
    raise exception 'Select a supported payout method';
  end if;
  if length(v_reference) < 3 or length(v_reference) > 120 then
    raise exception 'A valid external payment confirmation reference is required';
  end if;
  if length(coalesce(p_payout_note,'')) > 500 then
    raise exception 'Payout note is too long';
  end if;

  select * into v_batch from public.settlement_batches
   where id = p_batch_id for update;
  if not found then raise exception 'Settlement batch not found'; end if;
  if v_batch.status <> 'approved' then
    raise exception 'Only an approved batch can be marked paid';
  end if;
  if not exists (select 1 from public.settlement_ledger
                 where batch_id = p_batch_id and status = 'batched') then
    raise exception 'No batched ledger entries remain to mark paid';
  end if;

  update public.settlement_ledger set status = 'paid'
   where batch_id = p_batch_id and status = 'batched';
  update public.order_financial_allocations a set settlement_status = 'paid'
   where exists (select 1 from public.settlement_ledger sl
                 where sl.allocation_id = a.id and sl.batch_id = p_batch_id)
     and not exists (select 1 from public.settlement_ledger pending
                     where pending.allocation_id = a.id and pending.status = 'batched');
  update public.settlement_batches
     set status = 'paid', payout_method = p_payout_method,
         payout_reference = v_reference, payout_note = coalesce(p_payout_note,''),
         paid_by = v_actor, paid_at = now()
   where id = p_batch_id
   returning * into v_batch;

  insert into public.activity_logs(actor_id, action, entity_type, entity_id, details)
  values (v_actor, 'weekly_settlement_payment_recorded', 'settlement_batches',
          p_batch_id, jsonb_build_object('payout_method',p_payout_method,
          'payout_reference',v_reference));
  return v_batch;
end;
$$;
revoke all on function public.useme_record_weekly_settlement_paid(uuid,text,text,text) from public, anon;
grant execute on function public.useme_record_weekly_settlement_paid(uuid,text,text,text) to authenticated;

commit;
