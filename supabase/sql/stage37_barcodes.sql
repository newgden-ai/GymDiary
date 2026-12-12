-- =========================================================
-- Этап 37: штрихкоды продуктов (N3).
-- Сначала приложение ищет код здесь, потом в открытой базе Open Food Facts (запрос идёт прямо с телефона).
-- Если нигде нет — пользователь вводит КБЖУ с упаковки, запись сохраняется сюда:
-- видна ему сразу, остальным — после проверки администратором (verified = true).
-- Повторный запуск безопасен, существующие данные не меняются.
-- =========================================================
create table if not exists food_barcodes (
  barcode    text primary key check (barcode ~ '^[0-9]{6,14}$'),
  name       text not null check (char_length(name) between 1 and 120),
  unit       text not null default 'g' check (unit in ('g','ml')),
  kcal       numeric not null check (kcal between 0 and 950),
  protein    numeric not null default 0 check (protein between 0 and 100),
  fat        numeric not null default 0 check (fat between 0 and 100),
  carbs      numeric not null default 0 check (carbs between 0 and 100),
  verified   boolean not null default false,
  created_by uuid default auth.uid() references auth.users(id) on delete set null,
  created_at timestamptz not null default now()
);
alter table food_barcodes enable row level security;

drop policy if exists food_barcodes_read on food_barcodes;
create policy food_barcodes_read on food_barcodes for select to authenticated
  using (verified or created_by = auth.uid() or is_admin());

-- добавлять может любой вошедший, только от своего имени и только непроверенным
drop policy if exists food_barcodes_insert on food_barcodes;
create policy food_barcodes_insert on food_barcodes for insert to authenticated
  with check (created_by = auth.uid() and verified = false);

-- свою непроверенную запись можно исправить; проверять и удалять — только администратор
drop policy if exists food_barcodes_update_own on food_barcodes;
create policy food_barcodes_update_own on food_barcodes for update to authenticated
  using (created_by = auth.uid() and not verified) with check (created_by = auth.uid() and not verified);
drop policy if exists food_barcodes_admin on food_barcodes;
create policy food_barcodes_admin on food_barcodes for all to authenticated
  using (is_admin()) with check (is_admin());

-- проверить чужие записи (администратор): select * from food_barcodes where not verified order by created_at;
-- одобрить: update food_barcodes set verified = true where barcode = '…';
select count(*) as barcodes from food_barcodes;
