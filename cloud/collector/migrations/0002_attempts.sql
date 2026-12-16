ALTER TABLE collector_state ADD COLUMN attempted_ms INTEGER;
ALTER TABLE collector_state ADD COLUMN succeeded_ms INTEGER;
ALTER TABLE collector_state ADD COLUMN result TEXT;
