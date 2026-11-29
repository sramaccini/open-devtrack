-- What the search knows of the Development panel of an issue (ADR-35): branch, commit, pr-open, pr-merged.
ALTER TABLE odt_search.issue_doc ADD COLUMN development text[] NOT NULL DEFAULT '{}';
