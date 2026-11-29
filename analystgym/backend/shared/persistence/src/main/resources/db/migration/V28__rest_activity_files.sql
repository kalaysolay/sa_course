-- Отдельные ссылки удерживают файлы starter и закрытого эталона после правок курса.
CREATE TABLE lesson_activity_draft_assets (
    activity_id uuid NOT NULL REFERENCES lesson_activities(id) ON DELETE CASCADE,
    asset_id uuid NOT NULL REFERENCES lesson_assets(id),
    PRIMARY KEY (activity_id,asset_id)
);
CREATE INDEX lesson_activity_draft_assets_asset ON lesson_activity_draft_assets(asset_id);

CREATE TABLE lesson_activity_revision_assets (
    revision_id uuid NOT NULL REFERENCES lesson_activity_revisions(id),
    asset_id uuid NOT NULL REFERENCES lesson_assets(id),
    PRIMARY KEY (revision_id,asset_id)
);
CREATE INDEX lesson_activity_revision_assets_asset ON lesson_activity_revision_assets(asset_id);

CREATE OR REPLACE VIEW lesson_referenced_assets AS
    SELECT asset_id FROM lesson_draft_assets
    UNION ALL SELECT asset_id FROM lesson_release_assets
    UNION ALL SELECT asset_id FROM lesson_author_preview_assets
    UNION ALL SELECT asset_id FROM lesson_fixture_draft_assets
    UNION ALL SELECT asset_id FROM lesson_fixture_revision_assets
    UNION ALL SELECT asset_id FROM lesson_activity_draft_assets
    UNION ALL SELECT asset_id FROM lesson_activity_revision_assets;
