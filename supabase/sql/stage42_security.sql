-- =========================================================
-- Этап 42: защита базы (update34).
-- Ничего из данных пользователей не удаляется и не меняется. Повторный запуск безопасен.
-- Что делает:
--  1) ограничение частоты: перебор кодов подписки и кодов переноса аккаунта больше невозможен (10 попыток в час),
--     таблица rate_limits — общий счётчик для бота (вход, шаги, фото, отправки);
--  2) гостевой доступ (роль anon, без входа) закрыт ко всем таблицам и функциям — всё только после входа через Telegram;
--  3) служебные функции (перенос данных, вызов бота, счётчик) нельзя вызвать из приложения;
--  4) хранилище: сертификаты — закрытая папка (свои, админ, друзья — только подтверждённые и если владелец открыл данные),
--     ограничение размера и типа файлов (только картинки);
--  5) «Выйти на всех устройствах» (бот, команда /logout) и метка устройства при входе через бота;
--  6) в конце — таблица проверок: если в колонке status есть «ВНИМАНИЕ», пришлите результат.
-- Запускать после stage41.
-- =========================================================

-- ---------- 1. счётчик попыток ----------
create table if not exists rate_limits (
  key          text primary key,
  window_start timestamptz not null default now(),
  hits         int not null default 0
);
alter table rate_limits enable row level security;   -- без политик: только сервер

create or replace function gd_rate_hit(p_key text, p_max int, p_window_sec int) returns boolean
language plpgsql security definer set search_path = public as $$
declare n int;
begin
  insert into rate_limits as t(key, window_start, hits) values (left(p_key, 200), now(), 1)
  on conflict (key) do update set
    hits = case when t.window_start < now() - make_interval(secs => p_window_sec) then 1 else t.hits + 1 end,
    window_start = case when t.window_start < now() - make_interval(secs => p_window_sec) then now() else t.window_start end
  returning hits into n;
  if random() < 0.01 then delete from rate_limits where window_start < now() - interval '2 days'; end if;
  return n <= p_max;
end $$;

-- код подписки: не больше 10 попыток в час на человека (раньше короткий код можно было подобрать перебором)
create or replace function redeem_promo(p_code text) returns jsonb
language plpgsql security definer set search_path = public as $$
declare c promo_codes; s subscriptions; v_until timestamptz; v_plan text;
begin
  if auth.uid() is null then raise exception 'not authorized'; end if;
  if not gd_rate_hit('promo:' || auth.uid(), 10, 3600) then return jsonb_build_object('ok', false, 'error', 'too_many'); end if;
  select * into c from promo_codes where code = upper(trim(left(coalesce(p_code, ''), 40))) for update;
  if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
  if c.expires_at is not null and c.expires_at < now() then return jsonb_build_object('ok', false, 'error', 'expired'); end if;
  if c.uses >= c.max_uses then return jsonb_build_object('ok', false, 'error', 'used_up'); end if;
  if exists (select 1 from promo_redemptions where code = c.code and user_id = auth.uid()) then
    return jsonb_build_object('ok', false, 'error', 'already'); end if;
  select * into s from subscriptions where user_id = auth.uid();
  v_plan  := case when s.plan = 'trainer' and s.until > now() then 'trainer' else c.plan end;
  v_until := greatest(coalesce(s.until, now()), now()) + make_interval(days => c.days);
  insert into subscriptions(user_id, plan, until, source, updated_at) values (auth.uid(), v_plan, v_until, 'promo', now())
  on conflict (user_id) do update set plan = excluded.plan, until = excluded.until, source = 'promo', updated_at = now();
  insert into promo_redemptions(code, user_id) values (c.code, auth.uid());
  update promo_codes set uses = uses + 1 where code = c.code;
  return jsonb_build_object('ok', true, 'plan', v_plan, 'until', v_until);
end $$;

-- код переноса аккаунта: выпуск — до 10 в час; ввод — до 10 попыток в час (ошибка возвращается ответом, чтобы попытка засчиталась)
create or replace function create_transfer_code() returns text
language plpgsql security definer set search_path = public as $$
declare c text;
begin
  if auth.uid() is null then raise exception 'Нет входа'; end if;
  if not gd_rate_hit('tcode:' || auth.uid(), 10, 3600) then raise exception 'Слишком много попыток — попробуйте через час'; end if;
  delete from account_transfers where from_user = auth.uid() and used_at is null;
  c := upper(substr(replace(gen_random_uuid()::text, '-', ''), 1, 10));
  insert into account_transfers(code, from_user) values (c, auth.uid());
  return c;
