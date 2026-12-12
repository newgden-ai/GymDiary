-- =========================================================
-- Этап 41: фото прогресса (N5). Сами фото лежат в чате с ботом (Telegram), здесь — только ссылка (file_id).
-- Видит сам человек и его активный тренер; добавляет запись только функция бота; удалить из дневника может владелец
-- (сообщение в чате с ботом при этом остаётся). Нужен этап 33 (is_my_trainee_any). Повторный запуск безопасен.
-- =========================================================
create table if not exists progress_photos (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  date date not null default current_date,
  file_id text not null,
  message_id bigint,
  note text check (char_length(note) <= 200),
  created_at timestamptz not null default now()
);
create index if not exists progress_photos_user on progress_photos(user_id, date desc);
alter table progress_photos enable row level security;
drop policy if exists progress_photos_select on progress_photos;
create policy progress_photos_select on progress_photos for select to authenticated
  using (user_id = auth.uid() or is_my_trainee_any(user_id));
drop policy if exists progress_photos_delete on progress_photos;
create policy progress_photos_delete on progress_photos for delete to authenticated using (user_id = auth.uid());
select count(*) as progress_photos from progress_photos;
