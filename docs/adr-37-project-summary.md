# ADR-37: The page of a project, a navigation bar and a Summary, as in Jira

Status: Accepted (30 November 2026; decided by the maintainer, each proposal of A to D accepted) — F5

## Context

In Jira a project (a «space») opens on a header with its name, a «…» menu, and a row of tabs that are its views:
Summary, List, Board, Backlog, Development, Forms, Timeline, Docs, Reports. The **Summary** is a dashboard of the
project at a glance:

- four indicators: completed, updated and created in the last 7 days, due in the next 7 days;
- **Status overview**: a donut of the issues by status, with the total in the middle;
- **Recent activity**: who changed what on which issue, newest first, by day;
- **Priority breakdown**: a bar per priority;
- **Types of work**: the share of each type, as a bar of percentage;
- **Team workload**: the share of the issues of each assignee, unassigned included;
- a filter by person above all of it.

OpenDevTrack has these views, but as separate screens with no common header:

- the list of projects opens `project-detail`, which is the settings of the project (General, Boards, Members…, ten
  tabs). The other views are reached from buttons in its General tab: Dashboard, Issues, Backlog, Webhooks;
- `issue-list`, `board`, `backlog` and `project-dashboard` (the reports of ADR-17 and ADR-36) each stand alone, and
  going from one to another goes back through the settings or the menu.

The data of the Summary is mostly in `odt_reporting.issue_state`: type, priority, status and category, assignee,
created and resolved day, security level. It lacks the day of the last update and the due date. The activity exists
per issue (`GET /api/issues/{key}/activity`), not per project.

Quadrava 0.37.0 has `tabs` (inside one screen, with no icons), `stats`, `chart` (bar, line, pie), `progress` (one bar),
`timeline` and the tables. It has no bar of links shared by several screens, no donut with its total in the middle
and no bar of percentage in a table cell.

## Decision

1. **A navigation bar of the project**, the same on each of its views: the name of the project, a «…» menu, and
   the tabs **Summary**, **List** (the issues of the project), **Board** (its boards), **Backlog**, **Reports** (today's
   dashboard). The current one is highlighted. The settings move to the «…» menu (Settings, Log, Webhooks), for
   those who may edit the project (question B).
2. **Opening a project goes to its Summary** (question A), from the list of projects, from the menu and from the key
   of a project anywhere. The settings stay where they are, one step away.
