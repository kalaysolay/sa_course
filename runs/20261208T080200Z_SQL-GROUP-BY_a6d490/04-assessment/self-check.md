# Self-check практики №65

- `validateBySchemaName(..., 'assessment.schema.json', draft)` — PASS.
- `deterministicAssessmentReview(brief, draft)` — APPROVED, issues=[]; LO1–LO4 покрыты.
- Ровно 9 заданий: knowledge Q1–Q3 (3), application Q4–Q8 (5), project_case Q9 (1).
- LO1: Q1,Q3,Q5,Q7,Q9; LO2: Q4,Q5,Q6,Q8,Q9; LO3: Q2,Q3,Q6,Q9; LO4: Q4,Q6,Q7,Q8,Q9.
- Каждый item содержит ответ, объяснение, наблюдаемые критерии; exercises.md и answers.md дают те же задания/решения. Полный исходный набор присутствует в практике; ссылка подготовки `assets/group-by-data.md` совместима с Lesson Package.
- Есть ручной прогноз, один/два ключа, WHERE до группировки, сортировка, неверная детализация, COUNT(*)/COUNT(столбец), среднее при пропусках, пустой вход. Q8 проверяет действие при расплывчатом ответе владельца показателя на конкретных числах.
- HAVING не вводится в практику; отдельные проектные артефакты и canonical project не меняются. №64 не редактировался. Final lecture не менялась.
- Реальное выполнение SQL и сравнение 9 сценариев — PASS; подробности в `sql-verification-report.md`, воспроизводимый скрипт `verify-sql.mjs`.
- Отдельное semantic assessment-ревью по lean не требуется: схема и покрытие проходят, спорного проектного изменения нет.
