# Changelog

What changes in each release of OpenDevTrack, for those who install and use it. The format is
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and from 1.0 the versions follow
[Semantic Versioning](https://semver.org/): within 1.x, no public path or field of the API is removed or renamed
([docs/api.md](docs/api.md)), and every release upgrades from the one before ([docs/release.md](docs/release.md)).
The entries are written by hand at each release from the commits ([docs/release.md](docs/release.md)).

## [Unreleased]

## [1.0.0-rc.28] - 2026-12-30

### Added

- **Archive issues**: «Archive» in the «…» of an issue takes it off the boards, the backlog, the lists and the default
  search, and makes it read-only, without deleting anything; the confirmation says what goes with it (its subtasks, the
  sprint it leaves). Its page says who archived it and when, and «Restore» brings it back. «Archived issues», in the «…»
  of the bar of a project, finds them again, for every member ([docs/guide/issues.md](docs/guide/issues.md#archive)).
  The admins of a project archive, with the new permission `odt.issue.archive`.
- **Archived issues in the API**: `POST /api/issues/{key}/archive` and `/restore`; an issue has `archived`, and
  `archivedAt` and `archivedBy` when it is archived, and ODQL has the field `archived`
  ([docs/guide/search.md](docs/guide/search.md)). The parent, the children and the links of an issue have `archived`
  too; the list of the issues of a project takes `archived` and leaves archived issues out without it; the children of an
  issue answer `archivedKeys`; `_perm` of an issue has `archive`, `restore` and `watchers`; the JSON export has
  `archived`, `archivedAt` and `archivedBy` ([docs/api.md](docs/api.md)). A search can be asked with `activeOnly`, which
  leaves archived issues out whatever the query says, and its rows have `archived` and `parentLabel`, the key of the
  parent with «Archived» beside it when it is. An archived subtask has `restoreParentFirst` when its parent is archived
  too. An archive and a restore are a change of the field `archived` in the history of the issue and in the activity of
  the project, whose rows have `archived`, and a webhook may ask for the events `issue.archived` and `issue.restored`.
  The notification settings have the row «Archived or restored: an issue you follow»
  ([docs/guide/notifications.md](docs/guide/notifications.md)).

### Changed

- **A query that does not name `archived`** finds active issues only, also a saved filter, the filter of a board and the
  counts of the dashboard: with nothing archived yet, they find what they found before.

### Fixed

- **Completing a sprint** counts as done every issue of the sprint that is done. One that who completes the sprint could
  not see (a security level), or one beyond the first 2,000 issues of the project, was counted as carried over: its
  points were missing from the velocity, and it went back to the backlog or to the next sprint.
- **Security levels**: a parent, or an issue or epic of the epics panel, that the user does not see for its security level
  is refused with the same answer as a key that does not exist.
- **Changes at the same moment**: an issue created, cloned or given a parent while somebody else changes that parent, or
  the issue being cloned, takes it as the other change leaves it: a subtask always has the security level of its parent,
  and a parent is always of the same project. A link or a vote for an issue that is moving to another project, or being
  deleted, asks to load the page again.
- **Removing a status, or giving a type another workflow**, moves every issue out of the statuses that go, also one that
  enters them at the same moment: such an issue could stay in a status that its workflow no longer had.
- **Time tracking** of a sprint lists only issues of the project: one moved to another project is no longer in the report
  of the sprint it was in, and its time is in the reports of the project it is in.

### Upgrading

- **The role admin of every permission scheme gets `odt.issue.archive`** (a migration): the admins of the projects
  archive and restore their issues. To keep it from them, or to give it to another role, change the schemes in
  Administration › Permission schemes.

## [1.0.0-rc.27] - 2026-12-30

### Changed

- **The sample projects** of the local stack and of the demo have statuses of their own, with names, transitions and board
  columns ([stack/README.md](stack/README.md)). Those already there do not change.
- **The suggestions of the search** show a status that your projects call differently once, with all its names, and go on
  inside quotes after a space ([docs/guide/search.md](docs/guide/search.md)).
- **The actions of a row of the backlog** are in the menu «⋯» of the row, where four buttons did not fit in the window
  ([docs/guide/boards.md](docs/guide/boards.md)). «Remove» of a linked work item is in the menu of its row too.
- **The statuses in the recent activity** of the Summary have the colour of their category, as in the tables.
- **Quadrava 0.45.0** (was 0.44.0): the runtime image and the CLI.

### Fixed

- **Two changes of a plan at the same moment** no longer end in an error: story points saved while the sprint of the
  issue is completed or removed, or while the issue moves to a sprint, alone or with others.
- **A status that does not exist is refused in the search**, as a team or a sprint is, where it found nothing without a
  reason: a wrong word, a status that was removed, or an old name. A saved filter or the filter of a board that names one
  now says so; to mend it, write the code or the new name ([docs/guide/search.md](docs/guide/search.md)).
- **The search is faster** for who sees many projects: it asked the data base something for each of them
  ([docs/search-load.md](docs/search-load.md)).
- **A transition from every status** is no longer offered, nor accepted, in the status it leads to.
- **The history of an issue** reads the links as the page does, in the language of the user: «relates to WEB-2», not
  `relates WEB-2`. In the API `fromLabel` and `toLabel` are there for the links too, and each row of the activity of a
  project has the `category` of its issue.
- **The administration log** has the names of the statuses that a transition joins and of the one the issues of a removed
  status went to (`fromName`, `toName`, `movedToName`).
- **A status whose code reads as another status** is refused also without a name: `fatta` beside the Italian «Fatta».
- **A long name of a status** no longer widens the tables: it is shortened, and whole in the tooltip.
- **The graph of a wide workflow** opens with the current status in view.
- **A window that opens** no longer takes the focus from the field where you are already writing.
- **The workflow editor**: after «New transition», or «Save» on the workflow, «Edit» on a status no longer says that someone
  else changed it.
- **The settings of a project for who is not a member** say that only its members see the rest, where some tabs, and the
  page of a workflow, showed «Loading failed».

### Upgrading

From 1.0.0-rc.26: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.45.0,
which the new screens need. There are no migrations, and the search documents need no rebuild. A saved filter that names
a status that does not exist now says so when it is opened.

## [1.0.0-rc.26] - 2026-12-29

### Added

- **Names of statuses and transitions, in the workflow editor** (ADR-38): «New status» and «New transition» ask for a
  name first, and «Edit» changes or removes it. The tables of the editor show the name with the code beside it, and the
  lists of statuses show the names ([docs/guide/workflows.md](docs/guide/workflows.md)).
- **Names of statuses and transitions, in the API** (ADR-38): an admin of a project gives a status or a transition a name
  of at most 60 characters, with the requests that add and change them, and the status button of an issue shows it. A
  project without names shows what it showed before. The new fields are `name` and `label` of the statuses and
  transitions of a workflow, `fromLabel` and `toLabel` of its transitions, `statusLabel` of the workflow of an issue, and
  `name` in the requests ([docs/api.md](docs/api.md)); nothing is removed. There is a new migration, `V67`, with the table
  `status_name` and the column `name` of the transitions; it changes no data.
- **Names of statuses and transitions, on the issue page** (ADR-38): the menu of the status button shows the names of the
  statuses, with the name of the transition when it has one. «View workflow» says which statuses the issue can move to
  now, and its graph shows the names ([docs/guide/issues.md](docs/guide/issues.md)).
- **The text of a status in the answers about issues** (ADR-38): `statusLabel` beside `status` in an issue, its parent,
  its children, its links, the list of a project and the epics; `category` in the links; `name`, `label` and `toLabel` in
  the transitions of an issue; `name` and `label` in its workflow ([docs/api.md](docs/api.md)). Nothing is removed.
- **Names of statuses on the boards, in «Move» and in the exported files** (ADR-38): a board without columns of its own
  heads each column with the name of its status, «Move» lists the statuses with the names of the project it moves to, and
  the Word and OpenDocument files read the names. The columns of a board written by hand still take codes. In the API,
  `statusLabel` is beside `status` in the cards of a board, in the answer of a move and in the JSON export, whose
  `schema` is still 1; `name` in the statuses of a move is now the name given in the target project.
- **Names of statuses in the mails and under the bell** (ADR-38): a message about a change of status reads the names of
  its project, in the language of who receives it, and the messages already under the bell follow a new name. Webhooks,
  conditions and automation rules, with `{status}` in their comments, keep the codes
  ([docs/guide/workflows.md](docs/guide/workflows.md)).
- **Statuses by their names in the search** (ADR-38): `status = "In review"` finds the statuses that the projects of the
  user call so, ignoring case, in the search, in the saved filters and in the filters of the boards. Codes and the names
  of the built-in statuses work as before, and a code wins over a name. The suggestions show the names and write the
  codes, so a filter built with them survives a new name ([docs/guide/search.md](docs/guide/search.md)). In the API the
  rows of `POST /api/search` have `statusLabel` and `category`.
- **Names of statuses in the Summary, and in the answers of the history** (ADR-38): the status overview and the recent
  activity of a project show the names of the statuses. In the API, the breakdown by status has `label`, the activity of
  a project `statusLabel`, and a change of status `fromLabel` and `toLabel`, in the history and in the activity
  ([docs/api.md](docs/api.md)). A status that was removed keeps its name there.
- **Names and colours of statuses in the tables and in the history** (ADR-38): the list of issues, the search, the
  backlog, the dashboard, the subtasks and the linked work items show the name of a status in the colour of its
  category, where a status added by a project showed its code in grey. The history of an issue and the recent activity
  of the Summary read the names in a change of status. Sorting, filters, groups and saved filters go on working on the
  codes; the choices of the filter and the headers of the groups show the code of a status that no loaded row has
  ([docs/guide/search.md](docs/guide/search.md)).

### Changed

- **Quadrava 0.44.0** (was 0.43.0): the runtime image and the CLI.

### Fixed

- **Long names on the status button and in the graph of a workflow** stay inside, shortened, with the whole name in the
  tooltip, and the names of two transitions between the same statuses no longer overlap.
- **Typing in a window that is still opening**: the focus stays in the field, where before it moved to the cross when the
  window finished opening, and the text was lost.
- **Two admins who edit two workflows of a project at the same moment**: the changes now go one after the other, so the
  same status can no longer end up in two different categories.

### Security

- **The workflows of a project are read by its members only**: every user of the tenant could read through the API the
  names of the workflows of a project, their statuses and their transitions, also without a role in it. These requests
  now answer 403 without the permission to see the issues of the project, as the API reference already said. The issues
  were never exposed.

### Upgrading

From 1.0.0-rc.25: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.44.0,
which the new screens need. The migration `V67` runs at the start: it adds a table and a column, both empty, and changes
no data. The search documents need no rebuild.

## [1.0.0-rc.25] - 2026-12-22

### Fixed

- **Story points saved while someone else moves the issue**: a move in the backlog or to a sprint at the same moment no
  longer puts the old points back, and a move to a sprint between two cards no longer fails with a 500.

### Security

- **Spring Boot 4.1.4** (was 4.1.2), with Tomcat 11.0.30 (was 11.0.27), which fixes CVE-2026-118028. The flaw is in the
  rewrite valve of Tomcat, which OpenDevTrack does not configure.

### Upgrading

From 1.0.0-rc.24: put the digest of the new image in `.env`, then `./odt.sh up`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). Only the back end changes; the Quadrava runtime stays
at 0.43.0, there are no migrations, and the search documents need no rebuild.

## [1.0.0-rc.24] - 2026-12-21

### Added

- **Issue page, unsaved text is kept**: what you typed in a field and did not save stays while the rest of the page
  changes, several fields can be open together, each with its own ✓, and a notice asks which text stays when someone
  else changed the same field. A save refused because the issue changed shows the latest values and keeps your text.
- **Issue page, the right-hand side stays in view**: the status and the details stay at hand while the page scrolls, with a
  scroll of their own when they are taller than the window. On a phone and on paper nothing changes.

### Changed

- **Quadrava 0.43.0** (was 0.42.0): the runtime image and the CLI.
- **Publishing the screens needs no GitHub token**: `./odt.sh publish-ui` takes the Quadrava CLI from npmjs
  (`@logicwarez/quadrava-cli`). `PACKAGES_TOKEN` in `.env` is no longer read and can be removed.
- **Building needs no GitHub token**: authz-library 2.9.0 (was 2.8.0) comes from Maven Central, with no change to the
  data; its log messages are now in English. The image of the back end builds with a plain `docker build`, and
  `PACKAGES_TOKEN` is no longer read by `stack/` or CI.
- **Issue page, custom fields**: saving a custom field sends that field alone (with the version of the issue), no longer
  all the custom fields of the issue.
- **Story points changed by someone else are no longer overwritten from the issue page**: `PUT /api/issues/{key}/plan`
  takes an optional `version` (the one `GET` answers, raised only when the story points change) and answers 412 when it
  is old; without it the points are saved as before. There is a new migration, `V66`, with the column
  `points_version`; the plan view and the request schema gain `version`.

### Upgrading

From 1.0.0-rc.23: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.43.0,
which the new screens need. The migration `V66` runs at the start and adds one column with a default; the search
documents need no rebuild. `PACKAGES_TOKEN` can be removed from `.env`.

## [1.0.0-rc.23] - 2026-12-03

### Fixed

- **Development, order of the deliveries**: an event of a pull request older than the one already kept no longer
  changes it, so a late «opened» does not take a merged pull request back to open.
- **Development, webhooks sent as a form**: a delivery whose body is not JSON is answered 415, so the host shows it
  as failed; it was accepted and dropped.
- **Development, keys**: a commit belongs to the keys of its whole message, not only of its first line; a key is
  found before `_` (`ODT-1_fix`) and in lower-case branches (`odt-1-fix`); a pull request whose title stops naming an
  issue leaves it, unless its branch still names it.

### Changed

- **The guide of projects** says what webhooks cannot bring: deliveries lost while OpenDevTrack is unreachable (and
  how to send them again from each host) and the newest commits only of a large push (20 on GitLab,
  `FEED_MAX_COMMIT_NUM` on Gitea and Forgejo).

### Upgrading

From 1.0.0-rc.22: put the digest of the new image in `.env`, then `./odt.sh up`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). Only the back end changes; the Quadrava runtime stays
at 0.42.0, there are no migrations, and the search documents need no rebuild.

## [1.0.0-rc.22] - 2026-12-02

### Changed

- **Spacing**: the content of a page is 16 pixels from the bar above it and from the sides, in every theme (it was 8
  above and 24 at the sides); the title of the page keeps the same edge.

### Upgrading

From 1.0.0-rc.21: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). Only the themes change; the Quadrava runtime stays at
0.42.0, there are no migrations, and the search documents need no rebuild.

