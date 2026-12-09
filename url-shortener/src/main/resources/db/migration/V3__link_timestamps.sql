ALTER TABLE short_link ADD COLUMN created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE short_link ADD COLUMN last_accessed_at timestamptz;
