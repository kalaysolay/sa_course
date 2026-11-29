-- Только подтверждённый независимым рантаймом эталон разрешает публикацию.
CREATE TABLE lesson_rest_verifications (
    activity_revision_id uuid PRIMARY KEY REFERENCES lesson_activity_revisions(id),
    operation_id uuid NOT NULL UNIQUE REFERENCES lab_jobs(id),
    verified_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE lab_jobs DROP CONSTRAINT lab_jobs_kind_check;
ALTER TABLE lab_jobs ADD CHECK (kind IN ('provision','execute','check','reset','close','expire','rest_preflight'));
