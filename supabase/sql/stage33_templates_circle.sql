-- =========================================================
-- Этап 33: шаблоны друзей и подопечных.
-- Тренер видит шаблоны своих подопечных, друзья — шаблоны друг друга (только просмотр;
-- изменять и удалять может по-прежнему только владелец или админ).
-- Политики в Postgres складываются через ИЛИ, поэтому прежние правила не меняются.
-- Повторный запуск безопасен.
-- =========================================================

-- друг: заявка принята в любую сторону
create or replace function is_my_friend(p_other uuid) returns boolean
language sql stable security definer set search_path = public as $$
  select exists(
    select 1 from friendships f
    where f.status = 'accepted'
      and ((f.requester_id = auth.uid() and f.addressee_id = p_other)
        or (f.addressee_id = auth.uid() and f.requester_id = p_other))
  );
$$;
grant execute on function is_my_friend(uuid) to authenticated;

-- подопечный (активная связь тренер → ученик); is_my_trainee из этапа 32 проверяет status,
-- здесь дополнительно учитываем старые связи, у которых есть только флаг active
create or replace function is_my_trainee_any(p_trainee uuid) returns boolean
language sql stable security definer set search_path = public as $$
  select exists(
    select 1 from trainer_links tl
    where tl.trainer_id = auth.uid() and tl.trainee_id = p_trainee
      and tl.active is not false
      and coalesce(tl.status, 'accepted') = 'accepted'
  );
$$;
grant execute on function is_my_trainee_any(uuid) to authenticated;

drop policy if exists templates_select_circle on templates;
create policy templates_select_circle on templates for select
  using (owner_id is not null and (is_my_trainee_any(owner_id) or is_my_friend(owner_id)));
