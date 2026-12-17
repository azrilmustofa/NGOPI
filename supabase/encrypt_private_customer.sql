-- encrypt_private_customer.sql (UAS PML No. 10: enkripsi AES data pengguna)
-- Edge Function create-payment kini menyimpan private_customer.name dan phone_e164 terenkripsi AES-256-GCM
-- ("enc:v1:..."). Teks terenkripsi lebih panjang dan tidak berformat +62..., jadi aturan format/panjang lama
-- pada dua kolom ini dilepas. Validasi format nomor tetap dilakukan Edge Function sebelum dienkripsi.
-- Jalankan sekali di SQL Editor. Aman dijalankan ulang.

-- 1) Lepas CHECK constraint yang memeriksa isi kolom name / phone_e164 (constraint persetujuan tidak disentuh).
do $$
declare r record;
begin
  for r in
    select con.conname, pg_get_constraintdef(con.oid) as def
    from pg_constraint con
    where con.conrelid = 'public.private_customer'::regclass
      and con.contype = 'c'
      and (pg_get_constraintdef(con.oid) ~* '\mphone_e164\M' or pg_get_constraintdef(con.oid) ~* '\mname\M')
      and pg_get_constraintdef(con.oid) !~* 'consent'
  loop
    raise notice 'Melepas constraint % : %', r.conname, r.def;
    execute format('alter table public.private_customer drop constraint %I', r.conname);
  end loop;
end $$;

-- 2) Pastikan kolom bertipe text (bukan varchar(n)) agar teks terenkripsi tidak terpotong / ditolak.
alter table public.private_customer alter column name type text;
alter table public.private_customer alter column phone_e164 type text;

-- 3) Cek: constraint yang tersisa & contoh data terbaru (pesanan baru harus berawalan enc:v1:)
select conname, pg_get_constraintdef(oid) from pg_constraint
where conrelid = 'public.private_customer'::regclass;

select c.order_id, o.public_id, o.created_at, c.name, c.phone_e164
from public.private_customer c
join public.customer_order o on o.id = c.order_id
order by o.created_at desc
limit 5;
