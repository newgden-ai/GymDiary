-- =========================================================
-- Этап 40: вход в установленное приложение (вне Telegram) через бота (T4).
-- Одноразовые коды входа: в базе только SHA-256 кода, срок 10 минут, используется один раз.
-- Доступ клиентов закрыт (RLS без политик) — работает только функция telegram-bot (service_role).
-- Повторный запуск безопасен.
-- =========================================================
create table if not exists login_codes (
  code_hash text primary key,
  telegram_id bigint,
  used boolean not null default false,
  created_at timestamptz not null default now()
);
alter table login_codes enable row level security;
create index if not exists login_codes_created on login_codes(created_at);
select count(*) as login_codes from login_codes;
