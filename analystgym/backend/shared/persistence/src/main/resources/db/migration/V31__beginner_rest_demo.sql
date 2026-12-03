-- Новые редакции сохраняют прежние опубликованные уроки и результаты учеников.
INSERT INTO lesson_activities(id,kind,author_config)
SELECT 'de000000-0000-4000-8000-000000000106',kind,
       jsonb_set(jsonb_set(jsonb_set(author_config,
         '{instructions}',to_jsonb('Сначала получите токен, затем запросите заявку. Запросы подготовлены: менять поля не нужно. Результат проверится автоматически.'::text)),
         '{steps,0,instruction}',to_jsonb('Нажмите «Отправить запрос», чтобы получить токен доступа. Данные приложения уже заполнены.'::text)),
         '{steps,0,editable}','[]'::jsonb)
FROM lesson_activity_revisions WHERE id='de000000-0000-4000-8000-000000000205';

INSERT INTO lesson_activities(id,kind,author_config)
SELECT 'de000000-0000-4000-8000-000000000107',kind,
       jsonb_set(author_config,'{instructions}',to_jsonb('Найдите одобренные заявки на абонемент GYM. В полях ниже задайте status = APPROVED, product = GYM, limit = 2, offset = 1. Нажмите «Отправить запрос». Ожидается две заявки; всего фильтру соответствуют три. Результат проверится автоматически.'::text))
FROM lesson_activity_revisions WHERE id='de000000-0000-4000-8000-000000000204';

INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
SELECT CASE id WHEN 'de000000-0000-4000-8000-000000000106' THEN 'de000000-0000-4000-8000-000000000206'::uuid
               ELSE 'de000000-0000-4000-8000-000000000207'::uuid END,id,kind,draft_version,author_config
FROM lesson_activities WHERE id IN ('de000000-0000-4000-8000-000000000106','de000000-0000-4000-8000-000000000107');

WITH source AS (
    SELECT p.id AS entry_id,d.* FROM lesson_program_entries p JOIN lesson_documents d ON p.document_id=d.id
    WHERE p.course_id='de000000-0000-4000-8000-000000000001'
      AND EXISTS (SELECT 1 FROM jsonb_array_elements(d.document->'blocks') b
                  WHERE b->>'activityRevisionId' IN ('de000000-0000-4000-8000-000000000205','de000000-0000-4000-8000-000000000204'))
), inserted AS (
    INSERT INTO lesson_documents(id,course_id,lesson_id,document)
    SELECT CASE entry_id WHEN 'de000000-0000-4000-8000-000000000011' THEN 'de000000-0000-4000-8000-000000000026'::uuid
                         ELSE 'de000000-0000-4000-8000-000000000027'::uuid END,course_id,lesson_id,
           jsonb_set(document,'{blocks}',(SELECT jsonb_agg(
               CASE b->>'activityRevisionId'
                 WHEN 'de000000-0000-4000-8000-000000000205' THEN jsonb_set(b,'{activityRevisionId}','"de000000-0000-4000-8000-000000000206"')
                 WHEN 'de000000-0000-4000-8000-000000000204' THEN jsonb_set(b,'{activityRevisionId}','"de000000-0000-4000-8000-000000000207"')
                 ELSE b END ORDER BY ordinal)
               FROM jsonb_array_elements(document->'blocks') WITH ORDINALITY AS items(b,ordinal))) FROM source
    RETURNING course_id,lesson_id,id
), updated AS (
    UPDATE lesson_program_entries p SET document_id=i.id FROM inserted i
    WHERE p.course_id=i.course_id AND p.id=i.lesson_id RETURNING p.course_id
)
UPDATE lesson_courses SET draft_version=draft_version+1 WHERE id IN (SELECT course_id FROM updated);
