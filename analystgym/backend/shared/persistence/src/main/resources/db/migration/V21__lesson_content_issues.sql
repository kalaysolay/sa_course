CREATE TABLE learning_content_issues (
    id uuid PRIMARY KEY,
    reporter_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    run_id uuid NOT NULL REFERENCES learning_runs(id) ON DELETE CASCADE,
    release_id uuid NOT NULL REFERENCES lesson_releases(id),
    lesson_id uuid NOT NULL,
    lesson_revision_id uuid NOT NULL REFERENCES lesson_documents(id),
    placement_id uuid NOT NULL,
    activity_revision_id uuid REFERENCES lesson_activity_revisions(id),
    check_id uuid REFERENCES learning_activity_checks(id) ON DELETE SET NULL,
    message text NOT NULL,
    attached_solution jsonb,
    status text NOT NULL DEFAULT 'new' CHECK (status IN ('new','resolved')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    resolved_at timestamptz,
    resolved_by uuid REFERENCES users(id) ON DELETE SET NULL,
    resolution text,
    CHECK ((status = 'resolved') = (resolved_at IS NOT NULL AND resolution IS NOT NULL))
);
CREATE INDEX learning_content_issues_quota ON learning_content_issues(reporter_id,created_at);
CREATE INDEX learning_content_issues_queue ON learning_content_issues(status,created_at DESC,id);
