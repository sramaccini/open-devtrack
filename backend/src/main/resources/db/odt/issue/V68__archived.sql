-- Archived issues (ADR-39): a mark on the issue, not a status. archived_with is the parent a subtask was archived with,
-- empty when it was archived on its own, so that the restore of the parent brings back only those; the three columns
-- are filled and emptied together by the module.
ALTER TABLE odt_issue.issue
    ADD COLUMN archived_at   timestamptz,
    ADD COLUMN archived_by   varchar(150),
    ADD COLUMN archived_with uuid REFERENCES odt_issue.issue (id) ON DELETE SET NULL;

CREATE INDEX ix_issue_archived ON odt_issue.issue (project_id) WHERE archived_at IS NOT NULL;
CREATE INDEX ix_issue_archived_with ON odt_issue.issue (archived_with) WHERE archived_with IS NOT NULL;
