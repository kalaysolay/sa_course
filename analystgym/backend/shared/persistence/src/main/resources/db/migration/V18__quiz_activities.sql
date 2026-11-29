-- Библиотечный черновик меняется независимо от курса. Каждая сохранённая
-- редакция теста имеет отдельный UUID и закрепляет закрытые правила проверки.
CREATE TABLE lesson_activities (
    id uuid PRIMARY KEY,
    kind text NOT NULL CHECK (kind IN ('quiz', 'rest', 'sql')),
    draft_version bigint NOT NULL DEFAULT 0 CHECK (draft_version >= 0),
    author_config jsonb NOT NULL CHECK (jsonb_typeof(author_config) = 'object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, kind)
);

CREATE TABLE lesson_activity_revisions (
    id uuid PRIMARY KEY,
    activity_id uuid NOT NULL,
    kind text NOT NULL,
    draft_version bigint NOT NULL CHECK (draft_version >= 0),
    author_config jsonb NOT NULL CHECK (jsonb_typeof(author_config) = 'object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (activity_id, kind) REFERENCES lesson_activities (id, kind),
    UNIQUE (activity_id, draft_version)
);
