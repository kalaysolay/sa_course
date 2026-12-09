-- Проверка учебных результатов только на VALUES; постоянные таблицы не используются.
WITH compliance_checks(check_id, risk_score, status, checked_on, created_at) AS (
  VALUES
    (101, 39, 'open', DATE '2026-10-31', TIMESTAMP '2026-10-31 23:59:59'),
    (102, 40, 'open', DATE '2026-11-01', TIMESTAMP '2026-11-01 00:00:00'),
    (103, 55, 'open', DATE '2026-11-15', TIMESTAMP '2026-11-15 12:00:00'),
    (104, 70, 'open', DATE '2026-11-30', TIMESTAMP '2026-11-30 00:00:00'),
    (105, 71, 'open', DATE '2026-11-30', TIMESTAMP '2026-11-30 15:20:00'),
    (106, NULL, 'open', DATE '2026-11-30', TIMESTAMP '2026-11-30 23:59:59.500000'),
    (107, 40, 'closed', DATE '2026-12-01', TIMESTAMP '2026-12-01 00:00:00')
), tests(name, actual, expected) AS (
  SELECT 'inclusive', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score BETWEEN 40 AND 70 ORDER BY check_id), ARRAY[102,103,104,107]
  UNION ALL SELECT 'equivalent_comparisons', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score >= 40 AND risk_score <= 70 ORDER BY check_id), ARRAY[102,103,104,107]
  UNION ALL SELECT 'exclusive', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score > 40 AND risk_score < 70 ORDER BY check_id), ARRAY[103]
  UNION ALL SELECT 'reversed', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score BETWEEN 70 AND 40 ORDER BY check_id), ARRAY[]::integer[]
  UNION ALL SELECT 'equal_bounds', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score BETWEEN 40 AND 40 ORDER BY check_id), ARRAY[102,107]
  UNION ALL SELECT 'in_list', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score IN (40,70) ORDER BY check_id), ARRAY[102,104,107]
  UNION ALL SELECT 'open_range', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score BETWEEN 40 AND 70 AND status = 'open' ORDER BY check_id), ARRAY[102,103,104]
  UNION ALL SELECT 'calendar_date', ARRAY(SELECT check_id FROM compliance_checks WHERE checked_on BETWEEN DATE '2026-11-01' AND DATE '2026-11-30' ORDER BY check_id), ARRAY[102,103,104,105,106]
  UNION ALL SELECT 'timestamp_bug', ARRAY(SELECT check_id FROM compliance_checks WHERE created_at BETWEEN TIMESTAMP '2026-11-01 00:00:00' AND TIMESTAMP '2026-11-30 00:00:00' ORDER BY check_id), ARRAY[102,103,104]
  UNION ALL SELECT 'timestamp_fixed', ARRAY(SELECT check_id FROM compliance_checks WHERE created_at >= TIMESTAMP '2026-11-01 00:00:00' AND created_at < TIMESTAMP '2026-12-01 00:00:00' ORDER BY check_id), ARRAY[102,103,104,105,106]
  UNION ALL SELECT 'not_between', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score NOT BETWEEN 40 AND 70 ORDER BY check_id), ARRAY[101,105]
  UNION ALL SELECT 'outside_equivalent', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score < 40 OR risk_score > 70 ORDER BY check_id), ARRAY[101,105]
  UNION ALL SELECT 'null_grouped', ARRAY(SELECT check_id FROM compliance_checks WHERE status='open' AND (risk_score BETWEEN 40 AND 70 OR risk_score IS NULL) ORDER BY check_id), ARRAY[102,103,104,106]
  UNION ALL SELECT 'precedence_bug', ARRAY(SELECT check_id FROM compliance_checks WHERE status='open' AND risk_score IS NULL OR risk_score BETWEEN 40 AND 70 ORDER BY check_id), ARRAY[102,103,104,106,107]
  UNION ALL SELECT 'assessment_outside_or_null', ARRAY(SELECT check_id FROM compliance_checks WHERE risk_score NOT BETWEEN 40 AND 70 OR risk_score IS NULL ORDER BY check_id), ARRAY[101,105,106]
  UNION ALL SELECT 'assessment_combined_case', ARRAY(SELECT check_id FROM compliance_checks WHERE status='open' AND risk_score BETWEEN 40 AND 70 AND created_at >= TIMESTAMP '2026-11-01 00:00:00' AND created_at < TIMESTAMP '2026-12-01 00:00:00' ORDER BY check_id), ARRAY[102,103,104]
)
SELECT name, actual, expected, actual = expected AS passed FROM tests;
