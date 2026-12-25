-- ddl-auto=update adds columns but never relaxes a constraint. Commits received from
-- GitHub can have an author without an account here, so user_id must accept null.
-- Safe to repeat, and does nothing on a new database.
ALTER TABLE IF EXISTS commits ALTER COLUMN user_id DROP NOT NULL;
