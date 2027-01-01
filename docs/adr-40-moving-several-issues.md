# ADR-40: Moving several issues to another project

Status: Accepted (1 January 2027; decided by the maintainer, each proposal of A to E accepted) — F5; amends ADR-27, point 7 («one issue at a time»), and completes ADR-28, E

## Context

An issue moves to another project from its page, one at a time (ADR-27). Who splits a project or hands over a part of
the backlog repeats the same dialog for each issue. In Jira the issues are chosen in a list and moved in one action.
ADR-27 left this for later, until the tables had bulk actions: Quadrava has them now, and the backlog uses them for
«Move to sprint…» and «Set epic…».

What there is today:

- **The single move** has a dry run that tells what would be lost, its subtasks and the children it leaves behind, and
  refuses a move that loses a value the request did not list (`fields.drop`).
- **The backlog's action on several issues** (`POST /api/projects/{key}/backlog/plan`) takes at most 200 issues of one
  project and moves all of them or none.
- **The tables**: the backlog has a selection; the list of a project and the search have none. The rows of the search do
  not say whether the user may move an issue.
- **A move clears the security level**, since levels belong to a project (ADR-34). The history says so, the dry run and
  the confirmation do not: who moves a reserved issue is not told that every member of the target will see it.

## Decision

1. **One endpoint for many issues.** `POST /api/issues/move` with `issues` (each with its `key` and `version`),
   `project`, `type`, `status`, `fields.drop` and `dryRun`. The single move keeps its endpoint and its answer. Both run
   the same code, so a rule of one is a rule of the other.
2. **First a dry run, then the move.** The dry run changes nothing and answers:
   - the issues that can move, each with its version, and the subtasks that go with them;
   - the issues that cannot, each with its reason: no `odt.issue.move` in its project, archived, already in the target,
     a subtask without its parent, a required field of the target with no value, a type that its children do not allow;
   - what is lost: custom fields, assignees and reviewers, epics, security levels, with the number of issues for each.

   An issue the user does not see is answered as a key that does not exist. A target the user does not see is a 404, and
   one where they cannot create issues a 403, as for a single move.
3. **The move is all or none** (A below), in one transaction. An issue that changed after the dry run answers 412 and
   nothing moves.
4. **Type and status** are chosen once and both may be empty. Without a type each issue keeps its own. Without a status
   each takes the one a single move would give it (the same code, else the first of the same category, else the first).
   A status is chosen only together with a type, since each type may have its own workflow.
5. **At most 200 issues in a request** (B below), as in the backlog. Their subtasks are not counted.
6. **The issues may come from several projects.** The permission, the custom fields and the versions are checked for
   each issue in its own project.
7. **Subtasks and epics.** A subtask moves only with its parent; chosen together with it, it counts once. An epic leaves
   behind the children that were not chosen, which lose it. Those chosen with their epic keep it (C below).
8. **The security level is in the confirmation** (D below), of the single move too: how many issues lose their level
   and that the members of the target will see them.
9. **The same traces as a single move.** Each issue has its history row, its `IssueMoved` event, its `issue.moved`
   webhook to both projects and its old key. In the target they take their numbers, and their place at the bottom of the
   backlog, in the order they had; issues of several projects go project by project.
10. **The screens.** «Move to project…» among the actions on the chosen rows of the backlog, of the list of a project and
    of the search, which get a selection. It is enabled when the user may move at least one of them (`_perm.move` in the
    rows). The dialog asks project, type and status; then one confirmation says what moves, what stays and why, and what
    is lost. When some cannot move, confirming moves the others. At the end a message says how many moved.

## Decided by the maintainer

Each proposal was accepted on 1 January 2027.

- **A. All or none, or a result for each issue.** Proposal: all or none, for the issues confirmed after the dry run. The
  user knows before confirming what will happen, and no selection is left half moved. Alternative: each issue on its
  own, with a list of those that failed; a change by someone else stops only that issue, but the user must read the list
  and try again.
- **B. The limit.** Proposal: 200, as in the backlog. Alternative: 50, one page of the backlog; shorter transactions, but
  more rounds for who splits a project.
- **C. Children chosen with their epic.** Proposal: they keep it, since both end in the same project. In a
  single move the children stay behind and lose it. Alternative: they always lose it; simpler,
  but moving a whole epic would mean setting it again by hand on every child.
- **D. Issues with a security level.** Proposal: they move, and the confirmation says that they lose it. Alternative:
  they cannot move with the others, only one at a time from their page; safer, but slower for who handles many.
- **E. Messages to the watchers.** Proposal: one for each issue, as for a single move, with the settings and the daily
  email digest there are. Alternative: one message for the whole action; less noise, but a new kind of message and one
  that no longer leads to an issue.

## Consequences

- No migration: no new permission and no new column.
- `IssueMover` splits into what one issue needs and what the request needs; the single move becomes a request of one. Its
  answer and its tests stay as they are, with one more field for the security level.
- The rows of all the issues, of their subtasks and of the children left behind are locked in one call and in the one
  order of ADR-39, after the workflows of the target. No new order of the locks.
- 200 issues with their subtasks are one long transaction that also holds the counter of the target: creating an issue
  there waits for its end. The time is measured with 200 issues of three subtasks each and written in this ADR.
- The rows of the search get `_perm.move`, with no query for each row.
- `docs/api.md`, `docs/openapi.json`, the guides of issues, boards and search and the changelog change with the code;
  the screens in English and Italian.
- Tests: the permission missing in one of the projects, another tenant, a security level, an archived issue, two users at
  once, subtasks with and without their parent, an epic with some of its children, a required field of the target, the
  limit, the events and webhooks of both projects; in a browser the three tables, the confirmation with issues that stay,
  in both languages, with axe-core.
- Archiving, deleting or editing several issues at once stay later decisions.

## Options considered

- **Repeat the single move from the screen**, a call for each row. No new API, but a failure halfway leaves the work half
  done, and an epic and its children would lose their tie. Rejected.
- **Moving in the background**, with a page for the progress. It has no limit, but needs a job, its state and its errors
  for a case that 200 issues at a time cover. Rejected; to be seen again if the measure above is too slow.
- **A mapping for each type and each field**, as in Jira's wizard. Complete, but heavy: three or four pages for who has
  the same workflow on both sides. Rejected, as in ADR-27.
