-- Apply after support_refund_operations.sql and invalid_qr_support.sql.
begin;

alter table public.support_request add column if not exists cancellation_reason text;
alter table public.support_request drop constraint if exists support_request_topic_check;
alter table public.support_request add constraint support_request_topic_check
  check (topic in ('PAYMENT','ORDER','RECEIPT','OTHER','QR','CANCELLATION'));
alter table public.support_request drop constraint if exists support_request_cancellation_check;
alter table public.support_request add constraint support_request_cancellation_check
  check (topic <> 'CANCELLATION' or (order_id is not null and cancellation_reason is not null
    and length(btrim(cancellation_reason)) between 3 and 255));

drop index if exists public.support_request_one_active;
create unique index support_request_one_active
  on public.support_request (customer_uid, (coalesce(table_id, '__INVALID_QR__')))
  where status in ('OPEN','ACKNOWLEDGED') and topic <> 'CANCELLATION';
create unique index if not exists support_request_one_cancellation_per_order
  on public.support_request (order_id) where topic = 'CANCELLATION';

create or replace function public.support_request_payload(p_request_id uuid)
returns jsonb language sql stable security definer set search_path = public
as $$
  select jsonb_build_object(
    'id', r.id, 'order_id', r.order_id, 'public_id', o.public_id,
    'table_id', coalesce(r.table_id, ''),
    'table_label', coalesce(t.label, r.table_id, 'Lokasi QR tidak diketahui'),
    'topic', r.topic, 'status', r.status, 'repeat_count', r.repeat_count,
    'created_at', r.created_at, 'last_requested_at', r.last_requested_at,
    'acknowledged_at', r.acknowledged_at, 'resolved_at', r.resolved_at,
    'payment_status', o.status, 'order_created_at', o.created_at, 'total_rp', o.total_rp,
    'cancellation_reason', r.cancellation_reason
  )
  from public.support_request r
  left join public.customer_order o on o.id = r.order_id
  left join public.cafe_table t on t.id = r.table_id
  where r.id = p_request_id;
$$;

-- Ordinary calls keep their table-based cooldown without replacing cancellation requests.
create or replace function public.record_general_support_request(p_topic text, p_table_id text, p_order_id uuid)
returns jsonb language plpgsql set search_path = public
as $$
declare
  active_request public.support_request%rowtype;
  cooldown integer;
begin
  select * into active_request from public.support_request
    where customer_uid = auth.uid() and table_id is not distinct from p_table_id
      and status in ('OPEN','ACKNOWLEDGED') and topic <> 'CANCELLATION'
    for update;

  if found then
    cooldown := greatest(0, 60 - floor(extract(epoch from (now() - active_request.last_requested_at)))::integer);
    if cooldown = 0 then
      update public.support_request set topic = p_topic, order_id = coalesce(p_order_id, order_id),
        repeat_count = repeat_count + 1, last_requested_at = now(), updated_at = now()
        where id = active_request.id;
      cooldown := 60;
    end if;
    return public.support_request_payload(active_request.id)
      || jsonb_build_object('merged', true, 'cooldown_seconds', cooldown);
  end if;

  insert into public.support_request (customer_uid, table_id, order_id, topic)
    values (auth.uid(), p_table_id, p_order_id, p_topic) returning * into active_request;
  return public.support_request_payload(active_request.id)
    || jsonb_build_object('merged', false, 'cooldown_seconds', 60);
exception when unique_violation then
  select * into active_request from public.support_request
    where customer_uid = auth.uid() and table_id is not distinct from p_table_id
      and status in ('OPEN','ACKNOWLEDGED') and topic <> 'CANCELLATION';
  return public.support_request_payload(active_request.id)
    || jsonb_build_object('merged', true, 'cooldown_seconds', 60);
end;
$$;

create or replace function public.request_support(
  p_topic text, p_table_id text default null, p_order_public_id text default null
) returns jsonb language plpgsql security definer set search_path = public
as $$
declare
  selected_order public.customer_order%rowtype;
  selected_table text;
begin
  if auth.uid() is null then raise exception 'Silakan login ulang' using errcode = '42501'; end if;
  if p_topic is null or p_topic not in ('PAYMENT','ORDER','RECEIPT','OTHER') then
    raise exception 'Jenis bantuan tidak valid';
  end if;

  select * into selected_order from public.customer_order
    where owner_uid = auth.uid() and public_id = trim(leading '#' from trim(p_order_public_id))
    order by created_at desc limit 1;
  selected_table := coalesce(selected_order.table_id, nullif(trim(p_table_id), ''));
  if not exists (select 1 from public.cafe_table where id = selected_table and is_active) then
    raise exception 'Meja tidak tersedia. Scan ulang QR meja sebelum memanggil kasir';
  end if;
  return public.record_general_support_request(p_topic, selected_table, selected_order.id);
