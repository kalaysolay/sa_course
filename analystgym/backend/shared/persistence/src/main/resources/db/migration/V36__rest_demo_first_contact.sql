-- Первое знакомство с REST: пустые разделы query и заголовков с кнопкой «Добавить строку» скрыты.
-- Метод, путь и тело остаются доступны, чтобы можно было ошибиться и прочитать ответ сервера.
-- Формат тела у каждого запроса один: текст для /token, без тела для чтения заявки.
INSERT INTO lesson_activities(id,kind,author_config)
SELECT 'de000000-0000-4000-8000-000000000111',kind,
       jsonb_set(jsonb_set(jsonb_set(jsonb_set(author_config,
         '{fixedRows}','["query","headers"]'::jsonb),
         '{steps,0,bodyModes}','["raw"]'::jsonb),
         '{steps,1,bodyModes}','["none"]'::jsonb),
         '{instructions}',to_jsonb('Получите токен, затем запросите заявку. Запросы уже заполнены, но вы можете менять метод, путь и тело. Попробуйте ошибиться и исправить запрос по ответу сервера. После успешных запросов результат проверится автоматически.'::text))
FROM lesson_activity_revisions WHERE id='de000000-0000-4000-8000-000000000210';

INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
SELECT 'de000000-0000-4000-8000-000000000211',id,kind,draft_version,author_config
FROM lesson_activities WHERE id='de000000-0000-4000-8000-000000000111';

WITH source AS (
    SELECT d.* FROM lesson_program_entries p JOIN lesson_documents d ON d.id=p.document_id
    WHERE p.course_id='de000000-0000-4000-8000-000000000001' AND p.id='de000000-0000-4000-8000-000000000011'
      AND EXISTS (SELECT 1 FROM jsonb_array_elements(d.document->'blocks') b
                  WHERE b->>'activityRevisionId'='de000000-0000-4000-8000-000000000210')
), inserted AS (
    INSERT INTO lesson_documents(id,course_id,lesson_id,document)
    SELECT 'de000000-0000-4000-8000-000000000031',course_id,lesson_id,
           jsonb_set(document,'{blocks}',(SELECT jsonb_agg(
             CASE WHEN b->>'activityRevisionId'='de000000-0000-4000-8000-000000000210'
               THEN jsonb_set(b,'{activityRevisionId}','"de000000-0000-4000-8000-000000000211"') ELSE b END ORDER BY ordinal)
             FROM jsonb_array_elements(document->'blocks') WITH ORDINALITY AS items(b,ordinal))) FROM source
    RETURNING id,course_id,lesson_id
), updated AS (
    UPDATE lesson_program_entries p SET document_id=i.id FROM inserted i
    WHERE p.course_id=i.course_id AND p.id=i.lesson_id RETURNING p.course_id
)
UPDATE lesson_courses SET draft_version=draft_version+1 WHERE id IN (SELECT course_id FROM updated);
