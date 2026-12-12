-- =========================================================
-- Этап 34: расширенная база упражнений (158 общих) + другие названия (псевдонимы) и оборудование.
-- БЕЗОПАСНО ДЛЯ ДАННЫХ: ничего не удаляется и не переименовывается.
--  * существующие общие упражнения (owner_id is null) остаются с теми же id и названиями — тренировки пользователей не затрагиваются;
--    им только дописываются другие названия, оборудование и (если было пусто) вторичные группы и признак «свой вес»;
--  * свои упражнения пользователей (owner_id не null) не трогаются вообще;
--  * недостающие упражнения добавляются.
-- Повторный запуск безопасен.
-- =========================================================
alter table exercises add column if not exists aliases text[] not null default '{}';
alter table exercises add column if not exists equipment text;

create or replace function _lw_ex(p_name text, p_group text, p_sec text[], p_type text, p_equip text, p_aliases text[], p_bw boolean)
returns void language plpgsql as $$
declare v uuid;
begin
  select id into v from exercises where owner_id is null and lower(name) = lower(p_name) limit 1;
  if v is null then
    insert into exercises(owner_id, name, main_group, secondary_groups, type, aliases, equipment, bodyweight)
    values (null, p_name, p_group, p_sec, p_type, p_aliases, p_equip, p_bw);
  else
    update exercises set
      aliases = (select coalesce(array_agg(distinct a), '{}') from unnest(coalesce(aliases,'{}') || p_aliases) a),
      equipment = coalesce(equipment, p_equip),
      secondary_groups = case when coalesce(array_length(secondary_groups,1),0) = 0 then p_sec else secondary_groups end,
      bodyweight = coalesce(bodyweight, p_bw)
    where id = v;
  end if;
end $$;

