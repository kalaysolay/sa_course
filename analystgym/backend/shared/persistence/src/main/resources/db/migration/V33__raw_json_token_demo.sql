-- Новая редакция показывает настоящее JSON-тело; старые опубликованные снимки сохраняются.
INSERT INTO lesson_activities(id,kind,author_config)
SELECT 'de000000-0000-4000-8000-000000000109',kind,
       jsonb_set(jsonb_set(author_config,'{starter,body}',body),'{steps,0,starter,body}',body)
FROM lesson_activity_revisions
CROSS JOIN (SELECT jsonb_build_object('mode','raw','mediaType','application/json','text',
    E'{\n  "grant_type": "client_credentials",\n  "client_id": "demo-client",\n  "client_secret": "demo-secret",\n  "scope": "read"\n}') AS body) AS raw_body
WHERE id='de000000-0000-4000-8000-000000000206';

INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
SELECT 'de000000-0000-4000-8000-000000000209',id,kind,draft_version,author_config
FROM lesson_activities WHERE id='de000000-0000-4000-8000-000000000109';

WITH source AS (
    SELECT d.* FROM lesson_program_entries p JOIN lesson_documents d ON d.id=p.document_id
    WHERE p.course_id='de000000-0000-4000-8000-000000000001' AND p.id='de000000-0000-4000-8000-000000000011'
      AND EXISTS (SELECT 1 FROM jsonb_array_elements(d.document->'blocks') b
                  WHERE b->>'activityRevisionId'='de000000-0000-4000-8000-000000000206')
), inserted AS (
    INSERT INTO lesson_documents(id,course_id,lesson_id,document)
    SELECT 'de000000-0000-4000-8000-000000000029',course_id,lesson_id,
           jsonb_set(document,'{blocks}',(SELECT jsonb_agg(
             CASE WHEN b->>'activityRevisionId'='de000000-0000-4000-8000-000000000206'
               THEN jsonb_set(b,'{activityRevisionId}','"de000000-0000-4000-8000-000000000209"') ELSE b END ORDER BY ordinal)
             FROM jsonb_array_elements(document->'blocks') WITH ORDINALITY AS items(b,ordinal))) FROM source
    RETURNING id,course_id,lesson_id
), updated AS (
    UPDATE lesson_program_entries p SET document_id=i.id FROM inserted i
    WHERE p.course_id=i.course_id AND p.id=i.lesson_id RETURNING p.course_id
)
UPDATE lesson_courses SET draft_version=draft_version+1 WHERE id IN (SELECT course_id FROM updated);
