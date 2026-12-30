-- Archived issues (ADR-39, point 7): the reports of what happened count them, those of what there is now leave them out.
-- No issue is archived yet, so the rows there are need no value.

ALTER TABLE odt_reporting.issue_state ADD COLUMN archived boolean NOT NULL DEFAULT false;