3. **A new screen `project-summary`** with the parts of Jira listed above. It reads two new APIs:
   - `GET /api/projects/{key}/reports/overview`: the four indicators and the counts by category and status, by
     priority, by type and by assignee, from `issue_state`. `issue_state` gets `updated_on` and `due_on` (migration and
     backfill). Same visibility as the other reports (ADR-34, #77), optionally for one assignee (the filter by person).
   - `GET /api/projects/{key}/activity?days=30`: the changes and comments of the issues of the project, newest first, in
     pages, only of the issues the user sees. It belongs to `audit`, next to the activity of an issue.
4. **What Quadrava lacks is asked of Quadrava**, and the Summary first uses what 0.37.0 has (question C):
   - **Q63**: a bar of links to screens with icons and the current one highlighted, defined once and shown on
     several screens. Until then, the bar is a row of `link` components repeated on each view.
   - **Q64**: a pie as a donut, with the total and a label in the middle. Until then, a pie with its legend.
   - **Q65**: a column of a table that shows a number as a bar of percentage, for Types of work and Team workload.
     Until then, the percentage as text.
   - **Q66**: a feed of the activity across items, with who, what and a link to the item, grouped by day, like the
     activity of an issue. Until then, `timeline`.
5. **Not now**: Forms, Docs and Timeline are Jira features OpenDevTrack does not have. Timeline (a Gantt of epics by
   start and due date) can be a later task. Development (branches, commits and pull requests of the whole project) is
   per issue today (ADR-35) and stays so (question B).

## Questions for the maintainer (each proposal accepted)

- **A. Where a project opens.** Proposal: on its Summary, as in Jira. Alternative: on the settings as today, with
  Summary as one more tab.
- **B. Which tabs.** Proposal: Summary, List, Board, Backlog and Reports, with the settings in «…». Alternative:
  Development too, as a list of the branches and pull requests of the project (a new API on ADR-35's data).
- **C. When.** Proposal: build it now with Quadrava 0.37.0 and the temporary solutions of point 4, and refine each
  part as Q63–Q66 are released. Alternative: ask Q63–Q66 first and build once they are released.
- **D. The filter by person.** Proposal: a choice of an assignee above the Summary (a `lookup` of the members), which
  narrows indicators and charts, not the activity. Alternative: no filter in the first version.

## Consequences

- A migration in `reporting` (`updated_on`, `due_on`) with its backfill; the overview in `Reports`; the activity of a
  project in `audit`, with a test of what a user outside a level does not see.
- The new screen, the bar on `issue-list`, `board`, `backlog`, `project-dashboard`; the list of projects opens the
  Summary; i18n en and it; the guide (a page on the Summary, the projects page updated), the API guide, the CHANGELOG.
- Four requests to Quadrava, each with its issue here.

## As built

- **The bar** is the bar of links `project` of the navigation (`tabBars`, Quadrava 0.38.0, Q63), under the title of
  `project-summary`, `issue-list`, `board`, `backlog`, `project-dashboard` and `project-detail` (the settings, where no
  tab is current): Summary, List, Board, Backlog and Reports, the current one underlined. Board opens the first board
  of the project, is current on every board (`currentBy: "screen"`) and is hidden when the project has none; on a
  board the key of the project comes from the board. «…» at the end of the bar (`more`, Quadrava 0.39.0, Q67)
  holds Settings, Administration log and Webhooks, for those who may edit the project; those two screens show the bar
  too, with «…» as the current item. The buttons the bar replaces are gone: «Backlog» and «Project and members» of the issues, «Issues» and
  «Project» of the backlog, «Dashboard», «Issues» and «Backlog» of the General tab.
- **List, Board and Backlog as in Jira** (2 December 2026): List is the search of the issues of the project, the
  query of Search starting as `project = KEY ORDER BY updated DESC` in a `serverDataTable` (columns that sort,
  filter and group; save as filter), not a fixed table. A board names its project in its parameters (`key`), so it
  reads the boards of the project and the project itself: a `menuButton` with its name lists the other boards and
  «New board», and the «…» of the bar shows on a board too. A project with no board shows Board all the same, on
  `project-boards`, which says so and offers «New board». The panel of the epics of the backlog, a quarter of its
  width, becomes the `menuButton` «Epic» above the query, as the Epic filter of Jira. The table of the sprints
  leaves the backlog for a tab of its own, **Sprints** (`sprint-list`), after Backlog; «New sprint» stays above the
  backlog too.
- **A project opens on its Summary** from the list of projects, after its creation and from the key of the project in
  every breadcrumb.
- **The API** is three calls, not two: a data source of Quadrava is one list or one object, so the indicators are
  `GET /api/projects/{key}/reports/overview` and the four charts read
  `GET /api/projects/{key}/reports/breakdown?by=status|priority|type|assignee`, each row a value, its count and its
  share in percent (every priority from the highest, the empty ones too; the unassigned issues with a blank assignee),
  and by status also the `category` of the status (`todo`, `in_progress`, `done`).
  Both take `assignee` (blank: nobody). The activity is `GET /api/projects/{key}/activity?days=30` (1 to 90): the last
  50 creations, changes of fields and comments of the issues the user sees, newest first; the values an issue was
  created with are not changes. Each row has the issue (`key`, `summary`, `status`), `author`, `at`, `kind`, the
  change (`field`, `from`, `to`) and, for a creation or a comment, `text` («created the issue», «commented»), in the
  language of the request: the feed of Quadrava draws every row that is not a change as a comment.
- **On Quadrava 0.38.0** the temporary solutions of point 4 are gone: Status overview is a ring with the total and
  «Work items» in the middle (`centerLabel`, Q64, #81); Types of work and Team workload show the share as a bar
  (`format: progress`, Q65, #82); Recent activity is a `comments` feed by day (`groupBy: day`), each row with its
  issue as a link and its status (`item`, Q66, #83), the changes in words («changed Status from To do to In
  progress»); the bar is defined once (Q63, #80). Still temporary: the unassigned row of Team workload has an empty
  assignee and a line under the table says so, as Quadrava has no translation key for an empty value.
- **Two columns of sections**, not a grid of five cells: a grid of Quadrava stretches the cells of a row to the
  tallest, so Status overview took the height of Recent activity. The grid has two cells, each a `box` column: Status
  overview, Priority breakdown, Types of work and Team workload on the left, Recent activity on the right (below them
  on a narrow screen). Past 600 pixels the rows of the feed scroll inside it (`maxHeight`, Quadrava 0.40.0, Q68, #87).
- **On Quadrava 0.41.0** the last temporary solution is gone: the unassigned row of Team workload reads «Unassigned»
  (`valueKeys` with `""`, Q69, #88), and the line under the table is removed. The slices of Status overview take the
  colour of the category of their status, grey for to do, the primary colour for in progress and green for done
  (`toneField` and `tones`, Q70, #89), as Jira does.
- Migration V65 (`updated_on`, `due_on` in `issue_state`); tests in `ReportingApiTest`.

## Options considered

- **Summary as a tab of `project-detail`.** One screen less, but the settings and the views stay mixed, and a member
  who may not edit the project would open a screen made of settings.
- **Reusing `project-dashboard` as the Summary.** It answers another question (how the sprints go, over time); Jira
  keeps the two apart, Summary and Reports.
