-- The Summary of a project (ADR-37): each issue keeps the day of its last change and its due date, for the issues
-- updated in the last 7 days and those due in the next 7.

ALTER TABLE odt_reporting.issue_state ADD COLUMN updated_on date;
ALTER TABLE odt_reporting.issue_state ADD COLUMN due_on date;

UPDATE odt_reporting.issue_state s
SET updated_on = (i.updated_at AT TIME ZONE '${reporting_zone}')::date, due_on = i.due_on
FROM odt_issue.issue i
WHERE i.id = s.issue_id;
