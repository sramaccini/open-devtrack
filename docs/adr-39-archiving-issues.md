# ADR-39: Archiving issues

Status: Accepted (30 December 2026; decided by the maintainer, each proposal of A to D accepted) — F5; extends ADR-16
and ADR-28

## Context

In Jira an issue that is no longer needed, but must not be lost, is **archived**: it leaves the boards, the backlog and
the search, becomes read-only, and can be restored. OpenDevTrack only has delete (`odt.issue.delete`), which takes the
comments, the attachments and the logged work with it, so old issues either stay in every list or are lost. This is
what is left of T12 of the plan towards Jira.

What there is today:

- **Delete** takes the subtasks with their parent and leaves the children of an epic without one (ADR-28, C). Every
  module hears of it from one event for each issue.
- **Move** (ADR-27) has a permission, an endpoint and an event of its own: the model for this decision.
- **Search and reports read their own copies** (`odt_search.issue_doc`, `odt_reporting.issue_state`), written after the
  commit from the events.
- **The issue says what the user may do** (`_perm`), and the page shows its commands from it.

The maintainer has already chosen what archiving means for its users (30 December 2026): points 1 to 9 write those
choices down and complete them. The questions A to D are what the choices left open, and the proposal of each was
accepted.

## Decision

1. **Archived is a mark on the issue, not a status.** The status, the fields and the key stay as they are.
   `odt_issue.issue` gets `archived_at`, `archived_by` and `archived_with` (the parent it was archived with, empty when
   archived on its own). Any issue can be archived, in any status; the confirmation warns when it is not done. No reason
   is asked.
2. **An archived issue is read-only.** Every change by a user is refused with 409 and a text that says to restore it
   first: fields, status, plan, comments, attachments, work logs, links, votes, flag, move. What stays:
   - reading it, its print and its exports, sharing it, watching it or no longer watching it;
   - its clone, which is a new active issue; its link «clones» is the one link that may still reach an archived issue;
   - its delete, by who has `odt.issue.delete`, with the confirmation of today.

   In `_perm` everything else is false, so the page and the programs that read it need no rule of their own.
3. **One new permission, `odt.issue.archive`**, for archive and restore. The migration gives it to the role admin of
   the existing schemes, as for `odt.issue.move`.
4. **The hierarchy.**
   - Archiving a story, task or bug archives its active subtasks with it; the confirmation lists them. Restoring it
     restores those, and not a subtask that had been archived on its own before.
   - A subtask can be archived alone: it leaves the list and the progress of its parent. It is restored alone, but not
     while its parent is archived (409).
   - The children of an archived epic stay active and keep it as their parent, shown as archived. This is not what a
     delete does, because a restore must bring everything back.
   - A parent that is moved or deleted takes its archived subtasks along, still archived; the confirmation lists them.
5. **Sprints.** An archived issue leaves the active sprint, or a planned one, and the confirmation says so. A restore
   puts it in the backlog, not back in the sprint. An issue already done stays in the active sprint until it is
   completed (question A). Completed sprints do not change.
6. **Where it is not seen, and where it is.**
   - Boards, backlog, issue list, panel of the epics, and the choices of a parent or of an issue to link never show it,
     whatever the filter of the board says.
   - ODQL gets the field `archived` (`true` or `false`). A query that does not name it finds active issues only;
     `archived = true` finds the archived ones, and `archived IN (true, false)` all. A filter saved today keeps
     its meaning.
   - The page of a project gets «Archived issues» in its «…» menu: the search with `project = WEB AND archived = true`.
   - Links, the parent of an issue and the activity of a project still show it, with the label «Archived».
   - Its page opens by its key, and by an old key as in ADR-27. A notice at the top says who archived it and when, with
     the button to restore it for who may.
   - Who may not see an issue (another tenant, a security level) gets 404, archived or not.
7. **Reports.**
   - What happened stays: velocity, burndown of completed sprints, created and resolved, cycle time and logged time
     count archived issues.
   - What there is now leaves them out: all the numbers of the Summary (ADR-37), open and in progress on the dashboard
     of a project, the personal dashboard. They match the lists.
   - The cumulative flow has a row for each day: the days before the archive keep the issue, the days after do not.
8. **Events.** `IssueArchived` and `IssueRestored`, one for each issue, read by each module as `IssueMoved` is.
   - History: a line «archived» or «restored», with who and when.
   - Webhooks: `issue.archived` and `issue.restored`, with `key`, `url` and, for a subtask, `with`: the key of the parent
     it followed.
   - Notifications: a new kind for watchers, assignee and reporter, with their preferences and never to who did it; one
     for the parent, none for the subtasks that followed it.
   - Automation rules have no trigger for them, and a rule that reaches an archived issue skips it: that is not an
     error of the rule.
   - The Development panel goes on recording branches, commits and pull requests. It has never changed a status.
