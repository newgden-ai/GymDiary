-- =========================================================
-- Этап 39: шаги с телефона автоматически (N7).
-- iPhone: «Команды» раз в день отправляют шаги из «Здоровья» в функцию telegram-bot (action "steps")
-- с личным ключом. Ключ хранится только в виде хэша SHA-256; показать его можно один раз — при создании.
-- Несколько телефонов: по каждому устройству хранится своё число, в дневник идёт МАКСИМУМ (не сумма —
-- иначе шаги задвоятся, если оба телефона были с вами).
-- Повторный запуск безопасен, данные пользователей не меняются.
-- =========================================================
create table if not exists step_tokens (
  user_id uuid primary key references profiles(id) on delete cascade,
  token_hash text not null unique,
  created_at timestamptz not null default now(),
  last_used_at timestamptz
);
create table if not exists step_devices (
  user_id uuid not null references profiles(id) on delete cascade,
  date date not null,
  device text not null default 'phone',
  steps int not null check (steps between 0 and 200000),
  updated_at timestamptz not null default now(),
  primary key (user_id, date, device)
);
-- доступ клиентов закрыт: читает и пишет только функция бота (service_role) и функции ниже
alter table step_tokens enable row level security;
alter table step_devices enable row level security;

-- новый ключ (старый перестаёт работать); возвращается один раз
create or replace function new_steps_token() returns text
language plpgsql security definer set search_path = public as $$
declare t text;
begin
  if auth.uid() is null then raise exception 'Нужен вход'; end if;
  t := replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', '');
  insert into step_tokens(user_id, token_hash) values (auth.uid(), encode(sha256(convert_to(t, 'UTF8')), 'hex'))
  on conflict (user_id) do update set token_hash = excluded.token_hash, created_at = now(), last_used_at = null;
  return t;
end $$;
create or replace function revoke_steps_token() returns void
language sql security definer set search_path = public as $$ delete from step_tokens where user_id = auth.uid(); $$;
create or replace function my_steps_token() returns table(created_at timestamptz, last_used_at timestamptz)
language sql stable security definer set search_path = public as $$ select created_at, last_used_at from step_tokens where user_id = auth.uid(); $$;
revoke all on function new_steps_token() from public, anon;
revoke all on function revoke_steps_token() from public, anon;
revoke all on function my_steps_token() from public, anon;
grant execute on function new_steps_token() to authenticated;
grant execute on function revoke_steps_token() to authenticated;
grant execute on function my_steps_token() to authenticated;

select count(*) as step_tokens from step_tokens;
