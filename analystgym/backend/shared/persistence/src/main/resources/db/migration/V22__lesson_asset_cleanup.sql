-- Черновик удерживает файлы, пока редакция документа входит в программу.
-- Снятые из программы ревизии удерживают медиа через preview или релиз.
CREATE TABLE lesson_draft_assets (
  lesson_id uuid NOT NULL REFERENCES lesson_program_entries(id) ON DELETE CASCADE,
  asset_id uuid NOT NULL REFERENCES lesson_assets(id),
  PRIMARY KEY (lesson_id, asset_id)
);
CREATE INDEX lesson_draft_assets_asset_idx ON lesson_draft_assets(asset_id);
CREATE INDEX lesson_assets_ready_time ON lesson_assets(created_at, id) WHERE state='ready';

CREATE FUNCTION lesson_document_asset_ids(doc jsonb) RETURNS TABLE (asset_id uuid)
LANGUAGE sql IMMUTABLE AS $$
  SELECT DISTINCT CASE
    WHEN raw.id ~* '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$' THEN raw.id::uuid
  END AS asset_id
  FROM jsonb_array_elements(CASE WHEN jsonb_typeof(doc->'blocks')='array'
                                THEN doc->'blocks' ELSE '[]'::jsonb END) AS block
  CROSS JOIN LATERAL (VALUES
    (CASE WHEN block->>'type' IN ('image', 'video', 'material') THEN block->'content'->>'assetId' END),
    (CASE WHEN block->>'type'='video' THEN block->'content'->>'posterAssetId' END),
    (CASE WHEN block->>'type'='video' THEN block->'content'->>'captionsAssetId' END)
  ) AS raw(id)
  WHERE raw.id IS NOT NULL
$$;

CREATE FUNCTION lesson_sync_draft_assets() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP='UPDATE' AND NEW.document_id=OLD.document_id THEN
    RETURN NEW;
  END IF;
  DELETE FROM lesson_draft_assets WHERE lesson_id=NEW.id;
  -- FK конкурирует с блокировкой удаления на самом asset. Неизвестная ссылка
  -- в черновике по-прежнему попадёт в адресуемые ошибки preflight.
  INSERT INTO lesson_draft_assets (lesson_id, asset_id)
  SELECT NEW.id, a.id FROM lesson_documents d
  CROSS JOIN LATERAL lesson_document_asset_ids(d.document) ref
  JOIN lesson_assets a ON a.id=ref.asset_id AND a.state='ready'
  WHERE d.id=NEW.document_id
  ORDER BY a.id;
  RETURN NEW;
END
$$;

CREATE TRIGGER lesson_draft_assets_sync
AFTER INSERT OR UPDATE OF document_id ON lesson_program_entries
FOR EACH ROW EXECUTE FUNCTION lesson_sync_draft_assets();

INSERT INTO lesson_draft_assets (lesson_id, asset_id)
SELECT program.id, a.id FROM lesson_program_entries program
JOIN lesson_documents d ON d.id=program.document_id
CROSS JOIN LATERAL lesson_document_asset_ids(d.document) ref
JOIN lesson_assets a ON a.id=ref.asset_id AND a.state='ready';

CREATE VIEW lesson_referenced_assets AS
SELECT asset_id FROM lesson_draft_assets
UNION ALL SELECT asset_id FROM lesson_release_assets
UNION ALL SELECT asset_id FROM lesson_author_preview_assets;
