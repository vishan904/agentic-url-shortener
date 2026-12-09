ALTER TABLE short_link ALTER COLUMN code TYPE varchar(32);
ALTER TABLE short_link ADD COLUMN expires_at timestamptz;
