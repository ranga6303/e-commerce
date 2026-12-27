-- V9 has no rotation lineage. Each existing session starts its own family.
ALTER TABLE auth_sessions ADD COLUMN family_id BINARY(16),
    ADD INDEX idx_auth_sessions_family (family_id, revoked_at);
UPDATE auth_sessions SET family_id = id;
ALTER TABLE auth_sessions MODIFY family_id BINARY(16) NOT NULL;