end $$;

create or replace function claim_transfer_code(p_code text) returns jsonb
language plpgsql security definer set search_path = public as $$
declare t account_transfers; r jsonb;
begin
  if auth.uid() is null then raise exception 'Нет входа'; end if;
  if not gd_rate_hit('tclaim:' || auth.uid(), 10, 3600) then return jsonb_build_object('error', 'Слишком много попыток — попробуйте через час'); end if;
  select * into t from account_transfers where code = upper(trim(left(coalesce(p_code, ''), 40))) for update;
  if t.code is null or t.used_at is not null or t.expires_at < now() then return jsonb_build_object('error', 'Код не найден или устарел'); end if;
  if t.from_user = auth.uid() then return jsonb_build_object('error', 'Этот код нужно ввести в новом аккаунте, а не в том, где он создан'); end if;
  r := move_account_data(t.from_user, auth.uid());
  update account_transfers set used_by = auth.uid(), used_at = now() where code = t.code;
  return r;
end $$;

-- ---------- 5. выход на всех устройствах (вызывает только бот) ----------
create or replace function gd_signout_all(p_user uuid) returns int
language plpgsql security definer set search_path = public, auth as $$
declare n int := 0;
begin
  begin
    delete from auth.sessions where user_id = p_user; get diagnostics n = row_count;
  exception when others then return -1; end;   -- нет прав на схему auth — бот сообщит, что выйти не удалось
  begin delete from auth.refresh_tokens where user_id::text = p_user::text; exception when others then null; end;
  return n;
end $$;

alter table login_codes add column if not exists device text;

-- ---------- 2–3. права: гости (anon) — ничего; приложение (authenticated) — как раньше; служебное — только сервер ----------
do $$
declare f record;
begin
  for f in
    select p.oid::regprocedure as sig from pg_proc p
    where p.pronamespace = 'public'::regnamespace and p.prokind = 'f'
      and not exists (select 1 from pg_depend d where d.objid = p.oid and d.deptype = 'e')
  loop
    execute format('revoke execute on function %s from public, anon', f.sig);
    execute format('grant execute on function %s to authenticated, service_role', f.sig);
  end loop;
end $$;

do $$
declare s text;
begin
  foreach s in array array['move_account_data(uuid,uuid)', '_gd_drop_policies(text)', 'gd_call_bot(text)', 'gd_rate_hit(text,integer,integer)',
                           'gd_signout_all(uuid)', '_gd_ex(text,text,text)'] loop
    if to_regprocedure(s) is not null then
      execute format('revoke execute on function %s from public, anon, authenticated', s);
      execute format('grant execute on function %s to service_role', s);
    end if;
  end loop;
end $$;

revoke all on all tables in schema public from anon;
revoke all on all sequences in schema public from anon;
revoke truncate, references, trigger on all tables in schema public from authenticated;
alter default privileges in schema public revoke all on tables from anon;
alter default privileges in schema public revoke all on sequences from anon;
alter default privileges in schema public revoke execute on functions from public, anon;

-- ---------- 3б. размер записей: один человек не может «раздуть» базу гигантскими записями ----------
-- NOT VALID — существующие записи не проверяются и не меняются; ограничение действует на новые и изменённые.
do $$
declare c record;
begin
  for c in select * from (values
      ('workouts',  'blocks', 'workouts_blocks_size',  'octet_length(blocks::text) < 3000000'),
      ('templates', 'blocks', 'templates_blocks_size', 'octet_length(blocks::text) < 3000000'),
      ('profiles',  'coach',  'profiles_coach_size',   'octet_length(coach::text) < 400000'),
      ('profiles',  'name',   'profiles_name_len',     'char_length(name) <= 200')) v(t, col, cn, expr)
  loop
    if exists (select 1 from information_schema.columns where table_schema = 'public' and table_name = c.t and column_name = c.col)
       and not exists (select 1 from pg_constraint where conname = c.cn) then
      execute format('alter table %I add constraint %I check (%s) not valid', c.t, c.cn, c.expr);
    end if;
  end loop;
end $$;

