-- Файлы уроков хранятся небольшими частями, чтобы восстановление релиза и его
-- медиа выполнялось из одного бэкапа. Готовые файлы не изменяются.
CREATE TABLE lesson_assets (
  id UUID PRIMARY KEY,
  owner_id UUID REFERENCES users (id) ON DELETE SET NULL,
  mime_type TEXT,
  size_bytes BIGINT NOT NULL CHECK (size_bytes >= 0),
  checksum BYTEA,
  state TEXT NOT NULL CHECK (state IN ('staged', 'ready', 'failed')),
  failure_code TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK (state <> 'ready' OR (mime_type IS NOT NULL AND size_bytes > 0 AND octet_length(checksum) = 32 AND checksum IS NOT NULL)),
  CHECK ((state = 'failed') = (failure_code IS NOT NULL))
);

CREATE INDEX lesson_assets_staging_time ON lesson_assets (created_at) WHERE state <> 'ready';

CREATE TABLE lesson_asset_chunks (
  asset_id UUID NOT NULL REFERENCES lesson_assets (id) ON DELETE CASCADE,
  chunk_number INTEGER NOT NULL CHECK (chunk_number >= 0),
  payload BYTEA NOT NULL CHECK (octet_length(payload) BETWEEN 1 AND 1048576),
  PRIMARY KEY (asset_id, chunk_number)
);

-- Одна блокировка резервирования общей ёмкости на все экземпляры приложения.
CREATE TABLE lesson_asset_capacity (
  singleton BOOLEAN PRIMARY KEY CHECK (singleton)
);
INSERT INTO lesson_asset_capacity (singleton) VALUES (TRUE);

ALTER TABLE lesson_release_assets ADD CONSTRAINT lesson_release_assets_asset_fk
  FOREIGN KEY (asset_id) REFERENCES lesson_assets (id);

CREATE TABLE lesson_author_preview_assets (
  preview_id uuid NOT NULL REFERENCES lesson_author_previews(id) ON DELETE CASCADE,
  asset_id uuid NOT NULL REFERENCES lesson_assets(id),
  PRIMARY KEY (preview_id, asset_id)
);
CREATE INDEX lesson_author_preview_assets_asset_idx ON lesson_author_preview_assets(asset_id);
