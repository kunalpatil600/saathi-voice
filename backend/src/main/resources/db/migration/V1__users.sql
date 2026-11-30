-- Users who can log in to Saathi. There is no self-registration: rows are created by
-- the `create-user` command (see backend/README.md). Keep this table small for now.
CREATE TABLE users (
    id            uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    email         text        NOT NULL,
    password_hash text        NOT NULL,   -- Argon2id, PHC string format ($argon2id$v=19$m=...,t=...,p=...$salt$hash)
    display_name  text,
    created_at    timestamptz NOT NULL DEFAULT now()
);

-- Emails are unique regardless of case; the app and the backend also store/compare them lowercased.
CREATE UNIQUE INDEX users_email_lower_key ON users (lower(email));
