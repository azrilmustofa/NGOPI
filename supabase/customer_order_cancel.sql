begin;

alter table public.customer_order
  add column if not exists customer_cancel_started_at timestamptz;

-- Serializes issuing a Snap link with the cancellation claim for the same order.
create or replace function public.guard_payment_during_customer_cancel()
returns trigger language plpgsql security definer set search_path = public
as $$
declare
  order_state text;
  cancel_started timestamptz;
begin
  if tg_op = 'INSERT' then
    if new.status::text not in ('CREATING', 'PENDING') then return new; end if;
  elsif (new.snap_token is not distinct from old.snap_token
      and new.redirect_url is not distinct from old.redirect_url)
      or (new.snap_token is null and new.redirect_url is null) then
    return new;
  end if;

  select status::text, customer_cancel_started_at into order_state, cancel_started
  from public.customer_order where id = new.order_id for update;
  if order_state is distinct from 'AWAITING_PAYMENT'
    or cancel_started > clock_timestamp() - interval '90 seconds' then
    raise exception 'Pembayaran tidak dapat dibuka karena status pesanan sudah berubah' using errcode = '23514';
  end if;
  return new;
end;
$$;

create or replace function public.guard_customer_cancel_completion()
returns trigger language plpgsql set search_path = public
as $$
begin
  -- Provider notifications can still record payment. Only postpone CANCELLED while
  -- the worker is checking every attempt and the provider confirmation.
  if old.status::text = 'AWAITING_PAYMENT' and new.status::text = 'CANCELLED'
    and old.customer_cancel_started_at > clock_timestamp() - interval '90 seconds'
    and new.customer_cancel_started_at is not distinct from old.customer_cancel_started_at then
    raise exception 'Pembatalan pelanggan masih diproses' using errcode = '40001';
  end if;
  return new;
end;
$$;

drop trigger if exists guard_payment_during_customer_cancel on public.payment_attempt;
create trigger guard_payment_during_customer_cancel
  before insert or update of snap_token, redirect_url on public.payment_attempt
  for each row execute function public.guard_payment_during_customer_cancel();

drop trigger if exists guard_customer_cancel_completion on public.customer_order;
create trigger guard_customer_cancel_completion before update of status on public.customer_order
  for each row execute function public.guard_customer_cancel_completion();

create or replace function public.begin_customer_order_cancel(p_order_id uuid, p_owner_uid uuid)
returns jsonb language plpgsql security definer set search_path = public
as $$
declare
  selected_order public.customer_order%rowtype;
  claim_at timestamptz := clock_timestamp();
  attempts jsonb;
begin
  select * into selected_order from public.customer_order
  where id = p_order_id and owner_uid = p_owner_uid for update;
  if not found then return jsonb_build_object('status', 'NOT_FOUND'); end if;
  if selected_order.status::text <> 'AWAITING_PAYMENT' then
    return jsonb_build_object('status', case when selected_order.status::text = 'CANCELLED'
      then 'CANCELLED' else 'PAID' end);
  end if;
  if exists (select 1 from public.payment_attempt where order_id = p_order_id
    and status::text in ('PAID', 'REFUND_PENDING', 'REFUNDED')) then
    return jsonb_build_object('status', 'PAID');
  end if;
  if selected_order.customer_cancel_started_at > claim_at - interval '90 seconds'
    or exists (select 1 from public.payment_attempt where order_id = p_order_id and status::text = 'CREATING') then
    return jsonb_build_object('status', 'BUSY');
  end if;

  select coalesce(jsonb_agg(jsonb_build_object('provider_order_id', provider_order_id,
    'snap_token', snap_token, 'has_redirect', nullif(redirect_url, '') is not null)), '[]'::jsonb)
  into attempts from public.payment_attempt where order_id = p_order_id;

  update public.customer_order set customer_cancel_started_at = claim_at where id = p_order_id;
  return jsonb_build_object('status', 'CLAIMED', 'claim_at', claim_at, 'attempts', attempts);
end;
$$;

create or replace function public.finish_customer_order_cancel(
  p_order_id uuid, p_claim_at timestamptz, p_provider_closed boolean
) returns text language plpgsql security definer set search_path = public
as $$
declare selected_order public.customer_order%rowtype;
begin
  select * into selected_order from public.customer_order where id = p_order_id for update;
  if not found or p_claim_at is null or selected_order.customer_cancel_started_at is distinct from p_claim_at then
    return 'CONFLICT';
  end if;

  if selected_order.status::text <> 'AWAITING_PAYMENT' or exists (
    select 1 from public.payment_attempt where order_id = p_order_id
    and status::text in ('PAID', 'REFUND_PENDING', 'REFUNDED')
  ) then
    update public.customer_order set customer_cancel_started_at = null where id = p_order_id;
    return case when selected_order.status::text = 'CANCELLED' then 'CANCELLED' else 'PAID' end;
  end if;

  if p_provider_closed is not true or p_claim_at <= clock_timestamp() - interval '90 seconds' then
    update public.customer_order set customer_cancel_started_at = null where id = p_order_id;
    return 'RELEASED';
  end if;

  update public.payment_attempt set status = 'CANCELLED', updated_at = now()
    where order_id = p_order_id and status::text = 'PENDING';
  update public.customer_order set status = 'CANCELLED',
    cancellation_reason = 'Dibatalkan oleh pelanggan sebelum pembayaran',
    updated_at = now(), customer_cancel_started_at = null
    where id = p_order_id;
  return 'CANCELLED';
end;
$$;

revoke all on function public.guard_payment_during_customer_cancel(),
  public.guard_customer_cancel_completion(), public.begin_customer_order_cancel(uuid, uuid),
  public.finish_customer_order_cancel(uuid, timestamptz, boolean) from public, anon, authenticated;
grant execute on function public.begin_customer_order_cancel(uuid, uuid),
  public.finish_customer_order_cancel(uuid, timestamptz, boolean) to service_role;

notify pgrst, 'reload schema';
commit;
