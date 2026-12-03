-- В учебном API используются page/pageSize/sort. Первое упражнение не требует собирать строки вручную.
INSERT INTO lesson_activities(id,kind,author_config)
SELECT 'de000000-0000-4000-8000-000000000108',kind,
       jsonb_set(jsonb_set(jsonb_set(jsonb_set(author_config,
         '{instructions}',to_jsonb('Получите первые две одобренные заявки, начиная с самой новой. Измените status с NEW на APPROVED, а sort с id на -id. Номер страницы и размер уже заполнены. Нажмите «Отправить запрос». Результат проверится автоматически.'::text)),
         '{starter,query}','[{"name":"status","value":"NEW","enabled":true},{"name":"page","value":"1","enabled":true},{"name":"pageSize","value":"2","enabled":true},{"name":"sort","value":"id","enabled":true}]'::jsonb),
         '{steps,0,instruction}',to_jsonb('Измените значения двух параметров и отправьте запрос.'::text)),
         '{hints}','["status выбирает заявки по состоянию. APPROVED означает «Одобрена».","sort=-id располагает заявки по убыванию номера: сначала самые новые."]'::jsonb)
FROM lesson_activity_revisions WHERE id='de000000-0000-4000-8000-000000000207';

INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
SELECT 'de000000-0000-4000-8000-000000000208',id,kind,draft_version,author_config
FROM lesson_activities WHERE id='de000000-0000-4000-8000-000000000108';

WITH source AS (
    SELECT d.* FROM lesson_program_entries p JOIN lesson_documents d ON d.id=p.document_id
    WHERE p.course_id='de000000-0000-4000-8000-000000000001' AND p.id='de000000-0000-4000-8000-000000000013'
      AND EXISTS (SELECT 1 FROM jsonb_array_elements(d.document->'blocks') b
                  WHERE b->>'activityRevisionId'='de000000-0000-4000-8000-000000000207')
), inserted AS (
    INSERT INTO lesson_documents(id,course_id,lesson_id,document)
    SELECT 'de000000-0000-4000-8000-000000000028',course_id,lesson_id,
           jsonb_set(document,'{blocks}',(SELECT jsonb_agg(
             CASE WHEN b->>'activityRevisionId'='de000000-0000-4000-8000-000000000207'
               THEN jsonb_set(b,'{activityRevisionId}','"de000000-0000-4000-8000-000000000208"') ELSE b END ORDER BY ordinal)
             FROM jsonb_array_elements(document->'blocks') WITH ORDINALITY AS items(b,ordinal))) FROM source
    RETURNING id,course_id,lesson_id
), updated AS (
    UPDATE lesson_program_entries p SET document_id=i.id FROM inserted i
    WHERE p.course_id=i.course_id AND p.id=i.lesson_id RETURNING p.course_id
)
UPDATE lesson_courses SET draft_version=draft_version+1 WHERE id IN (SELECT course_id FROM updated);
