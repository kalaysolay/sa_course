# Ответы к практике 74. ALTER TABLE

Ниже приведён один из корректных вариантов. Эквивалентный SQL принимается, если он выполняет условия задания и сохраняет требуемые данные. Кейс относится к проверкам внутренних деклараций сотрудников, имена вымышлены; `risk_score` — условная учебная шкала, а не корпоративная политика. Каждый ответ предполагает новый исходный набор из практики; подготовку задания нужно выполнить перед решением. Исключение — задания 1 и 8, где достаточно объяснения.

## A74-01. Структура или данные

Для создания поля нужен ALTER TABLE, для замены источника конкретной проверки — UPDATE с WHERE check_id = 102.

```sql
ALTER TABLE compliance_check ADD COLUMN review_note text;
UPDATE compliance_check SET source_name = 'Декларация' WHERE check_id = 102;
```

UPDATE работает с уже существующими столбцами. ALTER TABLE создаёт место для нового значения; сам комментарий за проверяющего команда не пишет.

## A74-02. Новый столбец в заполненной таблице

Сохранятся строки 101 и 102; у обеих review_note = NULL.

```sql
ALTER TABLE compliance_check ADD COLUMN review_note text;
SELECT check_id, review_note FROM compliance_check ORDER BY check_id;
```

Добавление столбца не удаляет строки. Без DEFAULT у старых строк новое поле получает NULL. Это отсутствие значения, а не пустая строка.

## A74-03. Когда срабатывает DEFAULT

101 = NULL; 102 = NULL; 103 = «Ожидает комментария»; 104 = NULL. DROP DEFAULT не изменяет эти значения.

```sql
SELECT check_id, review_note FROM compliance_check ORDER BY check_id;
```

SET DEFAULT после добавления поля задаёт правило для будущей записи, в которой значение пропущено. Явно переданный NULL не заменяется. Снятие DEFAULT убирает правило подстановки, сохраняя уже записанные данные.

## A74-04. Переименование с сохранением значений

В declaration_check две строки с reviewer_note = «Подтверждено проверяющим»; старые имена больше не используются в проверочном запросе.

```sql
ALTER TABLE compliance_check RENAME COLUMN review_note TO reviewer_note;
ALTER TABLE compliance_check RENAME TO declaration_check;
SELECT check_id, reviewer_note FROM declaration_check ORDER BY check_id;
```

RENAME меняет имя, сохраняя значения. DROP COLUMN уничтожает столбец вместе с его данными. Внешние запросы приложения со старыми именами нужно изменить согласованно.

## A74-05. Более длинное название источника

source_name получает тип varchar(120), «Декларация» и «Уточнение» сохраняются. Для другого преобразования требуется отдельная проверка совместимости значений.

```sql
ALTER TABLE compliance_check ALTER COLUMN source_name TYPE varchar(120);
SELECT check_id, source_name FROM compliance_check ORDER BY check_id;
```

Исходные короткие строки помещаются в увеличенный предел. Из этого не следует, что текст с буквами можно без проверки преобразовать в число.

## A74-06. Почему NOT NULL пока не работает

Немедленный SET NOT NULL отклоняется. После осмысленного заполнения missing_notes = 0, обязательность можно установить; DROP NOT NULL снимает её, сохраняя комментарии.

```sql
ALTER TABLE compliance_check ADD COLUMN review_note text;
UPDATE compliance_check SET review_note = 'Уточнения не требуются' WHERE check_id = 101;
UPDATE compliance_check SET review_note = 'Сведения о подарке требуют уточнения' WHERE check_id = 102;
SELECT COUNT(*) AS missing_notes FROM compliance_check WHERE review_note IS NULL;
ALTER TABLE compliance_check ALTER COLUMN review_note SET NOT NULL;
-- Отдельное согласованное снятие обязательности:
ALTER TABLE compliance_check ALTER COLUMN review_note DROP NOT NULL;
```

NOT NULL проверяет существующие строки и не заполняет их автоматически. После снятия обязательности записанные значения остаются. Даже установленный NOT NULL сам по себе не запрещает пустой или бессодержательный текст.

## A74-07. Новое ограничение и неподходящие данные

Проверка сначала находит 103 со значением 150. После подтверждённого исправления на 90 ADD CONSTRAINT проходит; итоговый CHECK допускает только 0..100, а исходное правило удалено.

