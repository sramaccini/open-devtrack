-- Whether the issue is archived (ADR-39), for the ODQL field archived: a query that does not name it leaves these out.
-- Written by the listeners as the other fields; no issue is archived before this version.
ALTER TABLE odt_search.issue_doc
    ADD COLUMN archived boolean NOT NULL DEFAULT false;

CREATE INDEX ix_doc_archived ON odt_search.issue_doc (project_id) WHERE archived;
