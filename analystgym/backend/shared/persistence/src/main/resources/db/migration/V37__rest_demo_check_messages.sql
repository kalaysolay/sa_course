-- Подсказки при неверном ответе: у каждого условия проверки есть фраза для ученика.
-- Ученик видит первое невыполненное условие, поэтому порядок идёт от причины к следствию:
-- сначала страница и размер, затем фильтр и только потом сортировка.
CREATE TEMPORARY TABLE rest_messages(source_revision uuid, activity uuid, revision uuid, document uuid, lesson uuid,
                                     position int, rule int, message text) ON COMMIT DROP;

INSERT INTO rest_messages
SELECT 'de000000-0000-4000-8000-000000000211'::uuid,'de000000-0000-4000-8000-000000000112'::uuid,'de000000-0000-4000-8000-000000000212'::uuid,
       'de000000-0000-4000-8000-000000000032'::uuid,'de000000-0000-4000-8000-000000000011'::uuid,position,rule,message
FROM (VALUES
    (1,1,'Получите токен: сервер должен ответить на POST /token кодом 200'),
    (2,2,'Последний запрос токена должен завершиться кодом 200'),
    (3,3,'В ответе на запрос токена должно быть поле access_token'),
    (4,4,'Тип токена в ответе должен быть Bearer'),
    (5,5,'Запросите токен только на чтение: scope = read'),
    (6,6,'Запросите заявку № 1: сервер должен ответить на GET /applications/1 кодом 200'),
    (7,7,'Последний запрос заявки должен завершиться кодом 200'),
    (8,8,'В последнем ответе должна быть заявка № 1'),
    (9,9,'В последнем ответе должна быть заявка клиента Анна'),
    (10,10,'Новые заявки в этом задании создавать не нужно')
) AS phrases(position,rule,message);

INSERT INTO rest_messages
SELECT 'de000000-0000-4000-8000-000000000208'::uuid,'de000000-0000-4000-8000-000000000113'::uuid,'de000000-0000-4000-8000-000000000213'::uuid,
       'de000000-0000-4000-8000-000000000033'::uuid,'de000000-0000-4000-8000-000000000013'::uuid,position,rule,message
FROM (VALUES
    (1,1,'Запросите список заявок: сервер должен ответить на GET /applications кодом 200'),
    (2,2,'Последний запрос должен завершиться кодом 200'),
    (3,4,'Нужна первая страница результатов'),
    (4,5,'На странице должно быть две заявки'),
    (5,8,'В ответе должны быть только одобренные заявки'),
    (6,9,'В ответе должны быть только одобренные заявки'),
    (7,3,'Фильтр должен найти все три одобренные заявки'),
    (8,6,'Первой должна идти самая новая заявка'),
    (9,7,'Заявки должны идти от новых к старым'),
    (10,10,'Новые заявки в этом задании создавать не нужно')
) AS phrases(position,rule,message);

INSERT INTO lesson_activities(id,kind,author_config)
SELECT m.activity,r.kind,jsonb_set(r.author_config,'{checks,rules}',
       jsonb_agg((r.author_config #> ARRAY['checks','rules',(m.rule-1)::text]) || jsonb_build_object('message',m.message) ORDER BY m.position))
FROM rest_messages m JOIN lesson_activity_revisions r ON r.id=m.source_revision
GROUP BY m.activity,r.kind,r.author_config;

INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
SELECT m.revision,a.id,a.kind,a.draft_version,a.author_config
FROM (SELECT DISTINCT activity,revision FROM rest_messages) m JOIN lesson_activities a ON a.id=m.activity;

-- Урок, который автор уже перевёл на другую редакцию задания, не меняется.
WITH source AS (
    SELECT DISTINCT m.document AS new_document,m.source_revision,m.revision,d.course_id,d.lesson_id,d.document
    FROM rest_messages m
    JOIN lesson_program_entries p ON p.id=m.lesson AND p.course_id='de000000-0000-4000-8000-000000000001'
    JOIN lesson_documents d ON d.id=p.document_id
    WHERE EXISTS (SELECT 1 FROM jsonb_array_elements(d.document->'blocks') b
                  WHERE b->>'activityRevisionId'=m.source_revision::text)
), inserted AS (
    INSERT INTO lesson_documents(id,course_id,lesson_id,document)
    SELECT new_document,course_id,lesson_id,
           jsonb_set(document,'{blocks}',(SELECT jsonb_agg(
             CASE WHEN b->>'activityRevisionId'=source_revision::text
               THEN jsonb_set(b,'{activityRevisionId}',to_jsonb(revision::text)) ELSE b END ORDER BY ordinal)
             FROM jsonb_array_elements(document->'blocks') WITH ORDINALITY AS items(b,ordinal))) FROM source
    RETURNING id,course_id,lesson_id
), updated AS (
    UPDATE lesson_program_entries p SET document_id=i.id FROM inserted i
    WHERE p.course_id=i.course_id AND p.id=i.lesson_id RETURNING p.course_id
)
UPDATE lesson_courses SET draft_version=draft_version+1 WHERE id IN (SELECT course_id FROM updated);
