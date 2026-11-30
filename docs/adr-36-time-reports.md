# ADR-36: Time reports, logged time per sprint and per person

Status: Accepted (30 November 2026; decided by the maintainer, each proposal of A to C accepted) — F5

## Context

ADR-30 brought time tracking: an original and a remaining estimate on each issue, and work logs (who, when, how
long) that add up to the time spent. It left reporting by time out: «it can be added on top of the work logs». This is
the rest of task T9 of the plan towards Jira.

Jira has two views of it. The **Time tracking report** of a sprint or a version lists its issues with their original
estimate, time spent and remaining estimate, and says whether the work is ahead of or behind the estimate. The
**timesheet** (Tempo and similar apps, or a JQL on `worklogAuthor` and `worklogDate`) shows the hours each person
logged per day or week.

OpenDevTrack has the dashboard of a project with five reports (ADR-17), read from `odt_reporting`, which ADR-34 and
#77 made count only what the user sees. ODQL already has `originalEstimate`, `remainingEstimate` and `timeSpent`, and
the search table their columns, so a list of issues with their times is a query away. What is missing is time by
period and by person.

## Decision

1. **Two new reports on the dashboard of a project** (question A):
   - **Time tracking** of a sprint (the active one, or one picked as for the burndown): the totals of the original
     estimates, of the time logged during the sprint on its issues and of the remaining estimates, and the issues
     with the three values, the largest gap first. «Over estimate» when spent plus remaining exceeds the original.
   - **Logged time**: the minutes logged per person per week, for the last 8 weeks, as a table with a total per row
     and per column.
2. **A read model in `reporting`** (question C): `odt_reporting.worklog_day` (project, issue, author, day in the zone
   of the reports, minutes, security level of the issue), written after the commit from the events of the work logs
   (`WorkLogged`, `WorkLogChanged`, `WorkLogDeleted`) and from the changes of the issue (its level, its project). A
   migration fills it from `odt_collaboration.worklog`.
3. **Who sees what** (question B): every member of the project sees both reports, as everyone who sees an issue sees
   its work logs. The rows follow ADR-34: the time of an issue one does not see is not counted.
4. **Personal data.** The minutes per author are personal data, as the work logs are: the erasure of a user (ADR-24,
   O13) turns the author into the pseudonym there too; nothing new to export, since the work logs are exported.
5. **The API**: `GET /api/projects/{key}/reports/time-tracking?sprint=` and `GET /api/projects/{key}/reports/logged-time`,
   in the OpenAPI document; the screen `project-dashboard` gets two cards, with i18n en/it.

## Questions for the maintainer (each proposal accepted)

- **A. Which reports.** Proposal: both, Time tracking of a sprint and Logged time per person and week. Alternative:
  only Time tracking, as the built-in report of Jira; the timesheet stays a search (`worklogAuthor` would then be an
  ODQL field to add).
- **B. Who sees the time per person.** Proposal: every member of the project, as the work logs are visible on the
  issues. Alternative: only the admins of the project and the leads of a team, as a timesheet is often treated as a
  matter of management.
- **C. Where it is computed.** Proposal: a read model in `reporting`, like the other reports, kept by events and
  filtered by level. Alternative: queries on `odt_collaboration.worklog` when the report opens: no new table, but a
  report that reads the tables of another module, which ADR-17 avoided, and the levels joined at every read.

## Consequences

- A migration in `reporting` with its backfill; the listeners of the work logs and of the issue in `ReportModel`.
- The guide of dashboards, the API guide, `docs/security/data.md` (the minutes per author) and the CHANGELOG.
- No change to the work logs or to their permissions.

## As built

- **Both reports are lists** the dashboard shows as tables with a totals row, in hours with two decimals (the API also
  gives the minutes): a screen of Quadrava has fixed columns, so a column per week is not possible. Logged time is a
  row per person and week with time logged, grouped by person with the total of each; grouped by week instead (the
  user picks it), it gives the total of each week. Time tracking gives, per issue, the time logged in all
  (`timeSpent`) and during the sprint (`timeSpentInSprint`), so «over estimate» compares the whole work with the
  original estimate; the totals of the sprint are the totals row.
- **`worklog_day` keeps only the work log** (issue, author, day, minutes): the project and the security level are read
  from `issue_state` at each report, so a change of level or a move of the issue needs nothing more, and the filter is
  that of the counts of #77 (`Seen.issues`): the work on an issue one sees only as its reporter or assignee counts too.
  The events `WorkLogged`, `WorkLogChanged` and `WorkLogDeleted` carry `author` and `startedAt`; `by` stays who
  made the change.
- **The issues of a sprint** are `odt_reporting.sprint_issue`: written at the start and rewritten at the completion
  from the events of the sprint, and in between kept by the changes of the plan of each issue, under the lock of the
  project. A sprint completed before V64 has the issues that ended it (done or carried, from `odt_agile.sprint_issue`).
- **The key and the summary** of the listed issues are read through `Issues` when the report opens, as the module
  `issue` gives them; the numbers are all from `odt_reporting`.
- Migration V64; tests in `ReportingApiTest`.

## Options considered

- **A report per person across projects** (my time this week). Useful, but it belongs to the dashboard of the user,
  not to a project; it can follow from the same read model.
- **Estimates by time unit other than minutes.** The reports show what ADR-30 shows: `2h 30m`, with the working day
  of the installation.
