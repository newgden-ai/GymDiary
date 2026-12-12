-- =========================================================
-- Этап 36: вода (N1). Выпитая вода — это записи «Вода» (мл, 0 ккал) в food_log, новых таблиц нет.
-- Здесь: своя норма воды и выключатель напоминаний в profile_details, сохранение через set_food_norm,
-- напоминания бота 4 раза в день (10:00, 13:00, 16:00, 19:00 по Ташкенту, UTC+5).
-- Нужны этапы 25 (gd_call_bot и секрет cron_secret в Vault) и 29 (set_food_norm). Секретов файл не содержит.
-- Повторный запуск безопасен, данные пользователей не меняются.
-- =========================================================
alter table profile_details add column if not exists water_goal_ml int;
alter table profile_details add column if not exists water_remind boolean not null default true;

create or replace function set_food_norm(p_user uuid, p_patch jsonb) returns void
language plpgsql security definer set search_path = public as $$
declare d profile_details;
begin
  if auth.uid() is null or not can_edit_food(p_user) then raise exception 'Нет доступа к дневнику'; end if;
  if p_patch ? 'kcal_goal' and coalesce(p_patch->>'kcal_goal','') not in ('lose','keep','gain') then raise exception 'Неверная цель'; end if;
  if p_patch ? 'activity' and coalesce(p_patch->>'activity','') not in ('1.2','1.375','1.55','1.725','1.9') then raise exception 'Неверная активность'; end if;
  if p_patch ? 'protein_per_kg' and nullif(p_patch->>'protein_per_kg','') is not null and (p_patch->>'protein_per_kg')::numeric not between 0.5 and 4 then raise exception 'Белок: от 0,5 до 4 г/кг'; end if;
  if p_patch ? 'fat_per_kg' and nullif(p_patch->>'fat_per_kg','') is not null and (p_patch->>'fat_per_kg')::numeric not between 0.3 and 3 then raise exception 'Жиры: от 0,3 до 3 г/кг'; end if;
  if p_patch ? 'water_goal_ml' and nullif(p_patch->>'water_goal_ml','') is not null and (p_patch->>'water_goal_ml')::int not between 500 and 6000 then raise exception 'Вода: от 0,5 до 6 л'; end if;
  if p_patch ? 'water_remind' and p_user <> auth.uid() then raise exception 'Напоминания меняет только сам пользователь'; end if;
  insert into profile_details(user_id) values (p_user) on conflict (user_id) do nothing;
  update profile_details set
    kcal_goal      = case when p_patch ? 'kcal_goal'      then p_patch->>'kcal_goal' else kcal_goal end,
    activity       = case when p_patch ? 'activity'       then p_patch->>'activity' else activity end,
    kcal_target    = case when p_patch ? 'kcal_target'    then nullif(p_patch->>'kcal_target','')::int else kcal_target end,
    protein_per_kg = case when p_patch ? 'protein_per_kg' then nullif(p_patch->>'protein_per_kg','')::numeric else protein_per_kg end,
    fat_per_kg     = case when p_patch ? 'fat_per_kg'     then nullif(p_patch->>'fat_per_kg','')::numeric else fat_per_kg end,
    water_goal_ml  = case when p_patch ? 'water_goal_ml'  then nullif(p_patch->>'water_goal_ml','')::int else water_goal_ml end,
    water_remind   = case when p_patch ? 'water_remind'   then coalesce((p_patch->>'water_remind')::boolean, true) else water_remind end
  where user_id = p_user returning * into d;
  -- уведомление о новой норме питания — только если тренер менял калории/БЖУ (не воду)
  if p_user <> auth.uid() and (p_patch ?| array['kcal_goal','activity','kcal_target','protein_per_kg','fat_per_kg']) then
    insert into notifications(user_id, type, payload) values (p_user, 'food_norm', jsonb_build_object(
      'from', auth.uid(), 'goal', d.kcal_goal, 'activity', d.activity, 'target', d.kcal_target));
  end if;
end $$;
grant execute on function set_food_norm(uuid, jsonb) to authenticated;

-- напоминания о воде: 05,08,11,14 UTC = 10,13,16,19 по Ташкенту
do $$ begin
  if exists (select 1 from cron.job where jobname = 'gd-water') then perform cron.unschedule('gd-water'); end if;
end $$;
select cron.schedule('gd-water', '0 5,8,11,14 * * *', $$select gd_call_bot('water')$$);

select jobname, schedule from cron.job where jobname like 'gd-%' order by jobname;