end;
$$;

create or replace function public.request_invalid_qr_support(p_code text)
returns jsonb language plpgsql security definer set search_path = public
as $$
declare
  normalized_code text := trim(coalesce(p_code, ''));
  selected_table text;
begin
  if auth.uid() is null then raise exception 'Silakan login ulang' using errcode = '42501'; end if;
  if normalized_code = '' or length(normalized_code) > 500 then raise exception 'Kode QR tidak valid'; end if;

  if normalized_code ~* '^NGOPI:[0-9a-f-]{36}$' then
    select q.table_id into selected_table from public.table_qr q
      where q.token::text = lower(substring(normalized_code from 7)) limit 1;
  end if;
  if selected_table is null then
    select t.id into selected_table from public.cafe_table t
      where upper(t.id) = upper(normalized_code) or upper(t.label) = upper(normalized_code) limit 1;
  end if;
  if selected_table is null then
    select t.id into selected_table from public.cafe_table t
      where upper(t.id) = substring(upper(normalized_code) from '(TBL-[0-9]+)') limit 1;
  end if;
  return public.record_general_support_request('QR', selected_table, null);
end;
$$;

create or replace function public.get_my_support_request(p_table_id text)
returns jsonb language plpgsql stable security definer set search_path = public
as $$
declare request_id uuid;
begin
  if auth.uid() is null then raise exception 'Silakan login ulang' using errcode = '42501'; end if;
  select id into request_id from public.support_request
    where customer_uid = auth.uid() and table_id = p_table_id
      and status in ('OPEN','ACKNOWLEDGED') and topic <> 'CANCELLATION'
    order by last_requested_at desc limit 1;
  return public.support_request_payload(request_id);
end;
$$;

create or replace function public.request_paid_order_cancellation(p_order_public_id text, p_reason text)
returns text language plpgsql security definer set search_path = public
as $$
declare
  customer uuid := auth.uid();
  selected_order public.customer_order%rowtype;
  request_status text;
  reason text := btrim(coalesce(p_reason, ''), E' \t\r\n');
begin
  if customer is null then raise exception 'Silakan login ulang' using errcode = '42501'; end if;
  if length(reason) not between 3 and 255 then raise exception 'Alasan wajib berisi 3–255 karakter'; end if;

  select * into selected_order from public.customer_order
    where owner_uid = customer and public_id = trim(leading '#' from trim(p_order_public_id))
    limit 1 for update;
  if not found then raise exception 'Pesanan tidak ditemukan' using errcode = '42501'; end if;

  select status into request_status from public.support_request
    where order_id = selected_order.id and topic = 'CANCELLATION';
  if found then return request_status; end if;
  if selected_order.status::text not in ('PAID','ACCEPTED') then
    raise exception 'Pembatalan hanya dapat diajukan sebelum barista mulai meracik';
  end if;

  insert into public.support_request (customer_uid, table_id, order_id, topic, cancellation_reason)
    values (customer, selected_order.table_id, selected_order.id, 'CANCELLATION', reason)
    returning status into request_status;
  return request_status;
end;
$$;

create or replace function public.get_my_paid_order_cancellation(p_order_public_id text)
returns text language sql stable security definer set search_path = public
as $$
  select r.status from public.support_request r
  join public.customer_order o on o.id = r.order_id
  where r.topic = 'CANCELLATION' and r.customer_uid = auth.uid() and o.owner_uid = auth.uid()
    and o.public_id = trim(leading '#' from trim(p_order_public_id));
$$;

revoke all on function public.support_request_payload(uuid), public.record_general_support_request(text,text,uuid),
  public.request_paid_order_cancellation(text,text), public.get_my_paid_order_cancellation(text),
  public.request_support(text,text,text), public.request_invalid_qr_support(text), public.get_my_support_request(text)
  from public, anon, authenticated;
grant execute on function public.request_paid_order_cancellation(text,text),
  public.get_my_paid_order_cancellation(text), public.request_support(text,text,text),
  public.request_invalid_qr_support(text), public.get_my_support_request(text) to authenticated;

notify pgrst, 'reload schema';
commit;
