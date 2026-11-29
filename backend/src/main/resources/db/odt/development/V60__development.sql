-- The Development panel (ADR-35): repositories of the code hosts connected to a project by an inbound webhook, and the
-- branches, commits and pull requests whose names name an issue of the project. Text from outside, shown as text.
CREATE TABLE odt_development.connection (
    id             uuid          PRIMARY KEY,
    tenant_id      varchar(64)   NOT NULL,
    project_id     uuid          NOT NULL,
    -- github, gitlab or gitea (Gitea and Forgejo)
    provider       varchar(10)   NOT NULL CHECK (provider IN ('github', 'gitlab', 'gitea')),
    repository_url varchar(500)  NOT NULL,
    -- Generated, shown once, sealed as the secrets of the webhooks (ADR-23)
    secret         varchar(500)  NOT NULL,
    created_by     varchar(255)  NOT NULL,
    created_at     timestamptz   NOT NULL
);

CREATE INDEX ix_connection_project ON odt_development.connection (project_id);
CREATE UNIQUE INDEX ux_connection_repository ON odt_development.connection (project_id, lower(repository_url));

CREATE TABLE odt_development.branch (
    issue_id      uuid          NOT NULL,
    connection_id uuid          NOT NULL REFERENCES odt_development.connection (id) ON DELETE CASCADE,
    name          varchar(255)  NOT NULL,
    url           varchar(1000),
    deleted       boolean       NOT NULL DEFAULT false,
    updated_at    timestamptz   NOT NULL,
    PRIMARY KEY (issue_id, connection_id, name)
);

CREATE TABLE odt_development.commit (
    issue_id      uuid          NOT NULL,
    connection_id uuid          NOT NULL REFERENCES odt_development.connection (id) ON DELETE CASCADE,
    sha           varchar(64)   NOT NULL,
    -- The first line of the message, at most 200 characters
    message       varchar(200)  NOT NULL,
    -- The name the host sends, never an email
    author        varchar(255),
    url           varchar(1000),
    at            timestamptz   NOT NULL,
    PRIMARY KEY (issue_id, connection_id, sha)
);

CREATE INDEX ix_commit_issue ON odt_development.commit (issue_id, at DESC);

CREATE TABLE odt_development.pull_request (
    issue_id      uuid          NOT NULL,
    connection_id uuid          NOT NULL REFERENCES odt_development.connection (id) ON DELETE CASCADE,
    number        bigint        NOT NULL,
    title         varchar(500)  NOT NULL,
    state         varchar(10)   NOT NULL CHECK (state IN ('open', 'merged', 'closed', 'draft')),
    url           varchar(1000),
    updated_at    timestamptz   NOT NULL,
    PRIMARY KEY (issue_id, connection_id, number)
);

CREATE INDEX ix_branch_connection ON odt_development.branch (connection_id);
CREATE INDEX ix_pull_request_connection ON odt_development.pull_request (connection_id);