9. **The API** (additive within 1.x). `POST /api/issues/{key}/archive` and `POST /api/issues/{key}/restore`, with the
   `version` read: 403 without the permission, 409 when it is already so, 412 when the issue has changed. The issue gets
   `archived`, `archivedAt` and `archivedBy`; `_perm` gets `archive` and `restore`; a linked issue, a child and a parent
   get `archived`. `GET /api/projects/{key}/issues` leaves archived issues out, unless asked with `archived=true`.

Nothing new is needed from Quadrava: the `alert` block, the row and page menus and the confirmations are in 0.45.0.

## Questions for the maintainer (each proposal accepted)

- **A. A done issue in the active sprint.** Two of the choices meet here: an archived issue leaves the sprint, and the
  reports on the past do not change. The points done are counted when the sprint is completed, from the issues in it, so
  a done issue that left would be missing from the velocity. Proposal: a done issue stays in the active sprint until it
  is completed, out of sight on the board, and counts; an issue not done leaves at once. Alternative: all leave at once
  and the confirmation says how many points the sprint loses; one rule, but tidying up the board lowers the velocity.
- **B. Changes that come from the settings, not from a user of the issue.** Proposal: they still reach archived issues,
  so that a restore never brings back something that no longer exists: a status removed from a workflow (ADR-20), a team
  deleted (ADR-31), a user forgotten (ADR-24; `archived_by` too). A security level used by an archived issue still
  cannot be deleted: `level = X AND archived = true` finds those issues, to restore or delete. Alternative: leave them
  untouched and repair them at the restore; the archive stays as it was, but every restore has to know every change
  made in the meantime.
- **C. The place after a restore.** Proposal: the issue keeps its rank and its story points while archived, and goes
  back to the same place of the backlog. Alternative: the bottom of the backlog, as for a moved issue; easier to notice
  as new work, but restoring something archived by mistake loses its order.
- **D. The ties of an active issue with an archived one.** Proposal: no new tie (an archived epic is not offered as
  parent, a new link to an archived issue is refused), while one that exists can be removed from the active side, since
  that is an edit of the active issue. Alternative: nothing can be removed until the archived one is restored; stricter,
  but a story could not leave an archived epic.

## Consequences

- Migrations from V68 on: the three columns, the permission in the schemes, `archived` in the copies of search and
  reports. No data to convert: no issue is archived today.
- Every write on an issue needs the check of point 2, in `issue`, `collaboration` and `agile`. It belongs in one place
  that they all call, with a test that goes through all the write endpoints of the API, so that one added later cannot
  forget it.
- A comment or a file that must be removed for good from an archived issue needs a restore first, or the delete of the
  issue.
- The search adds a condition to almost every query: the load test of `docs/search-load.md` is run again, with every
  p95 still under 0.6 s.
- `docs/openapi.json`, `docs/api.md`, the catalogue of permissions and the guides of issues, search, boards, workflows
  (the permissions in guards) and notifications change with the code; the screens in English and Italian.
- Tests: the permission (403), another tenant and a security level (404), two users at once (412), subtasks archived
  before and with their parent, an epic and its children, a sprint active, planned and completed, search with and
  without the field, the numbers of point 7, one notification only, a rule that skips; in a browser the confirmation,
  the notice and the restore, in both languages, with axe-core.
- One issue at a time. Archiving several from a table, or by a rule after some months, is a later decision.

## Options considered

- **A status «Archived».** No new concept, but every workflow would need it, the status the issue had would be lost,
  and guards and required fields would decide what can be archived. Rejected.
- **A soft delete** (delete hides, a bin restores). It protects from mistakes, but it is not an archive: a deleted issue
  is expected to go away, also for the protection of personal data. Rejected.
- **Moving the issues to an archive project** (possible today with ADR-27). No code, but the key changes, custom fields
  can be lost and the reports of the source count without them. Rejected.
- **Hidden but editable.** Fewer checks, but work could go on in issues that no list shows. Rejected by the maintainer.
- **Two permissions, for archive and for restore**, as in Jira. More control, but one more entry in every scheme for a
  case nobody has asked for. Rejected by the maintainer.
- **A switch «Include archived» on the search page.** Easier to discover, but the entry in the project menu does that
  already. Rejected by the maintainer.
