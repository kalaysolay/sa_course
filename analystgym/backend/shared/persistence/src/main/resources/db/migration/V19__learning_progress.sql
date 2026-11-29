CREATE TABLE learning_runs (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    course_id uuid NOT NULL REFERENCES lesson_courses(id),
    release_id uuid NOT NULL,
    sequence integer NOT NULL CHECK (sequence > 0),
    active boolean NOT NULL DEFAULT true,
    version bigint NOT NULL DEFAULT 0,
    started_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (release_id, course_id) REFERENCES lesson_releases(id,course_id),
    UNIQUE (owner_id,course_id,sequence)
);
CREATE UNIQUE INDEX learning_runs_active ON learning_runs (owner_id,course_id) WHERE active;
CREATE INDEX learning_runs_release_owner ON learning_runs(release_id,owner_id);

CREATE TABLE learning_lesson_read (
    run_id uuid NOT NULL REFERENCES learning_runs(id) ON DELETE CASCADE,
    lesson_id uuid NOT NULL,
    acknowledged boolean NOT NULL,
    PRIMARY KEY (run_id, lesson_id)
);

CREATE TABLE learning_drafts (
    run_id uuid NOT NULL REFERENCES learning_runs(id) ON DELETE CASCADE,
    lesson_revision_id uuid NOT NULL REFERENCES lesson_documents(id),
    placement_id uuid NOT NULL,
    version bigint NOT NULL CHECK (version > 0),
    payload jsonb NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (run_id,lesson_revision_id,placement_id)
);

CREATE TABLE learning_activity_checks (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES learning_runs(id) ON DELETE CASCADE,
    lesson_revision_id uuid NOT NULL REFERENCES lesson_documents(id),
    placement_id uuid NOT NULL,
    activity_revision_id uuid NOT NULL REFERENCES lesson_activity_revisions(id),
    outcome text NOT NULL CHECK (outcome IN ('passed','incorrect','technical_error')),
    submitted jsonb,
    result jsonb,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX learning_activity_checks_history ON learning_activity_checks(run_id,placement_id,created_at DESC,id);
CREATE INDEX learning_activity_checks_quota ON learning_activity_checks(run_id,created_at DESC);

CREATE TABLE learning_check_actors (
    owner_id uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE learning_completion_outbox (
    sequence bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    check_id uuid PRIMARY KEY REFERENCES learning_activity_checks(id) ON DELETE CASCADE,
    run_id uuid NOT NULL REFERENCES learning_runs(id) ON DELETE CASCADE,
    placement_id uuid NOT NULL,
    outcome text NOT NULL,
    occurred_at timestamptz NOT NULL,
    delivered_at timestamptz
);
CREATE INDEX learning_completion_pending ON learning_completion_outbox(sequence) WHERE delivered_at IS NULL;

CREATE TABLE learning_completion_inbox (
    check_id uuid PRIMARY KEY REFERENCES learning_activity_checks(id) ON DELETE CASCADE
);

CREATE TABLE learning_placement_progress (
    run_id uuid NOT NULL REFERENCES learning_runs(id) ON DELETE CASCADE,
    placement_id uuid NOT NULL,
    first_passed_at timestamptz,
    last_event_sequence bigint NOT NULL,
    last_check_id uuid NOT NULL REFERENCES learning_activity_checks(id) ON DELETE CASCADE,
    last_outcome text NOT NULL,
    PRIMARY KEY (run_id,placement_id)
);

CREATE TABLE learning_release_waivers (
    release_id uuid NOT NULL REFERENCES lesson_releases(id),
    placement_id uuid NOT NULL,
    reason text NOT NULL,
    actor_id uuid NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (release_id,placement_id)
);

ALTER TABLE lesson_author_previews ADD COLUMN document_revision_id uuid REFERENCES lesson_documents(id);

CREATE TABLE lesson_preview_checks (
    id uuid PRIMARY KEY,
    preview_id uuid NOT NULL REFERENCES lesson_author_previews(id) ON DELETE CASCADE,
    placement_id uuid NOT NULL,
    activity_revision_id uuid NOT NULL REFERENCES lesson_activity_revisions(id),
    outcome text NOT NULL CHECK (outcome IN ('passed','incorrect')),
    result jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX lesson_preview_checks_rate ON lesson_preview_checks(preview_id,created_at);
