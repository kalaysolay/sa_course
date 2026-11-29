-- Сохранённая сервером основа сброса. Клиент не может подменить её новой командой.
ALTER TABLE lab_sessions ADD COLUMN provision_payload jsonb;

CREATE INDEX lab_jobs_record_window ON lab_jobs(created_at);
CREATE INDEX lab_jobs_details_expiry ON lab_jobs(created_at,id)
    WHERE (payload IS NOT NULL OR result IS NOT NULL)
      AND status NOT IN ('queued','running');
