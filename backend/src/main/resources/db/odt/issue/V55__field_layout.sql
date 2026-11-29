-- The layout of the fields per project and issue type (ADR-32): the optional system fields hidden or required, the
-- custom fields of the type in their order (NULL: every field of the project, in its order; empty: none) and the
-- template of the description. A type without a row shows every field, as before.
CREATE TABLE odt_issue.field_layout (
    project_id  uuid          NOT NULL,
    issue_type  varchar(20)   NOT NULL CHECK (issue_type IN ('TASK', 'BUG', 'STORY', 'EPIC', 'SUBTASK')),
    hidden      text[]        NOT NULL DEFAULT '{}',
    required    text[]        NOT NULL DEFAULT '{}',
    custom      text[],
    template    varchar(10000),
    version     bigint        NOT NULL DEFAULT 0,
    PRIMARY KEY (project_id, issue_type)
);
