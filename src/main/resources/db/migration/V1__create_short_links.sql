CREATE TABLE short_link (
    code varchar(11) PRIMARY KEY,
    destination varchar(2048) NOT NULL,
    redirect_count bigint NOT NULL DEFAULT 0 CHECK (redirect_count >= 0)
);
