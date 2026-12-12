-- =========================================================
-- Этап 44: шаги с нескольких телефонов (update37).
-- По умолчанию шаги с разных телефонов СКЛАДЫВАЮТСЯ (телефоны носят по отдельности).
-- В приложении можно выбрать «Брать большее» — если оба телефона обычно с собой.
-- Плюс список телефонов с шагами за день. Данные пользователей не меняются. Повторный запуск безопасен. После stage39.
-- =========================================================
alter table step_tokens add column if not exists merge text not null default 'sum';
do $$ begin
  if not exists (select 1 from pg_constraint where conname = 'step_tokens_merge_chk') then
    alter table step_tokens add constraint step_tokens_merge_chk check (merge in ('sum', 'max'));
  end if;
end $$;

drop function if exists my_steps_token();
create function my_steps_token() returns table(created_at timestamptz, last_used_at timestamptz, merge text)
language sql stable security definer set search_path = public as $$
  select created_at, last_used_at, merge from step_tokens where user_id = auth.uid(); $$;

create or replace function set_steps_merge(p_merge text) returns void
language plpgsql security definer set search_path = public as $$
begin
  if auth.uid() is null then raise exception 'Нужен вход'; end if;
  if p_merge not in ('sum', 'max') then raise exception 'sum или max'; end if;
  update step_tokens set merge = p_merge where user_id = auth.uid();
end $$;

-- телефоны и их шаги за день (свои)
create or replace function my_step_devices(p_date date) returns table(device text, steps int, updated_at timestamptz)
language sql stable security definer set search_path = public as $$
  select device, steps, updated_at from step_devices where user_id = auth.uid() and date = p_date order by device; $$;

revoke all on function my_steps_token() from public, anon;
revoke all on function set_steps_merge(text) from public, anon;
revoke all on function my_step_devices(date) from public, anon;
grant execute on function my_steps_token() to authenticated;
grant execute on function set_steps_merge(text) to authenticated;
grant execute on function my_step_devices(date) to authenticated;

select count(*) as tokens, count(*) filter (where merge = 'sum') as sum_mode from step_tokens;
