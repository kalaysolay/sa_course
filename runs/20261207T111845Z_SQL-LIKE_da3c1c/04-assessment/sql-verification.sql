-- Контроль автора: только учебные VALUES/CTE и SELECT, без изменения данных.
-- Каждая колонка — условие задания. В набор входят только request_id с true;
-- NULL означает неизвестный результат, не проходит WHERE.
WITH compliance_requests(request_id, subject, reference_code) AS (
  VALUES
    (101, 'Фрод: подарок'::text, 'CMP-1'::text),
    (102, 'Проверка: Фрод', 'CMP-12'),
    (103, 'Фрод', 'CMP-'),
    (104, 'фрод: подарок', 'cmp-1'),
    (105, 'Декларация подарка', 'CMP_A'),
    (106, '', 'CMPXA'),
    (107, NULL, 'CMP-B'),
    (108, 'Риск 10%', 'CMP--'),
    (109, 'Проверка Фрода', 'CMP_12'),
    (110, 'АнтиФрод: тест', 'CMP-7')
)
SELECT request_id,
  subject COLLATE "C" = 'Фрод' AS ex1_exact,
  subject COLLATE "C" LIKE 'Фрод%' AS ex1_prefix,
  subject COLLATE "C" LIKE '%Фрод' AS ex1_suffix,
  subject COLLATE "C" LIKE '%Фрод%' AS ex1_contains,
  reference_code COLLATE "C" LIKE 'CMP-%' AS ex2_percent,
  reference_code COLLATE "C" LIKE 'CMP-_' AS ex2_one,
  reference_code COLLATE "C" LIKE 'CMP_%' AS ex3_original,
  reference_code COLLATE "C" LIKE 'CMP!_%' ESCAPE '!' AS ex3_literal_underscore,
  subject COLLATE "C" LIKE '%!%%' ESCAPE '!' AS ex3_literal_percent,
  reference_code COLLATE "C" LIKE 'cmp-_' AS ex4_like,
  reference_code COLLATE "C" ILIKE 'cmp-_' AS ex4_ilike,
  subject COLLATE "C" NOT LIKE '%Фрод%' AS ex5_known,
  (subject COLLATE "C" NOT LIKE '%Фрод%' OR subject IS NULL) AS ex5_unknown,
  subject COLLATE "C" LIKE '%' AS ex6_any,
  subject COLLATE "C" LIKE '_' AS ex6_one,
  subject COLLATE "C" LIKE 'Фрод%' AS ex7_original,
  subject COLLATE "C" LIKE '%Фрод%' AS ex7_correct,
  (subject COLLATE "C" LIKE '%Фрод%' OR subject IS NULL) AS ex8_case
FROM compliance_requests;
