-- The security level of an issue (ADR-34): a level of access by its identifier, without a foreign key across modules;
-- empty for every member of the project. A level in use is not deleted.
ALTER TABLE odt_issue.issue ADD COLUMN security_level_id uuid;

CREATE INDEX ix_issue_security_level ON odt_issue.issue (security_level_id) WHERE security_level_id IS NOT NULL;