## [1.0.0-rc.21] - 2026-12-02

### Changed

- **Spacing**: the content of a page starts 8 pixels below its bar, not 16, in every theme.
- **Settings of a project**: the page has the name of the project as its title, not «Project»; the tab Groups
  explains that «Add group» picks one of the groups made in Administration › Groups, and gives it a role.
- **Backlog**: the groups of the backlog read «Backlog» and the name of the sprint, not «Sprint: Backlog»: the backlog
  is not a sprint.

### Upgrading

From 1.0.0-rc.20: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.42.0,
whose schemas add `groupLabel` on a column; the contracts are unchanged. There are no migrations, and the search
documents need no rebuild.

## [1.0.0-rc.20] - 2026-12-02

### Changed

- **The backlog and List** of a project no longer show the key, the name and your role in the project in read-only
  fields: «New sprint» and «New issue» stand alone above them.

### Upgrading

From 1.0.0-rc.19: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). Only `ui/` changes; the Quadrava runtime stays at
0.41.0, there are no migrations, and the search documents need no rebuild.

## [1.0.0-rc.19] - 2026-12-02

### Changed

- **A board** no longer has the buttons «Backlog» and «Issues»: both are in the bar of the project above it.

### Upgrading

From 1.0.0-rc.18: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). Only `ui/` changes; the Quadrava runtime stays at
0.41.0, there are no migrations, and the search documents need no rebuild.

