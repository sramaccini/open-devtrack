-- The reports count only what the user sees (ADR-34). An issue keeps its security level and its reporter, so the
-- counts read from issue_state filter as the search does. The snapshots and the sprint results are totals: next to
-- them, the part of each total that comes from the issues of each level, so a report takes away the parts of the
-- levels the user is not in. The issues one sees only as reporter or assignee are not in those totals for them.

ALTER TABLE odt_reporting.issue_state ADD COLUMN security_level_id uuid;
ALTER TABLE odt_reporting.issue_state ADD COLUMN reporter varchar(150);

UPDATE odt_reporting.issue_state s
SET security_level_id = i.security_level_id, reporter = i.reporter
FROM odt_issue.issue i
WHERE i.id = s.issue_id;

CREATE INDEX ix_issue_state_level ON odt_reporting.issue_state (project_id, security_level_id)
    WHERE security_level_id IS NOT NULL;

-- The part of a row of daily_snapshot that comes from the issues of one level.
CREATE TABLE odt_reporting.daily_snapshot_level (
    project_id        uuid NOT NULL,
    sprint_id         uuid,
    day               date NOT NULL,
    security_level_id uuid NOT NULL,
    todo              int  NOT NULL,
    in_progress       int  NOT NULL,
    done              int  NOT NULL,
    remaining_points  int  NOT NULL,
    CONSTRAINT uq_daily_snapshot_level UNIQUE NULLS NOT DISTINCT (project_id, sprint_id, day, security_level_id)
);

-- The part of a row of sprint_result that comes from the issues of one level.
CREATE TABLE odt_reporting.sprint_result_level (
    sprint_id         uuid NOT NULL,
    security_level_id uuid NOT NULL,
    committed_points  int  NOT NULL,
    done_points       int,
    carried_points    int,
    PRIMARY KEY (sprint_id, security_level_id)
);

-- From the existing data, with the level the issues have now (the history of a level is not kept).
INSERT INTO odt_reporting.sprint_result_level (sprint_id, security_level_id, committed_points, done_points,
                                               carried_points)
SELECT r.sprint_id, i.security_level_id,
       coalesce(sum(h.points) FILTER (WHERE h.added_at = s.started_at), 0),
       CASE WHEN r.completed_at IS NOT NULL THEN coalesce(sum(h.points) FILTER (WHERE h.outcome = 'done'), 0) END,
       CASE WHEN r.completed_at IS NOT NULL THEN coalesce(sum(h.points) FILTER (WHERE h.outcome = 'carried'), 0) END
FROM odt_reporting.sprint_result r
JOIN odt_agile.sprint s ON s.id = r.sprint_id
JOIN odt_agile.sprint_issue h ON h.sprint_id = r.sprint_id
JOIN odt_issue.issue i ON i.id = h.issue_id
WHERE i.security_level_id IS NOT NULL
GROUP BY r.sprint_id, i.security_level_id, r.completed_at;

-- The parts of the days of the snapshots already written, from the days of issue_state as V17 did: the last 30 days
-- of each project and the days of the active sprints.
INSERT INTO odt_reporting.daily_snapshot_level (project_id, sprint_id, day, security_level_id, todo, in_progress, done,
                                                remaining_points)
SELECT n.project_id, NULL, n.day, s.security_level_id,
       count(*) FILTER (WHERE s.created_on <= n.day AND (s.started_on IS NULL OR s.started_on > n.day)
                              AND (s.resolved_on IS NULL OR s.resolved_on > n.day)),
       count(*) FILTER (WHERE s.started_on <= n.day AND (s.resolved_on IS NULL OR s.resolved_on > n.day)),
       count(*) FILTER (WHERE s.resolved_on <= n.day),
       coalesce(sum(s.points) FILTER (WHERE s.created_on <= n.day AND (s.resolved_on IS NULL OR s.resolved_on > n.day)), 0)
FROM odt_reporting.daily_snapshot n
JOIN odt_reporting.issue_state s ON s.project_id = n.project_id AND s.security_level_id IS NOT NULL
WHERE n.sprint_id IS NULL AND n.day >= (now() AT TIME ZONE '${reporting_zone}')::date - 29
GROUP BY n.project_id, n.day, s.security_level_id;

INSERT INTO odt_reporting.daily_snapshot_level (project_id, sprint_id, day, security_level_id, todo, in_progress, done,
                                                remaining_points)
SELECT n.project_id, n.sprint_id, n.day, s.security_level_id,
       count(*) FILTER (WHERE (s.started_on IS NULL OR s.started_on > n.day) AND (s.resolved_on IS NULL OR s.resolved_on > n.day)),
       count(*) FILTER (WHERE s.started_on <= n.day AND (s.resolved_on IS NULL OR s.resolved_on > n.day)),
       count(*) FILTER (WHERE s.resolved_on <= n.day),
       coalesce(sum(s.points) FILTER (WHERE s.resolved_on IS NULL OR s.resolved_on > n.day), 0)
FROM odt_reporting.daily_snapshot n
JOIN odt_reporting.sprint_result r ON r.sprint_id = n.sprint_id AND r.completed_at IS NULL
JOIN odt_reporting.issue_state s ON s.sprint_id = n.sprint_id AND s.security_level_id IS NOT NULL
GROUP BY n.project_id, n.sprint_id, n.day, s.security_level_id;
