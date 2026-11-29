-- Automation rules of a project (ADR-33): on an event of an issue, a CEL condition, then actions in order.
CREATE TABLE odt_automation.rule (
    id            uuid          PRIMARY KEY,
    tenant_id     varchar(64)   NOT NULL,
    project_id    uuid          NOT NULL,
    name          varchar(100)  NOT NULL,
    enabled       boolean       NOT NULL DEFAULT true,
    -- issue.created, issue.changed or comment.posted
    trigger       varchar(20)   NOT NULL CHECK (trigger IN ('issue.created', 'issue.changed', 'comment.posted')),
    -- For issue.changed: only when one of these fields changes; empty for any
    fields        text[]        NOT NULL DEFAULT '{}',
    condition_cel varchar(1000),
    -- [{"type": "transition", "status": "done"}, {"type": "comment", "text": "..."}...], at most 10
    actions       jsonb         NOT NULL,
    created_by    varchar(255)  NOT NULL,
    updated_at    timestamptz   NOT NULL,
    version       bigint        NOT NULL DEFAULT 0
);

CREATE INDEX ix_rule_project ON odt_automation.rule (project_id, trigger) WHERE enabled;
CREATE UNIQUE INDEX ux_rule_name ON odt_automation.rule (project_id, lower(name));

-- The runs of the rules, kept 30 days: what matched, what failed and why.
CREATE TABLE odt_automation.run (
    id        uuid          PRIMARY KEY,
    rule_id   uuid          NOT NULL REFERENCES odt_automation.rule (id) ON DELETE CASCADE,
    issue_id  uuid          NOT NULL,
    -- Who made the change that started the run
    actor     varchar(255)  NOT NULL,
    at        timestamptz   NOT NULL,
    outcome   varchar(10)   NOT NULL CHECK (outcome IN ('success', 'no-match', 'failed', 'skipped')),
    message   varchar(1000)
);

CREATE INDEX ix_run_rule ON odt_automation.run (rule_id, at DESC);
CREATE INDEX ix_run_issue ON odt_automation.run (issue_id, at DESC);
CREATE INDEX ix_run_at ON odt_automation.run (at);