do $$ begin
  perform _lw_ex('Жим лёжа','chest',array['triceps','shoulders']::text[],'strength','штанга',array['Жим штанги лёжа','Жим лежа','Жим на горизонтальной скамье','Bench press','Жимовая']::text[],false);
  perform _lw_ex('Жим гантелей лёжа','chest',array['triceps','shoulders']::text[],'strength','гантели',array['Жим гантелей на горизонтальной скамье','Dumbbell press']::text[],false);
  perform _lw_ex('Жим гантелей на наклонной','chest',array['shoulders','triceps']::text[],'strength','гантели',array['Жим гантелей под углом','Жим гантелей на наклонной скамье вверх','Incline dumbbell press']::text[],false);
  perform _lw_ex('Жим штанги на наклонной','chest',array['shoulders','triceps']::text[],'strength','штанга',array['Жим под углом','Жим на наклонной скамье','Incline bench press','Наклонный жим']::text[],false);
  perform _lw_ex('Жим штанги на скамье с обратным наклоном','chest',array['triceps']::text[],'strength','штанга',array['Жим головой вниз','Decline press','Жим на скамье вниз головой']::text[],false);
  perform _lw_ex('Жим в тренажёре на грудь','chest',array['triceps','shoulders']::text[],'strength','тренажёр',array['Жим от груди сидя','Хаммер на грудь','Chest press','Жим в Хаммере']::text[],false);
  perform _lw_ex('Жим в Смите лёжа','chest',array['triceps','shoulders']::text[],'strength','Смит',array['Жим в машине Смита','Жим в Смите']::text[],false);
  perform _lw_ex('Разведение гантелей','chest','{}'::text[],'strength','гантели',array['Разводка гантелей','Разводка лёжа','Флай','Dumbbell fly','Бабочка с гантелями']::text[],false);
  perform _lw_ex('Бабочка (Пек-дек)','chest',array['shoulders']::text[],'strength','тренажёр',array['Сведение рук в тренажёре','Пек дек','Бабочка','Pec deck','Сведения в бабочке']::text[],false);
  perform _lw_ex('Сведение в кроссовере','chest',array['shoulders']::text[],'strength','блок',array['Кроссовер','Сведение рук в кроссовере','Cable crossover','Сведения на блоках']::text[],false);
  perform _lw_ex('Пуловер с гантелью','chest',array['back','triceps']::text[],'strength','гантели',array['Пуловер','Pullover']::text[],false);
  perform _lw_ex('Отжимания на брусьях','chest',array['triceps','shoulders']::text[],'strength','брусья',array['Брусья','Dips','Отжимания на брусьях на грудь']::text[],true);
  perform _lw_ex('Отжимания','chest',array['triceps','shoulders']::text[],'functional','свой вес',array['Отжимания от пола','Push-ups','Упор лёжа']::text[],true);
  perform _lw_ex('Отжимания с колен','chest',array['triceps']::text[],'functional','свой вес',array['Отжимания на коленях','Женские отжимания']::text[],true);
  perform _lw_ex('Отжимания от стены','chest',array['triceps']::text[],'functional','свой вес',array['Отжимания стоя у стены']::text[],true);
  perform _lw_ex('Отжимания с ногами на возвышении','chest',array['shoulders','triceps']::text[],'functional','свой вес',array['Отжимания ноги на скамье','Decline push-ups']::text[],true);
  perform _lw_ex('Становая тяга','back',array['hamstrings','glutes','forearms']::text[],'strength','штанга',array['Становая','Становая классическая','Deadlift','Тяга с пола']::text[],false);
  perform _lw_ex('Тяга штанги в наклоне','back',array['biceps','shoulders']::text[],'strength','штанга',array['Тяга в наклоне','Тяга штанги к поясу','Barbell row','Тяга к животу']::text[],false);
  perform _lw_ex('Тяга гантели в наклоне','back',array['biceps','shoulders']::text[],'strength','гантели',array['Тяга гантели одной рукой','Тяга гантели к поясу с упором','One arm row']::text[],false);
  perform _lw_ex('Тяга гантелей к поясу','back',array['biceps']::text[],'strength','гантели',array['Тяга двух гантелей в наклоне']::text[],false);
  perform _lw_ex('Тяга верхнего блока','back',array['biceps']::text[],'strength','блок',array['Тяга в верхнем блоке','Верхний блок','Тяга верхнего блока к груди','Вертикальная тяга','Lat pulldown','Тяга сверху','Тяга за голову','Тяга за спину','Тяга верхнего блока за голову']::text[],false);
  perform _lw_ex('Тяга верхнего блока узким хватом','back',array['biceps']::text[],'strength','блок',array['Тяга узкой рукоятью','Тяга верхнего блока параллельным хватом','Тяга треугольником сверху']::text[],false);
  perform _lw_ex('Тяга нижнего блока','back',array['biceps']::text[],'strength','блок',array['Горизонтальная тяга','Тяга горизонтального блока','Тяга сидя','Нижний блок','Seated cable row','Тяга к поясу в блоке']::text[],false);
  perform _lw_ex('Тяга Т-грифа','back',array['biceps']::text[],'strength','штанга',array['Т-тяга','Тяга Т-штанги','T-bar row']::text[],false);
  perform _lw_ex('Тяга в тренажёре Хаммер','back',array['biceps']::text[],'strength','тренажёр',array['Хаммер на спину','Рычажная тяга','Тяга в рычажном тренажёре']::text[],false);
  perform _lw_ex('Пуловер на верхнем блоке','back',array['triceps']::text[],'strength','блок',array['Пуловер в кроссовере','Straight arm pulldown','Протяжка прямыми руками']::text[],false);
  perform _lw_ex('Подтягивания','back',array['biceps','forearms']::text[],'strength','турник',array['Подтягивания на турнике','Подтягивания широким хватом','Pull-ups']::text[],true);
  perform _lw_ex('Подтягивания обратным хватом','back',array['biceps']::text[],'strength','турник',array['Подтягивания узким обратным','Chin-ups']::text[],true);
  perform _lw_ex('Подтягивания в гравитроне','back',array['biceps']::text[],'strength','тренажёр',array['Гравитрон','Подтягивания с помощью','Assisted pull-ups']::text[],true);
  perform _lw_ex('Негативные подтягивания','back',array['biceps']::text[],'strength','турник',array['Негативы на турнике']::text[],true);
  perform _lw_ex('Подтягивания на одной руке','back',array['biceps','forearms']::text[],'strength','турник','{}'::text[],true);
  perform _lw_ex('Австралийские подтягивания','back',array['biceps']::text[],'functional','перекладина',array['Горизонтальные подтягивания','Inverted row','Подтягивания в наклоне']::text[],true);
  perform _lw_ex('Гиперэкстензия','back',array['glutes','hamstrings']::text[],'strength','тренажёр',array['Гипер','Гиперэкстензия на тренажёре','Разгибание спины','Back extension']::text[],true);
  perform _lw_ex('Шраги','back',array['forearms']::text[],'strength','гантели/штанга',array['Шраги со штангой','Шраги с гантелями','Пожимания плечами','Shrugs']::text[],false);
  perform _lw_ex('Подъём переворотом','back',array['abs','biceps']::text[],'strength','турник','{}'::text[],true);
  perform _lw_ex('Выход силой на две руки','back',array['triceps','chest']::text[],'strength','турник',array['Выход силой','Muscle-up']::text[],true);
  perform _lw_ex('Выход силой на одну руку','back',array['triceps']::text[],'strength','турник','{}'::text[],true);
  perform _lw_ex('Передний вис','back',array['abs']::text[],'functional','турник',array['Front lever']::text[],true);
  perform _lw_ex('Тяга штанги в наклоне обратным хватом','back',array['biceps']::text[],'strength','штанга',array['Тяга Ятса','Тяга обратным хватом']::text[],false);
  perform _lw_ex('Жим штанги стоя','shoulders',array['triceps']::text[],'strength','штанга',array['Армейский жим','Жим над головой','Overhead press','Военный жим','Жим стоя']::text[],false);
  perform _lw_ex('Жим гантелей сидя','shoulders',array['triceps']::text[],'strength','гантели',array['Жим гантелей вверх','Жим гантелей над головой','Шоулдер пресс с гантелями']::text[],false);
  perform _lw_ex('Жим Арнольда','shoulders',array['triceps']::text[],'strength','гантели',array['Арнольд','Arnold press']::text[],false);
  perform _lw_ex('Жим в тренажёре на плечи','shoulders',array['triceps']::text[],'strength','тренажёр',array['Жим вверх в тренажёре','Shoulder press']::text[],false);
  perform _lw_ex('Жим штанги из-за головы','shoulders',array['triceps']::text[],'strength','штанга',array['Жим из-за головы']::text[],false);
  perform _lw_ex('Махи гантелями в стороны','shoulders','{}'::text[],'strength','гантели',array['Махи в стороны','Разведение гантелей в стороны','Lateral raise','Махи на средние дельты']::text[],false);
  perform _lw_ex('Махи в стороны в кроссовере','shoulders','{}'::text[],'strength','блок',array['Отведение руки в блоке','Махи на нижнем блоке']::text[],false);
  perform _lw_ex('Подъём гантелей перед собой','shoulders','{}'::text[],'strength','гантели',array['Махи перед собой','Фронтальные подъёмы','Front raise']::text[],false);
  perform _lw_ex('Махи в наклоне','shoulders',array['back']::text[],'strength','гантели',array['Разведение в наклоне','Махи на заднюю дельту','Rear delt fly']::text[],false);
  perform _lw_ex('Обратная бабочка','shoulders',array['back']::text[],'strength','тренажёр',array['Задняя дельта в тренажёре','Reverse pec deck','Разведение в бабочке назад']::text[],false);
  perform _lw_ex('Тяга каната к лицу','shoulders',array['back']::text[],'strength','блок',array['Face pull','Фейс пулл','Тяга к лицу']::text[],false);
  perform _lw_ex('Тяга штанги к подбородку','shoulders',array['back']::text[],'strength','штанга',array['Протяжка','Upright row','Тяга к подбородку']::text[],false);
  perform _lw_ex('Отжимания в стойке на руках','shoulders',array['triceps']::text[],'strength','свой вес',array['Handstand push-ups','Отжимания вниз головой']::text[],true);
  perform _lw_ex('Стойка на руках','shoulders',array['abs']::text[],'functional','свой вес',array['Handstand']::text[],true);
  perform _lw_ex('Планш','shoulders',array['abs','chest']::text[],'functional','свой вес',array['Planche']::text[],true);
  perform _lw_ex('Задний вис','shoulders',array['back']::text[],'functional','турник',array['Back lever']::text[],true);
  perform _lw_ex('Подъём штанги на бицепс','biceps',array['forearms']::text[],'strength','штанга',array['Сгибания со штангой','Бицепс со штангой','Barbell curl','Подъём штанги стоя']::text[],false);
  perform _lw_ex('Подъём EZ-штанги на бицепс','biceps',array['forearms']::text[],'strength','EZ-гриф',array['Бицепс с изогнутым грифом','EZ curl','Подъём кривой штанги']::text[],false);
  perform _lw_ex('Подъём гантелей на бицепс','biceps',array['forearms']::text[],'strength','гантели',array['Сгибания с гантелями','Бицепс с гантелями','Dumbbell curl','Попеременные подъёмы']::text[],false);
  perform _lw_ex('Молотки','biceps',array['forearms']::text[],'strength','гантели',array['Молот','Хаммер с гантелями','Hammer curl','Молотковые сгибания']::text[],false);
  perform _lw_ex('Концентрированный подъём','biceps','{}'::text[],'strength','гантели',array['Концентрированные сгибания','Concentration curl']::text[],false);
  perform _lw_ex('Скамья Скотта','biceps','{}'::text[],'strength','штанга/тренажёр',array['Сгибания на скамье Скотта','Preacher curl','Бицепс на парте']::text[],false);
  perform _lw_ex('Сгибания на бицепс в блоке','biceps','{}'::text[],'strength','блок',array['Бицепс на нижнем блоке','Cable curl']::text[],false);
  perform _lw_ex('Сгибания на наклонной скамье','biceps','{}'::text[],'strength','гантели',array['Бицепс сидя на наклонной','Incline curl']::text[],false);
  perform _lw_ex('Жим узким хватом','triceps',array['chest']::text[],'strength','штанга',array['Жим лёжа узким хватом','Close grip bench']::text[],false);
  perform _lw_ex('Французский жим','triceps','{}'::text[],'strength','штанга/EZ-гриф',array['Французский жим лёжа','Skull crushers','Французский']::text[],false);
  perform _lw_ex('Разгибание на трицепс блок','triceps','{}'::text[],'strength','блок',array['Разгибания на блоке','Трицепс на блоке','Pushdown','Разгибание рук на верхнем блоке','Трицепс с канатом']::text[],false);
  perform _lw_ex('Разгибание из-за головы','triceps','{}'::text[],'strength','гантель/блок',array['Французский жим сидя','Разгибание гантели из-за головы','Overhead extension']::text[],false);
  perform _lw_ex('Разгибание руки в наклоне','triceps','{}'::text[],'strength','гантели',array['Kickback','Кикбэк','Отведение гантели назад']::text[],false);
  perform _lw_ex('Обратные отжимания от скамьи','triceps',array['chest','shoulders']::text[],'functional','скамья',array['Отжимания от скамьи','Bench dips','Обратные отжимания']::text[],true);
  perform _lw_ex('Отжимания на брусьях на трицепс','triceps',array['chest']::text[],'strength','брусья',array['Брусья на трицепс','Брусья вертикально']::text[],true);
  perform _lw_ex('Отжимания узким хватом','triceps',array['chest']::text[],'functional','свой вес',array['Алмазные отжимания','Diamond push-ups']::text[],true);
  perform _lw_ex('Сгибания запястий','forearms','{}'::text[],'strength','штанга/гантели',array['Сгибание кистей','Wrist curl']::text[],false);
  perform _lw_ex('Разгибания запястий','forearms','{}'::text[],'strength','штанга/гантели',array['Обратные сгибания кистей','Reverse wrist curl']::text[],false);
  perform _lw_ex('Прогулка фермера','forearms',array['back','abs']::text[],'functional','гантели/гири',array['Фермерская прогулка','Farmer walk','Ходьба с гантелями']::text[],false);
  perform _lw_ex('Вис на турнике','forearms',array['back']::text[],'functional','турник',array['Вис','Dead hang']::text[],true);
  perform _lw_ex('Присед со штангой','quads',array['glutes','hamstrings']::text[],'strength','штанга',array['Приседания со штангой','Присед','Приседания','Squat','Присед на плечах']::text[],false);
  perform _lw_ex('Фронтальный присед','quads',array['glutes','abs']::text[],'strength','штанга',array['Приседания со штангой на груди','Front squat']::text[],false);
  perform _lw_ex('Присед в Смите','quads',array['glutes']::text[],'strength','Смит',array['Приседания в машине Смита']::text[],false);
  perform _lw_ex('Гакк-присед','quads',array['glutes']::text[],'strength','тренажёр',array['Гакк','Хакк-машина','Hack squat','Гак приседания']::text[],false);
  perform _lw_ex('Жим ногами','quads',array['glutes','hamstrings']::text[],'strength','тренажёр',array['Жим платформы ногами','Leg press','Жим ногами лёжа']::text[],false);
  perform _lw_ex('Разгибание ног','quads','{}'::text[],'strength','тренажёр',array['Разгибания ног сидя','Leg extension','Разгибание голени']::text[],false);
  perform _lw_ex('Выпады','quads',array['glutes','hamstrings']::text[],'strength','гантели/штанга',array['Выпады с гантелями','Выпады вперёд','Lunges','Шагающие выпады']::text[],false);
  perform _lw_ex('Болгарские выпады','quads',array['glutes']::text[],'strength','гантели',array['Болгарский сплит-присед','Болгарские приседания','Bulgarian split squat','Выпады с ногой на скамье']::text[],false);
  perform _lw_ex('Зашагивания на платформу','quads',array['glutes']::text[],'strength','гантели',array['Зашагивания на скамью','Step-up','Степ-ап']::text[],false);
  perform _lw_ex('Гоблет-присед','quads',array['glutes']::text[],'strength','гантель/гиря',array['Присед с гантелью у груди','Goblet squat','Кубковый присед']::text[],false);
  perform _lw_ex('Приседания (свой вес)','quads',array['glutes']::text[],'functional','свой вес',array['Приседания без веса','Air squat','Воздушные приседания']::text[],true);
  perform _lw_ex('Пистолетик','quads',array['glutes']::text[],'strength','свой вес',array['Пистолет','Приседания на одной ноге','Pistol squat']::text[],true);
  perform _lw_ex('Выпрыгивания','quads',array['glutes','calves']::text[],'functional','свой вес',array['Прыжки из приседа','Jump squat']::text[],true);
  perform _lw_ex('Сисси-присед','quads','{}'::text[],'strength','свой вес',array['Sissy squat']::text[],true);
  perform _lw_ex('Румынская тяга','hamstrings',array['glutes','back']::text[],'strength','штанга/гантели',array['РДЛ','Romanian deadlift','Мёртвая тяга на прямых','Тяга на прямых ногах']::text[],false);
  perform _lw_ex('Сгибание ног','hamstrings','{}'::text[],'strength','тренажёр',array['Сгибания ног лёжа','Leg curl','Бицепс бедра в тренажёре']::text[],false);
  perform _lw_ex('Сгибание ног сидя','hamstrings','{}'::text[],'strength','тренажёр',array['Seated leg curl']::text[],false);
  perform _lw_ex('Доброе утро','hamstrings',array['back','glutes']::text[],'strength','штанга',array['Good morning','Наклоны со штангой']::text[],false);
  perform _lw_ex('Скандинавские сгибания','hamstrings','{}'::text[],'strength','свой вес',array['Nordic curl','Нордические сгибания']::text[],true);
  perform _lw_ex('Становая тяга сумо','hamstrings',array['glutes','quads','back']::text[],'strength','штанга',array['Сумо','Sumo deadlift','Становая сумо']::text[],false);
  perform _lw_ex('Ягодичный мостик','glutes',array['hamstrings']::text[],'strength','штанга/свой вес',array['Мостик','Glute bridge','Мост на ягодицы']::text[],false);
  perform _lw_ex('Хип-траст','glutes',array['hamstrings']::text[],'strength','штанга',array['Ягодичный мост со штангой','Hip thrust','Хип траст','Тяга бедром']::text[],false);
  perform _lw_ex('Отведение ноги в кроссовере','glutes','{}'::text[],'strength','блок',array['Отведение ноги назад','Махи ногой в блоке','Kickback в кроссовере']::text[],false);
  perform _lw_ex('Отведение ног в тренажёре','glutes','{}'::text[],'strength','тренажёр',array['Разведение ног сидя','Абдуктор','Abduction','Разведение ног в тренажёре']::text[],false);
  perform _lw_ex('Сведение ног в тренажёре','glutes',array['quads']::text[],'strength','тренажёр',array['Сведение ног сидя','Аддуктор','Adduction','Внутренняя поверхность бедра']::text[],false);
  perform _lw_ex('Махи ногой назад','glutes',array['hamstrings']::text[],'functional','свой вес/резина',array['Махи ногой стоя на четвереньках','Donkey kicks','Ослиные махи']::text[],true);
  perform _lw_ex('Отведение ноги в сторону лёжа','glutes','{}'::text[],'functional','свой вес/резина',array['Махи ногой в сторону','Fire hydrant']::text[],true);
  perform _lw_ex('Кикбек в тренажёре для ягодиц','glutes',array['hamstrings']::text[],'strength','тренажёр',array['Глют машина','Glute machine']::text[],false);
  perform _lw_ex('Махи гирей','glutes',array['hamstrings','back','shoulders']::text[],'functional','гиря',array['Свинг гирей','Kettlebell swing','Махи гири']::text[],false);
  perform _lw_ex('Икры стоя','calves','{}'::text[],'strength','тренажёр/свой вес',array['Подъём на носки стоя','Подъёмы на носки','Calf raise','Икроножные стоя']::text[],false);
  perform _lw_ex('Икры сидя','calves','{}'::text[],'strength','тренажёр',array['Подъём на носки сидя','Seated calf raise']::text[],false);
  perform _lw_ex('Икры в тренажёре для жима ногами','calves','{}'::text[],'strength','тренажёр',array['Подъём на носки в жиме ногами']::text[],false);
  perform _lw_ex('Скакалка','calves',array['other']::text[],'functional','скакалка',array['Прыжки через скакалку']::text[],true);
  perform _lw_ex('Скручивания','abs','{}'::text[],'strength','свой вес',array['Скручивания лёжа','Crunches','Пресс','Подъём корпуса']::text[],true);
  perform _lw_ex('Подъём ног в висе','abs',array['forearms']::text[],'strength','турник',array['Подъём ног на турнике','Hanging leg raise','Подъём коленей в висе']::text[],true);
  perform _lw_ex('Подъём ног лёжа','abs','{}'::text[],'strength','свой вес',array['Подъём ног на полу','Lying leg raise']::text[],true);
  perform _lw_ex('Подъём ног в упоре на локтях','abs','{}'::text[],'strength','тренажёр',array['Капитанское кресло','Подъём коленей в упоре']::text[],true);
  perform _lw_ex('Скручивания на блоке','abs','{}'::text[],'strength','блок',array['Молитва','Cable crunch','Скручивания стоя на коленях']::text[],false);
  perform _lw_ex('Обратные скручивания','abs','{}'::text[],'strength','свой вес',array['Reverse crunch']::text[],true);
  perform _lw_ex('Велосипед на пресс','abs','{}'::text[],'functional','свой вес',array['Скручивания велосипед','Bicycle crunch']::text[],true);
  perform _lw_ex('Русские скручивания','abs','{}'::text[],'functional','свой вес/диск',array['Russian twist','Повороты корпуса сидя']::text[],true);
  perform _lw_ex('Ролик для пресса','abs',array['shoulders']::text[],'strength','ролик',array['Колесо для пресса','Ab wheel','Раскатка']::text[],true);
  perform _lw_ex('Планка','abs',array['shoulders']::text[],'functional','свой вес',array['Планка на локтях','Plank']::text[],true);
  perform _lw_ex('Боковая планка','abs','{}'::text[],'functional','свой вес',array['Side plank']::text[],true);
  perform _lw_ex('Уголок','abs',array['quads']::text[],'functional','свой вес',array['L-sit','Уголок на брусьях']::text[],true);
  perform _lw_ex('Флажок','abs',array['shoulders','back']::text[],'functional','шведская стенка',array['Human flag','Человек-флаг']::text[],true);
  perform _lw_ex('Скалолаз','abs',array['shoulders','quads']::text[],'functional','свой вес',array['Альпинист','Mountain climbers']::text[],true);
  perform _lw_ex('Вакуум','abs','{}'::text[],'functional','свой вес',array['Вакуум живота','Stomach vacuum']::text[],true);
  perform _lw_ex('Бёрпи','other',array['quads','chest','shoulders']::text[],'functional','свой вес',array['Берпи','Burpee']::text[],true);
  perform _lw_ex('Рывок штанги','other',array['back','shoulders','quads']::text[],'strength','штанга',array['Рывок','Snatch']::text[],false);
  perform _lw_ex('Толчок штанги','other',array['quads','shoulders','triceps']::text[],'strength','штанга',array['Толчок','Clean and jerk']::text[],false);
  perform _lw_ex('Взятие штанги на грудь','other',array['back','quads','glutes']::text[],'strength','штанга',array['Взятие на грудь','Power clean']::text[],false);
  perform _lw_ex('Трастеры','other',array['quads','shoulders']::text[],'functional','штанга/гантели',array['Thrusters','Трастер']::text[],false);
  perform _lw_ex('Броски мяча в стену','other',array['quads','shoulders']::text[],'functional','медбол',array['Wall ball','Бросок медбола']::text[],false);
  perform _lw_ex('Канаты (батл-роуп)','other',array['shoulders','abs']::text[],'functional','канаты',array['Battle rope','Волны канатом']::text[],false);
  perform _lw_ex('Тяга саней','other',array['quads','glutes']::text[],'functional','сани',array['Толкание саней','Sled push']::text[],false);
  perform _lw_ex('Бег','other',array['quads','calves']::text[],'cardio','—',array['Бег на улице','Пробежка','Running']::text[],true);
  perform _lw_ex('Беговая дорожка','other',array['quads','calves']::text[],'cardio','тренажёр',array['Бег на дорожке','Дорожка','Treadmill']::text[],true);
  perform _lw_ex('Ходьба','other',array['calves']::text[],'cardio','—',array['Прогулка','Walking']::text[],true);
  perform _lw_ex('Ходьба в гору на дорожке','other',array['glutes','calves']::text[],'cardio','тренажёр',array['Ходьба с наклоном','Incline walk','12-3-30']::text[],true);
  perform _lw_ex('Велосипед','other',array['quads']::text[],'cardio','—',array['Велопрогулка','Велосипед на улице','Cycling','Велосипед кардио']::text[],true);
  perform _lw_ex('Велотренажёр','other',array['quads']::text[],'cardio','тренажёр',array['Вело','Exercise bike','Сайкл']::text[],true);
  perform _lw_ex('Эллипс','other',array['quads','glutes']::text[],'cardio','тренажёр',array['Эллиптический тренажёр','Орбитрек','Elliptical']::text[],true);
  perform _lw_ex('Степпер','glutes',array['quads','calves']::text[],'cardio','тренажёр',array['Лестница','Stair climber','Ступеньки']::text[],true);
  perform _lw_ex('Гребля','back',array['quads','biceps']::text[],'cardio','тренажёр',array['Гребной тренажёр','Rowing','Гребля в тренажёре']::text[],true);
  perform _lw_ex('Плавание','other',array['back','shoulders']::text[],'cardio','бассейн',array['Бассейн','Swimming']::text[],true);
  perform _lw_ex('Прыжки на скакалке','other',array['calves']::text[],'cardio','скакалка',array['Скакалка кардио','Jump rope']::text[],true);
  perform _lw_ex('Аэробайк','other',array['quads','shoulders']::text[],'cardio','тренажёр',array['Air bike','Assault bike']::text[],true);
  perform _lw_ex('Лыжный тренажёр','other',array['back','triceps']::text[],'cardio','тренажёр',array['SkiErg','Ски-эрг']::text[],true);
  perform _lw_ex('Растяжка общая','other','{}'::text[],'stretch','—',array['Растяжка','Заминка','Stretching']::text[],true);
  perform _lw_ex('Растяжка плеч','shoulders','{}'::text[],'stretch','—',array['Растяжка дельт']::text[],true);
  perform _lw_ex('Растяжка груди у стены','chest',array['shoulders']::text[],'stretch','—',array['Растяжка грудных']::text[],true);
  perform _lw_ex('Колено к груди лёжа','back',array['glutes']::text[],'stretch','—',array['Растяжка поясницы']::text[],true);
  perform _lw_ex('Поза ребёнка','back','{}'::text[],'stretch','—',array['Child pose','Поза младенца']::text[],true);
  perform _lw_ex('Кошка-корова','back','{}'::text[],'stretch','—',array['Cat-cow','Кошка']::text[],true);
  perform _lw_ex('Наклон к ногам','hamstrings',array['back']::text[],'stretch','—',array['Наклон вперёд','Растяжка бицепса бедра']::text[],true);
  perform _lw_ex('Растяжка квадрицепса стоя','quads','{}'::text[],'stretch','—',array['Пятка к ягодице']::text[],true);
  perform _lw_ex('Выпад назад с растяжкой','glutes',array['quads']::text[],'stretch','—',array['Растяжка сгибателей бедра','Глубокий выпад']::text[],true);
  perform _lw_ex('Голубь','glutes','{}'::text[],'stretch','—',array['Поза голубя','Pigeon']::text[],true);
  perform _lw_ex('Растяжка икр у стены','calves','{}'::text[],'stretch','—',array['Растяжка икроножных']::text[],true);
  perform _lw_ex('Бабочка (растяжка)','other',array['glutes']::text[],'stretch','—',array['Растяжка паха','Butterfly stretch']::text[],true);
  perform _lw_ex('Продольный шпагат','hamstrings',array['glutes','quads']::text[],'stretch','—',array['Шпагат']::text[],true);
  perform _lw_ex('Поперечный шпагат','other',array['glutes']::text[],'stretch','—',array['Поперечка']::text[],true);
end $$;

drop function _lw_ex(text, text, text[], text, text, text[], boolean);
select count(*) as общих_упражнений from exercises where owner_id is null;
