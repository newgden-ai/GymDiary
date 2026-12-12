-- =========================================================
-- Этап 45 (update40): питание — режим «Сушка», цель веса с датой, напоминания о еде (обычный режим,
-- интервальное голодание, Рамадан); этажи по лестнице; недельная гонка шагов с друзьями.
-- Нужны этапы 4, 25 (gd_call_bot), 29/36 (set_food_norm), 33 (is_my_friend). Секретов файл не содержит.
-- Повторный запуск безопасен, данные пользователей не меняются.
-- =========================================================
alter table profile_details add column if not exists weight_goal_kg numeric;
alter table profile_details add column if not exists weight_goal_date date;
alter table profile_details add column if not exists meal_plan jsonb;
alter table daily_activity add column if not exists floors int;

create or replace function set_food_norm(p_user uuid, p_patch jsonb) returns void
language plpgsql security definer set search_path = public as $$
declare d profile_details;
begin
  if auth.uid() is null or not can_edit_food(p_user) then raise exception 'Нет доступа к дневнику'; end if;
  if p_patch ? 'kcal_goal' and coalesce(p_patch->>'kcal_goal','') not in ('lose','cut','keep','gain') then raise exception 'Неверная цель'; end if;
  if p_patch ? 'activity' and coalesce(p_patch->>'activity','') not in ('1.2','1.375','1.55','1.725','1.9') then raise exception 'Неверная активность'; end if;
  if p_patch ? 'protein_per_kg' and nullif(p_patch->>'protein_per_kg','') is not null and (p_patch->>'protein_per_kg')::numeric not between 0.5 and 4 then raise exception 'Белок: от 0,5 до 4 г/кг'; end if;
  if p_patch ? 'fat_per_kg' and nullif(p_patch->>'fat_per_kg','') is not null and (p_patch->>'fat_per_kg')::numeric not between 0.3 and 3 then raise exception 'Жиры: от 0,3 до 3 г/кг'; end if;
  if p_patch ? 'water_goal_ml' and nullif(p_patch->>'water_goal_ml','') is not null and (p_patch->>'water_goal_ml')::int not between 500 and 6000 then raise exception 'Вода: от 0,5 до 6 л'; end if;
  if p_patch ? 'water_remind' and p_user <> auth.uid() then raise exception 'Напоминания меняет только сам пользователь'; end if;
  if p_patch ? 'meal_plan' and p_user <> auth.uid() then raise exception 'Напоминания меняет только сам пользователь'; end if;
  if p_patch ? 'meal_plan' and p_patch->'meal_plan' is not null and jsonb_typeof(p_patch->'meal_plan') = 'object' and length((p_patch->'meal_plan')::text) > 1500 then raise exception 'Слишком длинные настройки'; end if;
  if p_patch ? 'weight_goal_kg' and nullif(p_patch->>'weight_goal_kg','') is not null and (p_patch->>'weight_goal_kg')::numeric not between 30 and 300 then raise exception 'Цель веса: от 30 до 300 кг'; end if;
  if p_patch ? 'weight_goal_date' and nullif(p_patch->>'weight_goal_date','') is not null and (p_patch->>'weight_goal_date')::date not between current_date and current_date + 1100 then raise exception 'Дата цели — от сегодня до 3 лет'; end if;
  insert into profile_details(user_id) values (p_user) on conflict (user_id) do nothing;
  update profile_details set
    kcal_goal      = case when p_patch ? 'kcal_goal'      then p_patch->>'kcal_goal' else kcal_goal end,
    activity       = case when p_patch ? 'activity'       then p_patch->>'activity' else activity end,
    kcal_target    = case when p_patch ? 'kcal_target'    then nullif(p_patch->>'kcal_target','')::int else kcal_target end,
    protein_per_kg = case when p_patch ? 'protein_per_kg' then nullif(p_patch->>'protein_per_kg','')::numeric else protein_per_kg end,
    fat_per_kg     = case when p_patch ? 'fat_per_kg'     then nullif(p_patch->>'fat_per_kg','')::numeric else fat_per_kg end,
    water_goal_ml  = case when p_patch ? 'water_goal_ml'  then nullif(p_patch->>'water_goal_ml','')::int else water_goal_ml end,
    water_remind   = case when p_patch ? 'water_remind'   then coalesce((p_patch->>'water_remind')::boolean, true) else water_remind end,
    weight_goal_kg   = case when p_patch ? 'weight_goal_kg'   then nullif(p_patch->>'weight_goal_kg','')::numeric else weight_goal_kg end,
    weight_goal_date = case when p_patch ? 'weight_goal_date' then nullif(p_patch->>'weight_goal_date','')::date else weight_goal_date end,
    meal_plan        = case when p_patch ? 'meal_plan' then (case when jsonb_typeof(p_patch->'meal_plan') = 'object' then p_patch->'meal_plan' else null end) else meal_plan end
  where user_id = p_user returning * into d;
  -- уведомление о новой норме питания — только если тренер менял калории/БЖУ (не воду)
  if p_user <> auth.uid() and (p_patch ?| array['kcal_goal','activity','kcal_target','protein_per_kg','fat_per_kg','weight_goal_kg','weight_goal_date']) then
    insert into notifications(user_id, type, payload) values (p_user, 'food_norm', jsonb_build_object(
      'from', auth.uid(), 'goal', d.kcal_goal, 'activity', d.activity, 'target', d.kcal_target));
  end if;
end $$;
grant execute on function set_food_norm(uuid, jsonb) to authenticated;

-- гонка шагов за неделю: я + принятые друзья (кто не скрыл шаги: profiles.coach.stepsHide)
create or replace function friends_steps_week(p_from date) returns table(user_id uuid, name text, steps bigint, me boolean)
language sql stable security definer set search_path = public as $$
  select p.id, p.name, coalesce((select sum(a.steps) from daily_activity a where a.user_id = p.id and a.date between p_from and p_from + 6), 0)::bigint, p.id = auth.uid()
  from profiles p
  where auth.uid() is not null and p_from between current_date - 400 and current_date + 1
    and (p.id = auth.uid() or (is_my_friend(p.id) and coalesce((p.coach->>'stepsHide')::boolean, false) = false))
  order by 3 desc
  limit 50;
$$;
revoke all on function friends_steps_week(date) from public, anon;
grant execute on function friends_steps_week(date) to authenticated;

-- напоминания о еде: каждые 15 минут бот смотрит, у кого сейчас время приёма пищи / сухура / ифтара
do $$ begin
  if exists (select 1 from cron.job where jobname = 'gd-meals') then perform cron.unschedule('gd-meals'); end if;
end $$;
select cron.schedule('gd-meals', '*/15 * * * *', $$select gd_call_bot('meals')$$);

-- проверка
select 'profile_details.meal_plan' as what, exists(select 1 from information_schema.columns where table_name='profile_details' and column_name='meal_plan') as ok
union all select 'daily_activity.floors', exists(select 1 from information_schema.columns where table_name='daily_activity' and column_name='floors')
union all select 'friends_steps_week', exists(select 1 from pg_proc where proname='friends_steps_week')
union all select 'cron gd-meals', exists(select 1 from cron.job where jobname='gd-meals');