## [1.0.0-rc.18] - 2026-12-02

### Changed

- **List** of a project is the search of its issues, as in Jira: the query starts as
  `project = KEY ORDER BY updated DESC` and changes as in Search, the columns sort, filter and group, and the query can
  be saved as a filter. «Open in search» is gone.
- **Board** of a project: the button with the name of the board lists the other boards of the project and ends with
  «New board», for whoever may edit the project. A project with no board shows Board all the same, with «New board».
  The «…» of the bar is on the boards too.
- **Backlog**: the panel of the epics becomes the button «Epic» above the query (All issues, Without epic, or an epic),
  and the backlog takes the whole width.
- **Sprints**: the table of the sprints leaves the backlog for a tab of its own, Sprints, next to Backlog in the bar
  of a project. «New sprint» is in both.

### Upgrading

From 1.0.0-rc.17: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). Only `ui/` changes, with a new screen
(`project-boards` and `sprint-list`); the Quadrava runtime stays at 0.41.0, there are no migrations, and the search documents need no
rebuild. A link to a board saved before still opens it, without the list of the other boards.

## [1.0.0-rc.17] - 2026-12-01

### Changed

- **Spacing**: the themes taken from the Quadrava examples have the compact spacing of the themes of OpenDevTrack
  too: 10 pixels between the breadcrumbs and the title, 12 under the header, content 16 under it, sections with 16
  inside and a 44 pixel title row. Dark compact, Graphite and Slate compact keep the narrower gap of their density.

### Upgrading

From 1.0.0-rc.16: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). Only the themes change; the Quadrava runtime stays at
0.41.0, there are no migrations, and the search documents need no rebuild.

## [1.0.0-rc.16] - 2026-12-01

### Changed

