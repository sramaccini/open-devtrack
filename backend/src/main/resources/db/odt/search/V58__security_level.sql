-- The security level of the issue in its search document (ADR-34): every query keeps the issues without a level and
-- those of the levels of the user. Empty for every issue until one is given a level, so nothing is rebuilt.
ALTER TABLE odt_search.issue_doc ADD COLUMN security_level_id uuid;