```sql
SELECT check_id, risk_score FROM compliance_check
WHERE risk_score < 0 OR risk_score > 100;
-- Выполнять после подтверждения правильного значения:
UPDATE compliance_check SET risk_score = 90 WHERE check_id = 103;
SELECT check_id, risk_score FROM compliance_check
WHERE risk_score < 0 OR risk_score > 100;
ALTER TABLE compliance_check ADD CONSTRAINT compliance_check_risk_range
    CHECK (risk_score BETWEEN 0 AND 100);
ALTER TABLE compliance_check DROP CONSTRAINT compliance_check_risk_nonnegative;
```

ADD CONSTRAINT не исправляет 150, а отклоняет новое правило из-за нарушения. Пока новое правило не добавлено, старое сохраняет силу. Значение 90 взято из подтверждения, а не выбрано для обхода проверки.

## A74-08. Удаление поля и CASCADE

Нельзя применять CASCADE вслепую: могут удалиться зависимые объекты, включая представление. Нужно проверить необходимость подсказок, зависимости, изменение отчёта и восстановление данных.

```sql
ALTER TABLE compliance_check DROP COLUMN import_hint;
```

DROP COLUMN уничтожает поле и его значения. CASCADE разрешает удаление зависимых объектов, но не переписывает отчёт. Анализ должен закончиться согласованным решением для каждого нужного объекта.

## A74-09. Обязательный комментарий в Compliance

План отделяет DDL от заполнения данных, не придумывает подтверждений, добавляет reviewer_note text без DEFAULT, заполняет 2 подтверждённых значения, проверяет NULL, задаёт NOT NULL, расширяет source_name; приложение начинает передавать комментарий. Две исходные проверки сохранены.

```sql
ALTER TABLE compliance_check ADD COLUMN reviewer_note text;
ALTER TABLE compliance_check ALTER COLUMN source_name TYPE varchar(120);
UPDATE compliance_check SET reviewer_note = 'Декларация проверена, уточнения не требуются' WHERE check_id = 101;
UPDATE compliance_check SET reviewer_note = 'Сведения о подарке требуют уточнения' WHERE check_id = 102;
SELECT COUNT(*) AS missing_notes FROM compliance_check WHERE reviewer_note IS NULL;
ALTER TABLE compliance_check ALTER COLUMN reviewer_note SET NOT NULL;
SELECT check_id, employee_name, source_name, risk_score, reviewer_note
FROM compliance_check ORDER BY check_id;
```

Слова «ОК» не доказывают, что прошлые проверки разобраны. Аналитик запрашивает владельца и основание заполнения; при отсутствии подтверждений согласует обработку исторических записей, а не выдумывает комментарии. Новые записи приложения должны передавать комментарий: после NOT NULL и без DEFAULT пропуск поля будет отклонён. На рабочей базе порядок выпуска и параллельные записи требуют отдельного согласования.

Ответ ответственному может звучать так: «Если запишем “ОК” без проверки, система покажет подтверждение, которого у нас нет. Кто может подтвердить результат по каждой старой записи? Если сейчас это невозможно, согласуем отдельный порядок для исторических проверок». Полученные в условии подтверждения позволяют выполнить заполнение выше.

Для приёмки проверьте обе строки и точные тексты комментариев, отсутствие NULL, тип source_name = varchar(120). В учебной сессии попытка вставить новую проверку без reviewer_note или с явным NULL должна быть отклонена. Пустая строка не нарушает NOT NULL, поэтому проверка осмысленного текста требует отдельного правила. Выпуск приложения должен учитывать новое обязательное поле; конкретный порядок изменения рабочей базы согласуют с командой.

## Покрытие целей урока

| Цель | Что проверяется | Задания |
|---|---|---|
| LO1 | Структура и изменение значений | A74-01, A74-09 |
| LO2 | Добавление, переименование, тип, удаление | A74-02, A74-04, A74-05, A74-08, A74-09 |
| LO3 | DEFAULT, NOT NULL, ограничения | A74-03, A74-06, A74-07, A74-09 |
| LO4 | Старые данные, зависимости, приёмка и приложение | A74-05, A74-06, A74-07, A74-08, A74-09 |

