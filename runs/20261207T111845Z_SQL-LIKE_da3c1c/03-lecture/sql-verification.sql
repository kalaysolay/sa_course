-- Проверка заявленных результатов лекции: только VALUES, постоянные данные не используются.
WITH compliance_requests(request_id, subject, reference_code) AS (
  VALUES
    (101, 'Фрод: подарок', 'CMP-1'),
    (102, 'Проверка: Фрод', 'CMP-12'),
    (103, 'Фрод', 'CMP-'),
    (104, 'фрод: подарок', 'cmp-1'),
    (105, 'Декларация подарка', 'CMP_A'),
    (106, '', 'CMPXA'),
    (107, NULL, 'CMP-B'),
    (108, 'Риск 10%', 'CMP--'),
    (109, 'Проверка Фрода', 'CMP_12'),
    (110, 'АнтиФрод: тест', 'CMP-7')
), tests(name, actual, expected) AS (
  SELECT 'subject_start', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" LIKE 'Фрод%' ORDER BY request_id), ARRAY[101,103]
  UNION ALL SELECT 'subject_end', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" LIKE '%Фрод' ORDER BY request_id), ARRAY[102,103]
  UNION ALL SELECT 'subject_fragment', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" LIKE '%Фрод%' ORDER BY request_id), ARRAY[101,102,103,109,110]
  UNION ALL SELECT 'subject_exact_like', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" LIKE 'Фрод' ORDER BY request_id), ARRAY[103]
  UNION ALL SELECT 'subject_exact_equal', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" = 'Фрод' ORDER BY request_id), ARRAY[103]
  UNION ALL SELECT 'code_any_suffix', ARRAY(SELECT request_id FROM compliance_requests WHERE reference_code COLLATE "C" LIKE 'CMP-%' ORDER BY request_id), ARRAY[101,102,103,107,108,110]
  UNION ALL SELECT 'code_one_character', ARRAY(SELECT request_id FROM compliance_requests WHERE reference_code COLLATE "C" LIKE 'CMP-_' ORDER BY request_id), ARRAY[101,107,108,110]
  UNION ALL SELECT 'unescaped_underscore_bug', ARRAY(SELECT request_id FROM compliance_requests WHERE reference_code COLLATE "C" LIKE 'CMP_%' ORDER BY request_id), ARRAY[101,102,103,105,106,107,108,109,110]
  UNION ALL SELECT 'literal_underscore', ARRAY(SELECT request_id FROM compliance_requests WHERE reference_code COLLATE "C" LIKE 'CMP!_%' ESCAPE '!' ORDER BY request_id), ARRAY[105,109]
  UNION ALL SELECT 'literal_percent', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" LIKE '%!%%' ESCAPE '!' ORDER BY request_id), ARRAY[108]
  UNION ALL SELECT 'code_ilike_ascii', ARRAY(SELECT request_id FROM compliance_requests WHERE reference_code COLLATE "C" ILIKE 'cmp-_' ORDER BY request_id), ARRAY[101,104,107,108,110]
  UNION ALL SELECT 'subject_not_like', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" NOT LIKE '%Фрод%' ORDER BY request_id), ARRAY[104,105,106,108]
  UNION ALL SELECT 'subject_not_like_or_null', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" NOT LIKE '%Фрод%' OR subject IS NULL ORDER BY request_id), ARRAY[104,105,106,107,108]
  UNION ALL SELECT 'subject_percent_all_known', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" LIKE '%' ORDER BY request_id), ARRAY[101,102,103,104,105,106,108,109,110]
  UNION ALL SELECT 'subject_single_character', ARRAY(SELECT request_id FROM compliance_requests WHERE subject COLLATE "C" LIKE '_' ORDER BY request_id), ARRAY[]::integer[]
)
SELECT name, actual, expected, actual = expected AS passed FROM tests;

-- Отдельно проверяем семантику неизвестного результата и пустой строки.
SELECT
  (NULL::text LIKE '%') IS NULL AS null_like_is_unknown,
  (NULL::text NOT LIKE '%') IS NULL AS null_not_like_is_unknown,
  '' LIKE '%' AS empty_matches_percent,
  NOT ('' LIKE '_') AS empty_does_not_match_underscore;
