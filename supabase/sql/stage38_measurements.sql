-- =========================================================
-- Этап 38: замеры тела (N4). Обхваты в см, одна запись на дату.
-- Видят: сам человек, его активный тренер (принятая связь) и администратор. Пишет только сам человек.
-- Нужен этап 33 (функция is_my_trainee_any). Повторный запуск безопасен.
-- =========================================================
create table if not exists body_measurements (
  id         uuid primary key default gen_random_uuid(),
  user_id    uuid not null default auth.uid() references auth.users(id) on delete cascade,
  date       date not null,
  chest numeric check (chest between 5 and 300),
  waist numeric check (waist between 5 and 300),
  hips  numeric check (hips  between 5 and 300),
  glutes numeric check (glutes between 5 and 300),
  arm   numeric check (arm   between 5 and 300),
  thigh numeric check (thigh between 5 and 300),
  calf  numeric check (calf  between 5 and 300),
  extra_name text check (char_length(extra_name) <= 30),
  extra numeric check (extra between 5 and 300),
  created_at timestamptz not null default now(),
  unique (user_id, date)
);
alter table body_measurements enable row level security;

drop policy if exists body_measurements_select on body_measurements;
create policy body_measurements_select on body_measurements for select to authenticated
  using (user_id = auth.uid() or is_admin() or is_my_trainee_any(user_id));
drop policy if exists body_measurements_write on body_measurements;
create policy body_measurements_write on body_measurements for all to authenticated
  using (user_id = auth.uid()) with check (user_id = auth.uid());

select count(*) as measurements from body_measurements;
