-- Этот маркер создаётся только при инициализации отдельного экземпляра postgres-labs.
DO $guard$
BEGIN
    IF current_database() <> 'analystgym_labs' OR current_user <> 'labs_control'
        OR current_setting('server_version_num')::integer NOT BETWEEN 160000 AND 169999
        OR EXISTS (SELECT FROM pg_database WHERE datname NOT IN ('analystgym_labs','postgres','template0','template1'))
    THEN
        RAISE EXCEPTION 'Инициализация разрешена только в выделенном PostgreSQL 16 postgres-labs';
    END IF;
END;
$guard$;

-- Роли рабочих областей получают CONNECT к учебной БД явным GRANT.
REVOKE ALL ON DATABASE analystgym_labs FROM PUBLIC;
REVOKE ALL ON DATABASE postgres, template0, template1 FROM PUBLIC;
REVOKE ALL ON SCHEMA public FROM PUBLIC;

CREATE SCHEMA labs_control_guard AUTHORIZATION labs_control;
CREATE TABLE labs_control_guard.configuration (
    singleton boolean PRIMARY KEY CHECK (singleton),
    version integer NOT NULL CHECK (version = 1)
);
INSERT INTO labs_control_guard.configuration VALUES (true, 1);

CREATE TABLE labs_control_guard.workspaces (
    name text PRIMARY KEY,
    resource_epoch bigint NOT NULL CHECK (resource_epoch >= 1),
    fixture_revision uuid NOT NULL,
    capability text NOT NULL CHECK (capability IN ('QUERY','DATA_CHANGE','CREATE_TABLE')),
    role_oid oid NOT NULL,
    schema_oid oid NOT NULL
);
REVOKE ALL ON SCHEMA labs_control_guard FROM PUBLIC;
REVOKE ALL ON ALL TABLES IN SCHEMA labs_control_guard FROM PUBLIC;