- **The Summary of a project**: Team workload names the issues assigned to nobody «Unassigned» («Non assegnato»)
  rather than an empty row with a line under the table (#88), and the slices of Status overview take the colour of the
  category of their status: grey to do, the primary colour in progress, green done (#89). The breakdown by status of
  the API has the `category` of each status.
- **Spacing**: the themes OpenDevTrack light, OpenDevTrack dark and Polar night are more compact and easier to scan:
  more room between the breadcrumbs and the title, less between the title and the content, sections with 16 pixels
  inside and a lower title row (#91). The themes taken from the Quadrava examples keep their own spacing.

### Fixed

- **The «…» of the bar of a project**: an item opens wherever its row is clicked; a click on the edge of a row used to
  close the menu and do nothing (#92).

### Upgrading

From 1.0.0-rc.15: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.41.0,
whose schemas add `valueKeys` for the empty value, `toneField` and `tones` on a chart, and the spacing tokens of a
theme; the contracts are unchanged. There are no migrations, and the search documents need no rebuild.

## [1.0.0-rc.15] - 2026-12-01

### Added

- **Themes**: the settings offer the other themes of the Quadrava examples next to OpenDevTrack light and dark and
  Polar night: Light, Dark compact, Classic, Forest, Graphite, High contrast, Lavender, Midnight, Ocean, Sand, Slate
  compact and Sunset, with the logo of OpenDevTrack. An installation lists those it offers in `QUADRAVA_THEMES`.

### Changed

- **The settings of a project** no longer have the buttons «Webhooks» and «Administration log» on the tab General: both
  are in «…» of the bar of the project (#90).

### Upgrading

From 1.0.0-rc.14: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). To offer the new themes, an installation that sets
`QUADRAVA_THEMES` itself adds them there. The Quadrava runtime stays at 0.40.0; there are no migrations, and the
search documents need no rebuild.

## [1.0.0-rc.14] - 2026-11-30

### Changed

- **The bar of a project** holds its «…» (Settings, Administration log, Webhooks) at its end, rather than a button
  under it, with Quadrava 0.39.0; the administration log and the webhooks of a project show the bar too.

### Fixed

- **Summary** of a project: Status overview keeps its own height, rather than that of Recent activity next to it; the
  parts are in two columns, Recent activity on the right, whose rows scroll past 600 pixels.

### Upgrading

From 1.0.0-rc.13: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.40.0,
whose schema of the navigation lets a bar of links be an object with `items`, `more` and `moreLabel` (0.39.0), and
whose `comments` takes `maxHeight`; the contracts are unchanged. There are no migrations, and the search documents
need no rebuild.

## [1.0.0-rc.13] - 2026-11-30

### Added

- **Lanes by team** on a board (ADR-31), next to assignee, priority and type: one row per team, and a card moved to
  another row takes its team («No group» takes it away), after a confirmation. The cards of the API have `team`.
  Migration V63.
- **Time reports** on the dashboard of a project (ADR-36): Time tracking of a sprint (each issue with its original
  estimate, the time logged in all and during the sprint and the remaining estimate, in hours with totals, the
  largest gap first and the issues over their estimate highlighted) and Logged time (hours per person and week, the
  last 8 weeks). Every member sees them, counting the issues they see. API
  `GET /api/projects/{key}/reports/time-tracking?sprint=` and `/reports/logged-time`. The events of the work logs
  carry their `author` and `startedAt`.
- **The page of a project** as in Jira (ADR-37): every view of a project starts with the same bar, Summary, List,
  Board, Backlog and Reports, with the settings, the administration log and the webhooks in «…»; a project opens on
  its **Summary**: completed, updated and created in the last 7 days, due in the next 7, status overview, recent
  activity, priority breakdown, types of work and team workload, narrowed by assignee if you like, counting the issues
  you see. API `GET /api/projects/{key}/reports/overview`, `/reports/breakdown?by=` and `/activity`. With Quadrava
  0.38.0 the bar is a row of links under the title, the status overview a ring with the total in the middle, the
  shares bars, and the recent activity a feed by day, each row with its issue and status.

### Fixed

- **Security levels** (ADR-34, #77): the reports of a project count only the issues the user sees, and ODQL
  `linked = KEY` and `linkedIssues(KEY)` no longer reach a key the user may not see. The burndown, velocity and
  cumulative flow leave out the issues of the levels the user is not in.
- **Repositories** (ADR-35): the address of a repository is trimmed, so one pasted with spaces around it is accepted.
- **Forms** (#79): the fields of the forms that are not edited in place (dialogs, the settings of a project, a new
  issue) take the keys typed on the keyboard again, with the Quadrava runtime 0.37.1; only pasting worked.
- **Backlog** (#85): the search grouped or sorted by sprint no longer fails with an error 500 in a project with no
  sprint; all its issues are the backlog.

### Upgrading

From 1.0.0-rc.12: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.38.0,
whose schemas of the navigation and the screens gain `tabBars`, `tabBar`, `centerLabel`, the format `progress` and
`item` and `groupBy` of `comments`; the contracts are unchanged. The schema changes by itself at start-up, and the
search documents need no rebuild:

- The migration `V62` adds the security level and the reporter to the read model of the reports, and the parts of
  the totals by level, from the data already there; nothing to rebuild.
- The migration `V63` lets the lanes of a board follow the team.
- The migration `V64` adds the estimates of the issues, the issues of each sprint and the work logs by day to the
  read model of the reports, from the data already there; nothing to rebuild. The issues of a sprint completed
  before it are those that ended it, done or carried.
- The migration `V65` adds the day of the last change and the due date of each issue to the read model of the
  reports, from the data already there.

## [1.0.0-rc.12] - 2026-11-29

### Added

- **Fields by type** (ADR-32), a new tab of the project. For each issue type, its admin chooses:
  - the optional fields it hides or requires (reviewer, team, start and due date, labels, story points, original
    estimate);
  - its custom fields, in their order;
  - a Markdown template for the description.

  The details of an issue and a new issue hide and mark those fields. The service refuses an issue without a required
  field, also when its type changes or it moves to another project. A hidden field keeps its value. A new issue without
  a description starts from the template of its type. New API: `GET /api/projects/{key}/layouts`,
  `GET|PUT /api/projects/{key}/layouts/{type}`, `GET /api/projects/{key}/fields?type=`, and the `layout` of an issue.
  Migration V55.
- **Security levels** (ADR-34), to restrict who sees an issue. The admins of a project add its levels in a new tab,
  with their members: roles, groups, users, the reporter or the assignee. Who has the new permission
  `odt.issue.secure` (the admins, in the default scheme) gives an issue one of the levels they belong to, from its
  details or from Create issue. Anyone outside the level does not find the issue: every endpoint under
  `/api/issues/{key}` answers 404, and the lists, the search, the boards, the backlog, the links and the notifications
  leave it out. Subtasks follow their parent; a move to another project clears the level. ODQL gets `level`. New API:
  `GET|POST /api/projects/{key}/security-levels`, `PUT|DELETE /api/projects/{key}/security-levels/{id}`, and
  `securityLevel` on an issue. Migrations V56, V57 and V58. The reports still count every issue (#77).
- **Automation rules** (ADR-33), in a new tab of the project for its admins. A rule starts when an issue is created, a
  field changes (optionally only some, such as `status`) or a comment is posted; checks a CEL condition on `issue`,
  `change`, `comment` and `actor`; and runs up to 10 actions: transition to a status, assign, set the priority, the
  team, the due date or a custom field, add or remove a label, comment. It runs after the change, as «automation:
  name», in its own transaction; a change made by a rule starts no rule. Its runs are kept 30 days and shown on the
  issue to the admins. New module and schema `odt_automation`, migration V59. New API:
  `GET|POST /api/projects/{key}/rules`, `GET|PUT|DELETE /api/projects/{key}/rules/{id}`,
  `GET /api/projects/{key}/rules/{id}/runs`, `GET /api/issues/{key}/rule-runs`.
- **Development panel** (ADR-35). The admins of a project connect repositories of GitHub, GitLab or Gitea/Forgejo
  in a new tab, Repositories: OpenDevTrack shows the Payload URL and a secret once, for the webhook of the
  repository. Branches, commits and pull requests whose names, messages or titles hold the key of an issue appear
  in its new section Development; «Create branch» copies `git checkout -b <key>-<summary>`. The search gets ODQL
  `development = branch|commit|pr-open|pr-merged` and the column Development. New module and schema
  `odt_development`, migrations V60 and V61. New API: `GET|POST /api/projects/{key}/connections`,
  `DELETE /api/projects/{key}/connections/{id}`, `GET /api/issues/{key}/development` and its lists, and the
  endpoint of the hosts `POST /api/hooks/development/{id}`, checked by the signature of each host. The links to the
  host open in a new tab, `https` only (Quadrava 0.37.0, Q62).

### Changed

- **Quadrava 0.37.0** (was 0.36.0). In a new issue, choosing a type puts its description template in a description
  still empty or untouched, and the custom fields change with the type (ADR-32, Q60 and Q61). On an issue,
  «Apply template» in the «+» menu adds the template to the description, saved only with Save. The rows of the
  Development panel open their page on the code host (Q62). Closes #74, #75 and #78.
- **Quadrava 0.36.0** (was 0.35.0): three suggested starts under the empty comment box of an issue («Who is working
  on this…?», «Status update…», «Thanks…»), in English and Italian (Q59).
- **Issues**: the sections Attachments, Subtasks and Linked work items show their table only when there is something
  in it, as in Jira; an empty one shows only its «Add» box.
- authz-library 2.8.0 (was 2.6.0), with no change to the data or the behaviour of OpenDevTrack.

### Upgrading

From 1.0.0-rc.11: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.37.0. The
schema changes by itself at start-up, and the search documents need no rebuild:

- The migration `V55` adds the layouts of the types, none at first: every type shows every field and requires none.
- The migrations `V56` to `V58` add the security levels, none at first, and the level of an issue, empty for every
  issue; the permission `odt.issue.secure` is added to the admins of every permission scheme.
- The migration `V59` adds the automation rules and their runs, none at first (schema `odt_automation`).
- The migrations `V60` and `V61` add the connected repositories, none at first (schema `odt_development`), and the
  column `development` of the search documents, empty for every issue. A host must reach `ODT_PUBLIC_URL` to post
  its events.

## [1.0.0-rc.11] - 2026-11-28

### Added

- **Teams**, as in Jira (ADR-31). Administration › Teams: the admin of the workspace creates, renames and removes teams
  and sets their lead, who manages the members; a team gives no access. «Team» in the details of an issue and in a new
  issue (any team of the workspace), in the history, the export and the webhooks; ODQL `team = Platform`,
  `team IN (...)`, `team IS EMPTY` and the column Team of the search and of the backlog, which sorts, filters and
  groups by team (#72). A team removed leaves its issues without a team.
  «Your data» lists the teams of a user, and erasing a user takes them out of their teams. API: `/api/teams`,
  `/api/teams/{id}/members`, `team` in an issue and its requests (#55 T10).
- **Issues**: time tracking, as in Jira (ADR-30). The original and remaining estimates, written as `1w 2d 3h 30m`,
  and the time logged, with a bar in Time tracking; «Log work» (in «…» and in Time tracking) with the time spent, the
  start, what remains and a description, and the list of the work logs, which their author changes or deletes (the
  admins of the project also those of others). Logging time lowers what remains, unless it is given. The work logged
  is in the Activity under «Work log», the estimates in the history and the export. New project permissions
  `odt.worklog.add` (developers) and `odt.worklog.manage` (admins), added to the existing schemes. API:
  `originalEstimate`, `remainingEstimate` and `timeSpent` (with their `…Minutes`) in an issue and its `PATCH`,
  `GET|POST /api/issues/{key}/worklogs`, `PUT|DELETE /api/issues/{key}/worklogs/{id}`, `GET /api/time-tracking`,
  the webhook events `worklog.created`, `worklog.updated` and `worklog.deleted`. Settings
  `ODT_TIME_TRACKING_HOURS_PER_DAY` and `ODT_TIME_TRACKING_DAYS_PER_WEEK` (#55 T9).
- **Search**: the ODQL fields `originalEstimate`, `remainingEstimate` and `timeSpent`, compared with durations
  (`timeSpent > 4h`, `originalEstimate >= "1d 4h"`, `remainingEstimate IS EMPTY`) and in `ORDER BY`; the column Time
  spent of the search, and the three values in its rows (ADR-30 step 2, #55 T9).
- **Issues**: parent and subtasks, as in Jira (ADR-28). The new type «Subtask», and «Parent» in the details of an issue: an
  epic for a story, task or bug, a story, task or bug for a subtask, in the same
  project. The page of an issue lists its subtasks («Child work items» on an epic) with their progress, and «Add
  subtask» creates one with its summary. A subtask has no story points and is not in the backlog; deleting an issue
  deletes its subtasks after a confirm that names them, and a story moves to another project with its subtasks. ODQL
  gets `parent = WEB-1` and the type `subtask`; the export gives the parent and the children. API: `parent` in
  `POST /api/projects/{key}/issues` and in the `PATCH` of an issue, `parent` and `parentKey` in the issue,
  `GET /api/issues/{key}/children`, `subtasks` and `detached` in the answer of a move (#55 T5).
- **Backlog**: the panel of the epics, as in Jira: the epics not done with their progress; a click shows the issues
  of an epic, «All issues» and «Without epic» the others. The column Epic, and «Set epic…» on an issue or on the
  chosen ones (`GET /api/projects/{key}/epics`, `POST /api/projects/{key}/epic`); the rows of the search carry
  `parent` (#55 T5).
- **Search**: the ODQL functions `standardIssueTypes()` and `subTaskIssueTypes()` for the type, as in Jira (#55 T5).
- **Issues**: the parent of an issue in the path above its title, as in Jira (#61).
- **Issues**: «+» under the summary, as in Jira: add a subtask (a child on an epic), an attachment or a link without
  going down to their sections; «Link work item» opens the form of the links in its section and brings it into view,
  the cursor in Issue (#55 T15, Q55).
- **Issues**: Activity as in Jira: the comments and the changes of an issue in one list, newest first, with All,
  Comments and History and a button that turns the order; it takes the place of the tabs Comments and History. API:
  `GET /api/issues/{key}/activity` (#55 T8, Q49).
- **Top bar**: a search box and «+» (Create), as in Jira. The box finds issues while typing by the start of their key
  or of their words, a pick opens one and Enter opens the search; «+» creates an issue with project, type and summary
  from any page. API: `GET /api/search/quick?q=`, `q` and `creatable` in `GET /api/projects` (#55 T18, Q54).
- **Issues**: keyboard shortcuts on the page of an issue, as in Jira: E description, A assignee, I assign to me, L
  labels, K link work item, and ? to list them (#55 T17, Q53).
- **Issues**: attachments as in Jira: up to 10 files at once, each with its progress; a small picture of each image,
  and «Preview» for images and PDFs, as large as the page, one after the other. API: `url` and `thumbnail` in an
  attachment (#55 T7, Q52).
- **Issues**: «Created» and «Updated» of an issue, and the column Updated of the issues and of the search, as a time
  from now («3 days ago»), the date and time in the tooltip, as in Jira (#55 T16, Q48).
- **Issues**: linked work items grouped by relation, and «Add linked work item» opens in the section instead of a
  dialog, as in Jira (#55 T6).
- **Administration**: link types configured by the admin of the tenant, as in Jira (ADR-29). «Link types» lists them
  with their links, adds one with a description from each end, changes the descriptions and removes a type, moving its
  links to another or deleting them. The four types of before stay, translated while unchanged; `clones` cannot be
  removed. API: `GET/POST /api/link-types`, `PATCH/DELETE /api/link-types/{code}` (`replaceWith`, `deleteLinks`);
  a link carries `type`, `outward` and `label` besides `relation`, and a new type reads `code` from one end and
  `code:inward` from the other (#55 T6).
- **Issues**: the start date, as in Jira: in Details, the new issue and the export, never after the due date; the
  column Start of the search and `start` in ODQL. API: `startOn` in the issue, `POST`, `PUT` and `PATCH` (#55 T10).
- **Search**: links in ODQL, as in Jira (ADR-29): `linked = WEB-4`, `linkType = blocks` and
  `key IN linkedIssues(WEB-4)` or `linkedIssues(WEB-4, blocks)`; a function of ODQL may now take arguments (#55 T6).

### Changed

- **Issues**: «Assign to me» is a link under Assignee, as in Jira, in place of the item of «…» (#55 T4).
- Quadrava 0.35.0: runtime image, CLI, schemas and kits. With it the shortcut **M** of an issue puts the cursor in
  the comment box (#68); a work log is changed and deleted from the Activity too, with the same window as Time
  tracking (#70); the start of a work log is shown and written in the time zone of the browser, and the list of the
  work logs shows it (#71).

### Fixed

- **Issues**: «Assign to me» under Assignee is no longer offered to the reviewer of the issue, who cannot be its
  assignee (#69).

### Upgrading

From 1.0.0-rc.10: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The Compose files take the Quadrava runtime 0.35.0. The
schema changes by itself at start-up, and the search documents need no rebuild:

- The migrations add the column of the parent and the type `subtask`; no existing issue has a parent. A workflow
  scheme without `subtask` gives subtasks its default workflow. The default query of the backlog changes: a saved
  filter made from it still lists subtasks until `type IN standardIssueTypes()` is added.
- The migration `V44` adds the table of the link types and stores the type of each link in lowercase (`blocks`,
  not `BLOCKS`); the relations of the API (`blocks`, `blocked_by`, …) do not change.
- The migrations `V46` and `V47` add the start date to the issues and to the index, empty for every issue.
- The migration `V45` adds the links to the search documents, from the links already there: no rebuild of the
  index is needed.
- The migrations `V48` to `V51` add time tracking: the estimates of the issues, empty, and the work log; the
  permissions `odt.worklog.add` (developers) and `odt.worklog.manage` (admins) are added to every permission scheme.
  New optional settings: `ODT_TIME_TRACKING_HOURS_PER_DAY` (8) and `ODT_TIME_TRACKING_DAYS_PER_WEEK` (5)
  ([configuration.md](docs/admin/configuration.md)).
- The migrations `V52` to `V54` add the teams, none at first, and the team of an issue, empty for every issue.

## [1.0.0-rc.10] - 2026-11-27

### Added

- **Issues**: «Move» in the «…» of an issue, as in Jira (ADR-27): to another project of the organisation, for the
  admins of the project (new permission `odt.issue.move`, added to the admins of every scheme) who can create issues
  there; the dialog offers only those projects and the statuses there. The issue gets a new key and the old one keeps
  leading to it; the screen confirms what would be lost first.
  Comments, attachments, history, links, watchers and votes follow it. A new notification «An issue you watch moved»
  and a webhook event `issue.moved`, sent to both projects (`POST /api/issues/{key}/move`) (#55).
- **Issues**: «Export» in the «…» of an issue, as in Jira, for whoever sees it: a Word document (.docx), an
  OpenDocument text for LibreOffice (.odt), both with the fields, description, links, attachments and comments in the
  language of the user, or JSON with everything, history included (`GET /api/issues/{key}/export?format=`) (#55).
- **Issues**: the reporter of an issue can be changed, as in Jira, by whoever has the new project permission
  `odt.reporter.edit` (the admins in every scheme, also those already made; `PATCH /api/issues/{key}` with
  `reporter`, a member of the project). The change is in the history and the new reporter watches the issue (#55).
- **Issues**: «Copy link» in the header of an issue, as in Jira: the address of the issue in the clipboard.
- **Issues**: «Share» in the header of an issue, as in Jira: up to ten members of the project who see it, with an
  optional message, get the new notification «An issue shared with you», by default also by email at once
  (`POST /api/issues/{key}/share`) (#55).
- **Issues**: the page shows when the issue was created and last updated, under Planning, as in Jira (T16).
- **Issues**: «Assign to me» in the «…» of an issue, as in Jira, for those who edit it (#55 T4).
- **Boards and search**: a flagged issue has a red «Flagged» label on its card and in the backlog, and the new
  ODQL field `flagged` (`Impediment` or empty, as in Jira) finds them: `flagged IS NOT EMPTY` (#55).
- **Issues**: «Clone» in the «…» of an issue, as in Jira: a copy in the same project with its fields, labels and
  custom fields, linked to the original by the new relation «clones» / «is cloned by» (`POST /api/issues/{key}/clone`);
  and «Print», the page without menus and buttons (#55).
- **API**: `PATCH /api/issues/{key}` changes only the fields it names, with the version read and the same checks as
  `PUT`; null clears a field, and the custom fields given leave the others as they are.

### Changed

- **Backlog, search and dashboard**: a flagged issue stands out there too, as on the boards: its row gets the yellow
  edge and background with the flag, in place of the red label of the backlog. The rows of `POST /api/search` carry
  `flag` (`impediment` or null). **Quadrava 0.32.0** (runtime image, CLI, schemas and kits): `highlight` on
  `dataTable` and `serverDataTable` (Q50), and SVG images of asset packs kept as they are, so the logos of the
  themes are again the SVG files of `brand/` (#59).
- **Brand**: the logos and icons of the themes come with the screens, as the asset pack `odt` in the registry
  (`ui/assets/odt.json`, made from `brand/pack.json`), on **Quadrava 0.31.0** (runtime image, CLI, schemas and kits;
  asset packs, ADR-29 of Quadrava). The runtime no longer mounts `brand/svg` and `brand/png`: an installation without
  Compose drops those two mounts. The registry accepts the document kind `assets` (registry contract 0.8) (#60).
- **Boards and issue list**: a flagged issue stands out, as in Jira: its card on the boards and its row in the list
  of the issues of a project get a yellow edge and background with the flag, named «Flagged» for screen readers (the
  red label of the cards gives way to it). **Quadrava 0.30.0** (runtime image, CLI and
  schemas): `highlight` on `kanban` and `table` (Q46), and the Ant Design icons loaded only when shown.
- **Quadrava 0.29.0** (runtime image, CLI and schemas): the `copy` and `copyLink` steps (Q45), every Ant Design icon by
  name, and an emptied number of a form sent as null (the back end already reads it as a field not given).
- **Issues**: as in Jira, the reporter of an issue does not vote for it, and the votes of a done issue no longer
  change (409); `_perm.vote` tells the page, which disables the thumb (#55).
- **Issues**: the watchers of an issue are in a window, «Watchers» in the menu of the eye, with «Add watcher…»; the
  box of the watchers at the bottom of the right column is gone, as in Jira.
- **Issues**: the summary and the description fill their box. Under the attachments a dashed area with «Add attachment»
  takes a file chosen or dropped on it, and «Add linked work item» sits in the same area under the links, as in Jira
  (#52). The arrows of the story points stop at 0 and 999.
- **Issues**: the summary, as a title, and the description read as text and are changed in place, as in Jira: a click
  opens one of them, the summary is confirmed with ✓ or Enter, the description with «Save» or Ctrl+Enter, and each is
  saved on its own; the «Save» button of the two goes (#53).
- **Issues**: the fields of Details and the story points of Planning are changed in place in the same way: a choice
  from a list is saved as soon as it is picked, the others with ✓ or Enter; the «Save» buttons of the two boxes go
  (#54). Each field sends only itself, with `PATCH /api/issues/{key}`.
- **Issues**: the sprint of an issue is chosen in place under «Planning», among the sprints not completed of the
  project or the backlog, as in Jira; the plan of an issue in the API also gives `sprintId` and `_perm.plan`.
- Quadrava 0.28.0 (runtime image and CLI): the drop zone of a file field and the dashed box (Q42, 0.26.0), editing in
  place in a form (Q43, 0.27.0), lookups, selects and checkboxes in place (Q44).

### Fixed

- **Backlog**: the red «Flagged» label of a flagged issue never showed, because the rows of the search have no flag;
  they have it now, and the label became the highlight of the row.
- **Telemetry**: the traces and logs that the screens send no longer get 404: the back end implements the
  telemetry contract of Quadrava (`/telemetry/v1/traces`, `/telemetry/v1/logs`), masks personal data again and
  forwards them to the collector of `ODT_TELEMETRY_OTLP_ENDPOINT`, if set (#57).

### Upgrading

From 1.0.0-rc.9: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). The schema changes by itself at start-up (the old keys
of moved issues, the permission `odt.issue.move` for the admins of every scheme). The runtime no longer needs
`brand/svg` and `brand/png` mounted: an installation without Compose can drop those two mounts. New optional
settings: `ODT_TELEMETRY_OTLP_ENDPOINT` and `ODT_TELEMETRY_MAX_BYTES` ([configuration.md](docs/admin/configuration.md)).

## [1.0.0-rc.9] - 2026-11-26

The ninth candidate: the page of an issue closer to Jira, in two columns, with the status as a button with its
workflow, the actions as icons, the flag and the votes; the «Polar night» theme; on Quadrava 0.25.1.

### Added

- **Issues**: the flag and the votes of an issue, as in Jira. «Add flag» in the «…» menu marks it as impeded, in its
  history, shows a red flag next to its status and asks, in a panel, for a comment to tell the team why; the thumb
  next to the status, or «Add vote», counts who wants it done. The API has
  `PUT`/`DELETE /api/issues/{key}/flag` and `GET`/`POST /api/issues/{key}/votes`, `DELETE …/votes/me`; an issue has
  `flagged`, `votes` and `voted`. The votes are in the export of the personal data and are deleted with the user.
- **API**: `GET /api/issues/{key}/workflow`, the workflow an issue follows with its statuses and transitions, for the
  status button and the workflow graph of the issue page (#50).

- **Issues**: the status of an issue is a button at the top of its right column, as in Jira: its menu lists the
  statuses the issue can move to now, each as a coloured badge, and «View workflow», which opens a window with the
  graph of the workflow and the current status outlined (#50). It replaces the box of the next steps; the status is no
  longer a field of the details.
- **Issues**: the actions of an issue are two icon buttons next to its status, as in Jira: the eye with the number of
  watchers, highlighted while you watch (watch, stop watching, add a watcher), and «…» (all issues, delete) (#51).

- **Themes**: «Polar night», the dark theme of the Quadrava examples, with the logo of OpenDevTrack; chosen in the
  settings, next to OpenDevTrack light and dark. An installation lists it in `QUADRAVA_THEMES`.

### Changed

- **Issues**: the page of an issue is in two columns, as in Jira: summary, description, attachments, linked work
  items and activity on the left; the status, the actions, details, planning and watchers on the right. The summary
  and the description, and the details, are saved separately.
- **API**: the transitions of an issue have the `category` of the status they lead to.
- Quadrava 0.25.1 (runtime image and CLI): the menu button, the window step and the graph (Q39, 0.23.0); icon-only
  buttons with a count and a pressed state (Q40, 0.24.0); the icons flag and like, a tone on a pressed button and the
  popover step (Q41).

### Fixed

- **Installation**: with the profile keycloak, the back end could start while Keycloak still answered 503, stop, and
  make `./odt.sh up` fail although a restart would have recovered it. Keycloak is now healthy only once its realm
  answers, and the back end waits for that (#48).

## [1.0.0-rc.8] - 2026-11-25

The eighth candidate: the menus of the dark theme in place, on Quadrava 0.22.1, and an image built without Maven
Central in Docker.

### Changed

- The image of the back end is built from the jar that the release builds with Maven outside Docker, with its
  restored repository: the build in Docker downloaded every dependency from Maven Central again and failed on 429
  (#47). `backend/Dockerfile` still builds from the sources by default.
- Quadrava 0.22.1 (runtime image and CLI).

### Fixed

- In the dark theme, menus and drop-downs (the «Move» menu of a card, row actions, column filters) opened above their
  button, often out of sight, on a scrolled page (Quadrava 0.22.1).

## [1.0.0-rc.7] - 2026-11-25

The seventh candidate: cards that change row on a board, on Quadrava 0.22.0.

### Added

- **Boards**: on a board with lanes by assignee, priority or type, a card moved to another row changes that field of
  its issue, after a confirmation, with the rules of the issue form and in one change with the transition of its
  column (Q38). `POST /api/boards/{id}/cards/{issueKey}/move` takes `lane`.

### Changed

- Quadrava 0.22.0 (runtime image and CLI).

### Upgrading

From 1.0.0-rc.6: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). No change of data and no new setting.

## [1.0.0-rc.6] - 2026-11-25

The sixth candidate: the project page in tabs and breadcrumbs on every page, on Quadrava 0.21.0. The tag
`v1.0.0-rc.5` holds the same changes, but its release was never published: its image did not build, because Maven
Central refused the downloads (429), which this candidate retries longer.

### Changed

- **Project page**: in tabs, as the issue page: General, Boards, Members, Groups, Workflows and Custom fields. The
  buttons that add to a part («New board», «Add member», «Add group», «New workflow», «New field») are in its tab,
  and the description takes the whole line.
- **Breadcrumbs**: every page shows its path above the title, for example Projects › WEB › Issues › WEB-4, and each
  step before the last one leads back to its page (Q37).
- Quadrava 0.21.0 (runtime image and CLI).
- Building: Maven retries Maven Central eight times, ten seconds apart and growing, when it answers 429 or 503
  (`backend/.mvn/maven.config`).

### Upgrading

From 1.0.0-rc.4: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). No change of data and no new setting.

## [1.0.0-rc.4] - 2026-11-25

The fourth candidate: the screens on Quadrava 0.20.1, which closes the two accessibility points left open by rc.3.

### Changed

- Quadrava 0.20.1 (runtime image and CLI).
- The theme chosen in Settings is remembered by the browser, as the language already was: a reload, a new tab or the
  next sign-in keep it (Q36).

### Accessibility

- The badges of the cards of a board are readable in the dark theme: their text takes the colour the theme computes
  for their fill, about 8:1 (Q35) ([docs/accessibility.md](docs/accessibility.md)).

### Upgrading

From 1.0.0-rc.3: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). No change of data and no new setting.

## [1.0.0-rc.3] - 2026-11-24

The third candidate: the screens on Quadrava 0.20.0, which answers the manual accessibility check of rc.2.

### Changed

- Quadrava 0.20.0 (runtime image and CLI).

### Accessibility

- Tables by keyboard: the titles of the sortable columns are buttons, and each column filter is a button named after
  its column, whose panel opens with Enter and closes with Escape (Q31).
- A focus ring in the colours of the theme on every control, and the focus back on the button that opened a dialog
  when it closes (Q32).
- Names and states for screen readers: the selection checkboxes are named, required fields and errors are announced
  with their field, the close button of dialogs is translated, and the browser tab names the screen («Backlog ·
  OpenDevTrack») (Q33).
- The dark theme keeps the colours of the brand, with no text below 4.5:1 on the screens checked (Q34).
- Still open, asked to Quadrava: the badges of the cards of a board in the dark theme (Q35), and remembering the chosen
  theme across visits (Q36) ([docs/accessibility.md](docs/accessibility.md)).

### Upgrading

From 1.0.0-rc.2: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). No change of data and no new setting.

## [1.0.0-rc.2] - 2026-11-24

The second candidate: the backlog as a table, the screens on Quadrava 0.19.1, and the result of the manual
accessibility check of rc.1.

### Added

- **Backlog**: a search of the issues of the sprints not completed and of the backlog, in a table grouped by sprint,
  with the query, the sort, the filters and the paging of the search (ADR-26). Each row moves to a sprint, to the top
  or to the bottom of the order; the chosen rows move to a sprint together. `POST /api/projects/{key}/backlog/plan`
  plans up to 200 issues at once, all or none.
- **Search**: the column and the group Sprint.
- **Screens**: an icon on every button and action; the issue page in tabs (General, Planning, Next steps), its
  activity in a card of its own, its description across the whole line, its heading with the key of the issue.
- **Demo**: the public demo at demo.ods.logicwarez.com, with alerts through an external monitor
  (`deploy/demo`).

### Changed

- Quadrava 0.19.1 (runtime image and CLI): light group rows and selected rows in the tables, the forwarded headers of
  a proxy with `QUADRAVA_TRUST_FORWARDED` ([installation](docs/admin/installation.md)).
- A change of plan of an issue is in the search index when the move answers, so the backlog shows it at once.

### Removed

- `GET /api/projects/{key}/backlog/cards`, the cards of the backlog board, replaced by the search (ADR-26). The
  candidates come before the promise of 1.x on the API ([docs/api.md](docs/api.md)).

### Accessibility

The manual check of rc.1 ([docs/accessibility.md](docs/accessibility.md)) fails on points that are in the components
of Quadrava and are asked there: the sorting and the filters of the tables by keyboard (Q31), the focus ring and the
focus after a dialog (Q32), names and states for screen readers (Q33) and the colours of the dark theme (Q34). The
light theme, reflow at 320 px, the board and the backlog by keyboard pass.

### Upgrading

From 1.0.0-rc.1: put the digest of the new image in `.env`, then `./odt.sh up` and `./odt.sh publish-ui`
([upgrades-and-backups.md](docs/admin/upgrades-and-backups.md)). No change of data and no new setting.

## [1.0.0-rc.1] - 2026-11-23

The first candidate of the first release, 1.0.0, planned for 28 May 2027. What it holds, by area:

### Added

- **Projects and issues**: projects per tenant with members and roles; issues with types, priorities, labels, due
  date, reviewer, custom fields, links, watchers, comments with mentions, attachments and their history.
- **Workflows**: statuses and transitions per project with guards in CEL, edited by the project admin, several
  workflows mapped by issue type (ADR-10, ADR-20).
- **Boards, backlog and sprints**: Kanban and Scrum boards of the workflow statuses with WIP limits and swimlanes, the
  backlog with one rank per project, sprints (ADR-15).
- **Search**: full text, structured filters and the query language ODQL, with saved and shared filters (ADR-16).
- **Dashboards and reports**: a personal and a project dashboard; burndown, velocity, cumulative flow, created vs
  resolved, cycle time (ADR-17).
- **Notifications**: in-app messages and mail, instant or as a daily digest, with preferences per user (ADR-13,
  ADR-18).
- **Public API and webhooks**: the REST API with its OpenAPI 3.1 definition, Keycloak tokens, service accounts and
  personal access tokens; webhooks per project signed as Standard Webhooks (ADR-21), only to public addresses, and
  to a list of hosts with `ODT_WEBHOOKS_ALLOWED_HOSTS` (ADR-25).
- **Administration**: users, roles, tenants, sessions, groups, permission schemes, and the audit log of the
  configuration (ADR-22).
- **Privacy**: the export of a user's data, and their removal with a pseudonym (ADR-24).
- **Security**: OWASP ASVS 4.0.3 level 2 ([docs/security/asvs.md](docs/security/asvs.md)), WCAG 2.2 AA checked with
  axe-core, a recent login before the sensitive actions, encrypted secrets with an optional Vault transit key,
  quota, type check and antivirus for attachments, rate limits, metrics and alert rules (ADR-23, ADR-24).
- **Installation**: `deploy/compose` with Caddy and Keycloak as options, the realm template, and the administrator
  guide in [docs/admin](docs/admin/README.md). The images are signed, with their SBOM (ADR-24, ADR-25).
- **Documentation**: the user guide in [docs/guide](docs/guide/README.md), with the reference of ODQL (ADR-25).

### Dependencies

- Quadrava 0.18.0 (runtime image and CLI), authz-library 2.6.0, Keycloak 26.8.0, PostgreSQL 18, Redis 8.2, Java 25.
