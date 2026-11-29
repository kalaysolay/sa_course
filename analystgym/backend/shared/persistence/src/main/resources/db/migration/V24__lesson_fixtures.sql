CREATE TABLE lesson_fixtures (
    id uuid PRIMARY KEY,
    kind text NOT NULL CHECK (kind IN ('rest','sql')),
    title varchar(240) NOT NULL,
    draft_version bigint NOT NULL DEFAULT 0 CHECK (draft_version >= 0),
    data jsonb NOT NULL CHECK (jsonb_typeof(data)='object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id,kind)
);

CREATE TABLE lesson_fixture_revisions (
    id uuid PRIMARY KEY,
    fixture_id uuid NOT NULL,
    kind text NOT NULL,
    title varchar(240) NOT NULL,
    draft_version bigint NOT NULL,
    data jsonb NOT NULL CHECK (jsonb_typeof(data)='object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (fixture_id,kind) REFERENCES lesson_fixtures(id,kind),
    UNIQUE (fixture_id,draft_version)
);

CREATE TABLE lesson_fixture_draft_assets (
    fixture_id uuid NOT NULL REFERENCES lesson_fixtures(id) ON DELETE CASCADE,
    asset_id uuid NOT NULL REFERENCES lesson_assets(id),
    PRIMARY KEY (fixture_id,asset_id)
);
CREATE INDEX lesson_fixture_draft_assets_asset ON lesson_fixture_draft_assets(asset_id);

CREATE TABLE lesson_fixture_revision_assets (
    revision_id uuid NOT NULL REFERENCES lesson_fixture_revisions(id),
    asset_id uuid NOT NULL REFERENCES lesson_assets(id),
    PRIMARY KEY (revision_id,asset_id)
);
CREATE INDEX lesson_fixture_revision_assets_asset ON lesson_fixture_revision_assets(asset_id);

CREATE OR REPLACE VIEW lesson_referenced_assets AS
    SELECT asset_id FROM lesson_draft_assets
    UNION ALL SELECT asset_id FROM lesson_release_assets
    UNION ALL SELECT asset_id FROM lesson_author_preview_assets
    UNION ALL SELECT asset_id FROM lesson_fixture_draft_assets
    UNION ALL SELECT asset_id FROM lesson_fixture_revision_assets;
