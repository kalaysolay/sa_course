CREATE TABLE lab_resources (
    kind text PRIMARY KEY CHECK (kind IN ('rest','sql')),
    resource_epoch bigint NOT NULL DEFAULT 1 CHECK (resource_epoch > 0),
    supervisor_seen_at timestamptz,
    online boolean NOT NULL DEFAULT false,
    invalidated boolean NOT NULL DEFAULT false
);
INSERT INTO lab_resources(kind) VALUES ('rest'),('sql');

CREATE TABLE lab_admission_lock (singleton boolean PRIMARY KEY CHECK (singleton));
INSERT INTO lab_admission_lock(singleton) VALUES (true);

CREATE TABLE lab_sessions (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES users(id),
    context_id uuid NOT NULL,
    lesson_revision_id uuid NOT NULL REFERENCES lesson_documents(id),
    placement_id uuid NOT NULL,
    activity_revision_id uuid NOT NULL REFERENCES lesson_activity_revisions(id),
    kind text NOT NULL REFERENCES lab_resources(kind),
    purpose text NOT NULL CHECK (purpose IN ('learner','preview')),
    epoch bigint NOT NULL DEFAULT 1 CHECK (epoch > 0),
    resource_epoch bigint NOT NULL CHECK (resource_epoch > 0),
    status text NOT NULL CHECK (status IN ('creating','ready','resetting','stopping','needs_recovery','expired','failed','closed')),
    version bigint NOT NULL DEFAULT 0,
    idle_until timestamptz NOT NULL,
    absolute_until timestamptz NOT NULL,
    last_accepted_operation_id uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (idle_until <= absolute_until)
);
CREATE UNIQUE INDEX lab_sessions_live ON lab_sessions(owner_id,context_id,lesson_revision_id,placement_id,purpose)
    WHERE status NOT IN ('expired','failed','closed');
CREATE INDEX lab_sessions_owner ON lab_sessions(owner_id,created_at);
CREATE INDEX lab_sessions_resource ON lab_sessions(kind,resource_epoch,status,idle_until);

CREATE TABLE lab_jobs (
    id uuid PRIMARY KEY,
    sequence bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    session_id uuid NOT NULL REFERENCES lab_sessions(id),
    owner_id uuid NOT NULL REFERENCES users(id),
    session_epoch bigint NOT NULL,
    resource_epoch bigint NOT NULL,
    kind text NOT NULL CHECK (kind IN ('provision','execute','check','reset','close','expire')),
    may_write boolean NOT NULL,
    payload jsonb,
    status text NOT NULL CHECK (status IN ('queued','running','succeeded','rejected','failed','timed_out','cancelled','outcome_unknown')),
    queue_deadline timestamptz NOT NULL,
    started_at timestamptz,
    execution_deadline timestamptz,
    execution_budget_ms integer NOT NULL CHECK (execution_budget_ms > 0),
    lease_id uuid,
    lease_until timestamptz,
    stop_reason text,
    stop_confirmed boolean NOT NULL DEFAULT false,
    stopped_at timestamptz,
    result jsonb,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (NOT stop_confirmed OR stopped_at IS NOT NULL)
);
CREATE UNIQUE INDEX lab_jobs_running ON lab_jobs(session_id) WHERE status='running';
CREATE INDEX lab_jobs_queued ON lab_jobs(sequence) WHERE status='queued';
CREATE INDEX lab_jobs_stop ON lab_jobs(execution_deadline) WHERE status='running';
CREATE INDEX lab_jobs_owner_history ON lab_jobs(owner_id,created_at DESC);
CREATE INDEX lab_jobs_session ON lab_jobs(session_id,sequence);
