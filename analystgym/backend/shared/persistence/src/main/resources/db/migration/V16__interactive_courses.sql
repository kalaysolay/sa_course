CREATE TABLE lesson_courses (
    id uuid PRIMARY KEY,
    slug varchar(120) NOT NULL UNIQUE,
    title varchar(240) NOT NULL,
    description text NOT NULL,
    audience text NOT NULL,
    outcomes jsonb NOT NULL,
    draft_version bigint NOT NULL DEFAULT 0 CHECK (draft_version >= 0),
    current_release_id uuid,
    archived boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE lesson_course_addresses (
    slug varchar(120) PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES lesson_courses(id)
);

CREATE TABLE lesson_modules (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES lesson_courses(id),
    title varchar(240) NOT NULL,
    position integer NOT NULL CHECK (position >= 0),
    UNIQUE (id, course_id),
    UNIQUE (course_id, position) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE lesson_documents (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES lesson_courses(id),
    lesson_id uuid NOT NULL,
    document jsonb NOT NULL,
    UNIQUE (id, course_id, lesson_id)
);

CREATE TABLE lesson_program_entries (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES lesson_courses(id),
    module_id uuid NOT NULL,
    title varchar(240) NOT NULL,
    objective text NOT NULL,
    duration_minutes integer NOT NULL CHECK (duration_minutes > 0),
    preview boolean NOT NULL,
    position integer NOT NULL CHECK (position >= 0),
    document_id uuid NOT NULL,
    FOREIGN KEY (module_id, course_id) REFERENCES lesson_modules(id, course_id),
    FOREIGN KEY (document_id, course_id, id) REFERENCES lesson_documents(id, course_id, lesson_id),
    UNIQUE (module_id, position) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE lesson_releases (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES lesson_courses(id),
    number bigint NOT NULL CHECK (number > 0),
    manifest jsonb NOT NULL,
    created_by uuid NOT NULL REFERENCES users(id),
    published_at timestamptz NOT NULL DEFAULT now(),
    withdrawn_at timestamptz,
    withdrawal_reason text,
    UNIQUE (course_id, number),
    UNIQUE (id, course_id)
);

ALTER TABLE lesson_courses ADD FOREIGN KEY (current_release_id, id) REFERENCES lesson_releases(id, course_id);

CREATE TABLE lesson_release_assets (
    release_id uuid NOT NULL REFERENCES lesson_releases(id),
    asset_id uuid NOT NULL,
    preview boolean NOT NULL,
    PRIMARY KEY (release_id, asset_id)
);
CREATE INDEX lesson_release_assets_asset_idx ON lesson_release_assets(asset_id);

CREATE TABLE lesson_preflights (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES lesson_courses(id),
    draft_version bigint NOT NULL,
    snapshot_hash text NOT NULL,
    field_errors jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE lesson_author_previews (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES lesson_courses(id),
    owner_id uuid NOT NULL REFERENCES users(id),
    snapshot jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE lesson_command_receipts (
    owner_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    scope text NOT NULL,
    command_key uuid NOT NULL,
    body_hash text NOT NULL,
    response jsonb,
    PRIMARY KEY (owner_id, scope, command_key)
);
