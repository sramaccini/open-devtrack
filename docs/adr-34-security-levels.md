# ADR-34: Security levels, to restrict who sees an issue

Status: Accepted (29 November 2026; decided by the maintainer, each proposal of A to C accepted) — F5

## Context

In Jira an item can be **restricted**: the lock in its header sets a **security level**, and only the people of that
level see it, even inside a project they browse. Levels belong to an **issue security scheme** given to projects; a
level lists its members as users, groups, project roles, the reporter or the assignee. Who may set the level is the
permission «Set issue security». A restricted item is left out of searches, boards, reports, notifications and the
links of the others for those outside the level. Subtasks have the level of their parent.

In OpenDevTrack every member of a project sees all its issues. The check is `odt.issue.browse` of the project, made
in about 25 controllers (issues, comments, attachments, work logs, history, activity, links, watchers, boards,
backlog, sprints, reports, export…) and in the search, which filters by the projects the user sees. `/authz/check` on
an issue is decided by OpenDevTrack itself (`project/ProjectPermissions`, the `PermissionContributor` of
authz-library A1), so restricting an issue needs nothing from authz-library. This is task T13 of the plan towards
Jira.

## Decision

1. **Levels per project.**
   - `odt_access.security_level (id, project_id, name, description, position, version)`, name unique in the project.
   - `odt_access.security_level_member (level_id, kind, value)`, where `kind` is `role` (a project role: admin,
     developer, viewer), `group` (ADR-22), `user`, `reporter` or `assignee`. The last two are read on the issue.
   - A project has no levels until its admin adds some.
2. **The level of an issue.** `odt_issue.issue.security_level_id`, empty by default, meaning every member of the
   project.
   - Set on a new issue and by `PATCH` (`securityLevel: "<name>"`, by name as the team of ADR-31) with a new project
     permission, **`odt.issue.secure`**, given to the admins of the existing schemes.
   - A user may choose only a level they belong to, so they cannot lock themselves out.
   - Subtasks take the level of their parent and follow it, as in Jira (ADR-28).
   - The change goes into the history by the name of the level.
3. **One check: who sees an issue.** A public service `IssueVisibility` in `access` answers whether a user sees an
   issue, from the project permission and the level. Every controller that checks `odt.issue.browse` on an issue
   calls it instead, and so does `/authz/check` on an issue. An issue the user may not see answers **404**, as an
   issue of a project they do not belong to does: no hint that it exists.
4. **Lists and search.**
   - The search document gets `security_level_id`, and every query adds «no level, or a level of the user», so the
     search, the boards, the backlog, the dashboards and the quick search leave restricted issues out.
   - The levels of the user are computed once per request from their roles, groups and name. Issues where the user
     is reporter or assignee are added by those two columns of the document.
   - The reports count only what the user sees.
5. **Everything else that shows an issue.**
   - Notifications, mentions and watchers go only to the users who see the issue. A watcher left outside by a new
     level stops receiving, without being removed.
   - A link to a restricted issue is left out of the links of the others for those who cannot see it.
   - The webhooks still send every event, since they are configured by the admin of the tenant for an integration
     (question B).
   - The export of an issue, its attachments and its activity follow the check of point 3.
6. **The screens.**
   - A lock icon in the header of the issue shows the level when there is one, and opens a lookup of the levels of
     the user, for those with `odt.issue.secure`.
   - «Security level» in Create issue.
   - A tab «Security levels» of the project for its admin (`odt.project.edit`): the levels, with their members.
   - ODQL gets `level = "Internal"`, `level IS EMPTY`.

## Questions for the maintainer (each proposal accepted)

- **A. Levels per project or shared schemes.** Proposal: per project, as the link types are per tenant and the
  fields per project, without the indirection of schemes. Alternative: security schemes of the tenant given to
  projects, as in Jira. That suits many projects with the same levels, at the price of one more admin screen.
- **B. Who sees past a level.** Proposal: nobody. The admin of the tenant and the admins of the project see a
  restricted issue only if they are in its level, as in Jira; they can always change the members. The webhooks send
  every event. Alternative: the admins of the project always see every issue of it, and the webhooks leave
  restricted issues out.
- **C. Who sets the level.** Proposal: `odt.issue.secure`, given to the admins of the existing schemes. Developers
  get it only if the admin of the scheme adds it. Alternative: also to developers by default.

## As built

- **The service is `SecurityLevels`** in `access` (levels, members, and `Reach`, the levels a user is in, always or as
  reporter or assignee). There is no separate `IssueVisibility`: in `issue` every lookup of an issue by key goes
  through `Issues.findEntity`, which every controller under `/api/issues/{key}` (and the other modules, through
  `Issues.find`) already used, so the check of the level sits there once. `/authz/check` on an issue asks the same
  lookup (`IssueKeys`), and an issue the user may not see allows nothing.
- **A role line matches that role or a higher one** (`role:developer` lets in the admins too), with the role the user
  has in the project, their own or through a group. The admin of the tenant has no bypass (question B).
- `GET /api/projects/{key}/security-levels?mine=true` answers the levels the user may give an issue: none without
  `odt.issue.secure`. Asking again the level an issue has is no change and needs no permission, since a form sends
  every field.
- **A move clears the level**, which belongs to the source project; the history says so. A clone keeps it.
- A level that some issues have is not deleted (409).
- The lists of the module `issue` (the issues of a project, epics, parent candidates, subtasks and children, links and
  link candidates, the parent shown on an issue, the export) filter by the level, and the search adds it to its scope
  (results, quick search, boards and backlog through `IssueQueries`, the suggestions of labels).
- The notifications are dropped for the recipients outside the level, when they are written.
- The field is in the details of the issue and in Create issue, rather than a lock in the header: the details are where
  Quadrava draws a lookup field. ODQL has `level`.
- **The reports** (#77): `odt_reporting.issue_state` keeps the level and the reporter of each issue, so the summary
  and «Created vs resolved» count the issues the user sees, as the search does. The burndown, velocity and
  cumulative flow are totals written as the issues change: next to each one, `daily_snapshot_level` and
  `sprint_result_level` keep the part that comes from the issues of each level, and a report takes away the parts of
  the levels the user is not in. The issues one sees only as their reporter or assignee are left out of those
  totals for them, since a total cannot be split by person. The sprint events carry their issues with their points
  for this. The parts of the days before migration `V62` come from the level the issues had then.
- **ODQL `linked = KEY`** and `key IN linkedIssues(KEY)` reach KEY only when the user sees it (#77): a restricted
  key is as one that does not exist.

## Consequences

- Migrations in `access`, `issue` and `search`; the search documents get the level, empty for every issue, so no
  rebuild is needed.
- About 25 controllers move from the permission of the project to `IssueVisibility`. The tests of each must cover a
  restricted issue: this is the largest part of the work, and a missed check would leak an issue. A test lists every
  endpoint under `/api/issues/{key}` and checks that a user outside the level gets 404 from all of them.
- The guides of issues, projects and search, the API guide and the OpenAPI change, and ASVS 4.2.1 (access to
  objects) is reviewed again in `docs/security/asvs.md`.

## Options considered

- **Restriction by a list of users on each issue**, without levels. It is simple for one issue, but cannot be managed
  for many, and ignores groups and roles. Rejected.
- **Private projects only** (a project for the restricted issues). It needs no code, but boards, sprints and reports
  split across two projects. Kept as the advice until this is built.
- **Per-object permissions in authz-library.** Not needed: OpenDevTrack already decides the permissions on its
  issues (A1), and the levels are data of the issues.