-- ---------- 4. хранилище ----------
do $$
begin
  if to_regclass('storage.buckets') is null then return; end if;
  update storage.buckets set public = false, file_size_limit = 6291456,
         allowed_mime_types = array['image/jpeg','image/png','image/webp'] where id = 'certificates';
  update storage.buckets set file_size_limit = 3145728,
         allowed_mime_types = array['image/jpeg','image/png','image/webp'] where id = 'badges';
end $$;

do $$
declare p record;
begin
  if to_regclass('storage.objects') is null then return; end if;
  for p in select policyname from pg_policies where schemaname = 'storage' and tablename = 'objects'
             and (coalesce(qual, '') || coalesce(with_check, '')) like '%certificates%' loop
    execute format('drop policy %I on storage.objects', p.policyname);
  end loop;
  -- путь файла: <id владельца>/<id сертификата>.jpg
  create policy cert_read on storage.objects for select to authenticated using (
    bucket_id = 'certificates' and (
      (storage.foldername(name))[1] = auth.uid()::text or public.is_admin()
      or exists (select 1 from public.user_achievements a where a.certificate_image_url = storage.objects.name
                   and a.status = 'approved' and public.can_see_details(a.user_id))));
  create policy cert_insert on storage.objects for insert to authenticated
    with check (bucket_id = 'certificates' and (storage.foldername(name))[1] = auth.uid()::text);
  create policy cert_update on storage.objects for update to authenticated
    using (bucket_id = 'certificates' and (storage.foldername(name))[1] = auth.uid()::text)
    with check (bucket_id = 'certificates' and (storage.foldername(name))[1] = auth.uid()::text);
  create policy cert_delete on storage.objects for delete to authenticated
    using (bucket_id = 'certificates' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin()));
end $$;

-- ---------- 6. проверки ----------
with t as (
  select c.relname, c.relrowsecurity from pg_class c
  where c.relnamespace = 'public'::regnamespace and c.relkind in ('r','p')
), v as (
  select c.relname, coalesce(array_to_string(c.reloptions, ','), '') as opts from pg_class c
  where c.relnamespace = 'public'::regnamespace and c.relkind = 'v'
)
select 'Таблицы без защиты строк (RLS)' as check_name,
       case when count(*) filter (where not relrowsecurity) = 0 then 'OK' else 'ВНИМАНИЕ' end as status,
       coalesce(string_agg(relname, ', ') filter (where not relrowsecurity), '—') as details from t
union all
select 'Представления (view), которые обходят RLS',
       case when count(*) filter (where opts not like '%security_invoker=true%' and opts not like '%security_invoker=on%') = 0 then 'OK' else 'ВНИМАНИЕ' end,
       coalesce(string_agg(relname, ', ') filter (where opts not like '%security_invoker=true%' and opts not like '%security_invoker=on%'), '—') from v
union all
select 'Функции, доступные гостю без входа',
       case when count(*) = 0 then 'OK' else 'ВНИМАНИЕ' end, coalesce(string_agg(p.proname, ', '), '—')
from pg_proc p where p.pronamespace = 'public'::regnamespace and p.prokind = 'f' and has_function_privilege('anon', p.oid, 'execute')
  and not exists (select 1 from pg_depend d where d.objid = p.oid and d.deptype = 'e')
union all
select 'Таблицы, доступные гостю без входа',
       case when count(*) = 0 then 'OK' else 'ВНИМАНИЕ' end, coalesce(string_agg(c.relname, ', '), '—')
from pg_class c where c.relnamespace = 'public'::regnamespace and c.relkind in ('r','p','v')
  and (has_table_privilege('anon', c.oid, 'select') or has_table_privilege('anon', c.oid, 'insert')
       or has_table_privilege('anon', c.oid, 'update') or has_table_privilege('anon', c.oid, 'delete'))
union all
select 'Служебные функции закрыты от приложения',
       case when count(*) = 0 then 'OK' else 'ВНИМАНИЕ' end, coalesce(string_agg(p.proname, ', '), '—')
from pg_proc p where p.pronamespace = 'public'::regnamespace
  and p.proname in ('move_account_data','gd_call_bot','gd_rate_hit','gd_signout_all','_gd_drop_policies')
  and has_function_privilege('authenticated', p.oid, 'execute')
union all
select 'Таблицы без единого правила (доступ только у сервера)', 'инфо',
       coalesce(string_agg(t.relname, ', '), '—')
from t where t.relrowsecurity and not exists (select 1 from pg_policies pp where pp.schemaname = 'public' and pp.tablename = t.relname);
