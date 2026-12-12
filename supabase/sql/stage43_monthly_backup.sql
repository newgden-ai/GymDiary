-- =========================================================
-- Этап 43: ежемесячная резервная копия дневника в чат с ботом (update36).
-- 1 и 2 числа каждого месяца, раз в час, бот присылает каждому файл его дневника
-- (по 150 человек за запуск, каждому — один раз в месяц). Файл загружается обратно:
-- Профиль → Настройки → «Резервная копия» → «Загрузить из файла».
-- Нужен этап 25 (gd_call_bot и секрет в Vault). Данные пользователей не меняются. Повторный запуск безопасен.
-- =========================================================
create table if not exists backup_log (
  user_id uuid not null references auth.users(id) on delete cascade,
  month   text not null check (month ~ '^\d{4}-\d{2}$'),
  sent_at timestamptz not null default now(),
  primary key (user_id, month)
);
alter table backup_log enable row level security;   -- без правил: видит только сервер
revoke all on backup_log from anon, authenticated;

do $$
begin
  if exists (select 1 from cron.job where jobname = 'gd-backup-month') then perform cron.unschedule('gd-backup-month'); end if;
end $$;
-- время по UTC: 1–2 числа, каждый час в :23 (в Ташкенте — с 05:23 1-го числа)
select cron.schedule('gd-backup-month', '23 * 1,2 * *', $$select gd_call_bot('backup_month')$$);

select jobname, schedule from cron.job where jobname like 'gd-%' order by jobname;
