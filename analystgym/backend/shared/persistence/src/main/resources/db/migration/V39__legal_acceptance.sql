-- Какую редакцию документов и когда принял человек. У прежних записей остаётся NULL:
-- они сделаны, когда оферта и согласие были черновиками, и задним числом ничего не приписываем.
ALTER TABLE users ADD COLUMN legal_version TEXT;
ALTER TABLE users ADD COLUMN legal_accepted_at TIMESTAMPTZ;
ALTER TABLE waitlist ADD COLUMN consent_version TEXT;
ALTER TABLE waitlist ADD COLUMN consent_at TIMESTAMPTZ;
