-- Урок 72. Учебный стенд PostgreSQL 18, проект Compliance.
-- Запускайте один раз в отдельной учебной базе с правом CREATE в public.
-- Таблица public.compliance_check_results_l72 не должна уже существовать.
-- Для нового запуска выберите свободное имя и замените его во всём файле.
-- Скрипт ничего не удаляет и не очищает. Ошибочные примеры в него не включены.

-- Создаём структуру: одна строка будет представлять один результат проверки декларации сотрудника.
CREATE TABLE public.compliance_check_results_l72 (
    check_id integer,
    employee_code varchar(20),
    checked_on date,
    is_flagged boolean,
    risk_score numeric(5,2),
    analyst_note text
);

-- Ожидаем 0 строк: таблица существует, но данных пока нет.
SELECT check_id, employee_code, checked_on,
       is_flagged, risk_score, analyst_note
FROM public.compliance_check_results_l72;

-- Записываем один учебный результат. Номера задаём явно, автонумерации нет.
INSERT INTO public.compliance_check_results_l72 (
    check_id, employee_code, checked_on,
    is_flagged, risk_score, analyst_note
)
VALUES (
    1, '000123', '2026-12-09',
    true, 12.50, 'Нужно уточнить сведения в декларации'
);

-- Ожидаем 1 строку; строковый код сохраняет ведущие нули.
SELECT check_id, employee_code, checked_on,
       is_flagged, risk_score, analyst_note
FROM public.compliance_check_results_l72;

-- Ожидаем 6 описаний колонок в порядке их объявления.
SELECT ordinal_position, column_name, data_type
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name = 'compliance_check_results_l72'
ORDER BY ordinal_position;

-- Для employee_code ожидаем длину 20, для risk_score — precision 5, scale 2.
SELECT column_name, character_maximum_length,
       numeric_precision, numeric_scale
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name = 'compliance_check_results_l72'
  AND column_name IN ('employee_code', 'risk_score')
ORDER BY ordinal_position;
