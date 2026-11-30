-- Time reports (ADR-36): the estimates of each issue, the work logs by day, and the issues of each sprint, so the
-- reports Time tracking and Logged time read only odt_reporting.

ALTER TABLE odt_reporting.issue_state ADD COLUMN original_estimate integer;
ALTER TABLE odt_reporting.issue_state ADD COLUMN remaining_estimate integer;

UPDATE odt_reporting.issue_state s
SET original_estimate = i.original_estimate, remaining_estimate = i.remaining_estimate
FROM odt_issue.issue i
WHERE i.id = s.issue_id;

-- One row per work log: its issue, its author, its day in the zone of the reports, its minutes. The project and the
-- security level are those of the issue in issue_state, read with it.
CREATE TABLE odt_reporting.worklog_day (
    worklog_id uuid         PRIMARY KEY,
    issue_id   uuid         NOT NULL,
    author     varchar(150) NOT NULL,
    day        date         NOT NULL,
    minutes    integer      NOT NULL
);

CREATE INDEX ix_worklog_day_issue ON odt_reporting.worklog_day (issue_id, day);

INSERT INTO odt_reporting.worklog_day (worklog_id, issue_id, author, day, minutes)
SELECT w.id, w.issue_id, w.author, (w.started_at AT TIME ZONE '${reporting_zone}')::date, w.minutes
FROM odt_collaboration.worklog w;

-- The issues of each sprint from its start: those of the active sprint as they come and go, those of a completed one
-- as they were at its completion.
CREATE TABLE odt_reporting.sprint_issue (
    sprint_id uuid NOT NULL,
    issue_id  uuid NOT NULL,
    PRIMARY KEY (sprint_id, issue_id)
);

CREATE INDEX ix_sprint_issue_issue ON odt_reporting.sprint_issue (issue_id);

INSERT INTO odt_reporting.sprint_issue (sprint_id, issue_id)
SELECT DISTINCT h.sprint_id, h.issue_id
FROM odt_agile.sprint_issue h
JOIN odt_reporting.sprint_result r ON r.sprint_id = h.sprint_id
WHERE (r.completed_at IS NULL AND h.removed_at IS NULL)
   OR (r.completed_at IS NOT NULL AND h.outcome IN ('done', 'carried'));
