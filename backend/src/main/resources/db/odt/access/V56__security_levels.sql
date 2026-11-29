-- Security levels (ADR-34): per project, a level restricts who sees an issue to its members, named as a project role,
-- a group, a user, or the reporter or the assignee of the issue. odt.issue.secure (set the level of an issue) joins
-- the catalogue, given to the role admin of every scheme.
CREATE TABLE odt_access.security_level (
    id          uuid          PRIMARY KEY,
    project_id  uuid          NOT NULL,
    name        varchar(60)   NOT NULL,
    description varchar(500),
    position    integer       NOT NULL,
    version     bigint        NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX ux_security_level_name ON odt_access.security_level (project_id, lower(name));

CREATE TABLE odt_access.security_level_member (
    level_id uuid          NOT NULL REFERENCES odt_access.security_level (id) ON DELETE CASCADE,
    kind     varchar(20)   NOT NULL CHECK (kind IN ('ROLE', 'GROUP', 'USER', 'REPORTER', 'ASSIGNEE')),
    value    varchar(150)  NOT NULL DEFAULT '',
    PRIMARY KEY (level_id, kind, value)
);

UPDATE odt_access.permission_scheme
SET admin = array_append(admin, 'odt.issue.secure')
WHERE NOT ('odt.issue.secure' = ANY (admin));
