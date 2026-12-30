# ADR-38: Names for the statuses and transitions of a workflow

Status: Accepted (22 December 2026; decided by the maintainer, each proposal of A to C accepted) — F5; extends ADR-20

## Context

In Jira a status has a name, and that is what everybody reads. In OpenDevTrack a status is a code and a category
(`odt_workflow.status`), a transition a code. Only the built-in ones have a text, in the catalogues, in English and
Italian: `todo`, `in_progress`, `done`, and `start`, `finish`, `reopen`. A status added by a project shows its code,
`in_review`, to everybody. ADR-20 saw it and left it out: «names per status in two languages are a change of their own».

What there is today:

- **The code is the identity.** It is stored in issues, board columns, saved filters, automation rules, the history and
  the read models, and sent by the API and the webhooks. It never changes, and it means the same in every workflow of a
  project (one category per code, ADR-20 B.3).
- **The text is found in many places**, each from the code: the screens with `valueKey: values.status`, and the back end
  in four catalogues (columns of a board, mails and bell, export, search). The status button and the workflow window spell
  out the three built-in statuses in an expression.
- **The workflow window** draws the graph with the codes of the transitions on its edges, and has no line «This work item
  can be moved to».
- **Colours.** The button and the graph take them from the category. The tables take them from the code, so a status of
  the project is grey there whatever its category. The list of subtasks shows the category in place of the status.
- Other names written by a project are in one language: custom fields (ADR-11), link types (ADR-29).

## Decision

1. **A name beside the code, one per code in a project.** A new table `odt_workflow.status_name (project_id, code,
   name)`, with one row for each status that has a name. It belongs to the project and not to the row of a workflow, so
   the workflows of a project cannot disagree, a copied workflow needs nothing, and the history still reads the name of a
   status that was removed. A transition gets a column `name` in `odt_workflow.transition`: its code belongs to one
   workflow only.
2. **What is shown.** The name when there is one; else the text of the catalogue for the built-in codes, in the language
   of the user; else the code. Nothing changes for a project that writes no name: no name is made up from a code.
3. **One language.** The name is plain text in the language of the team, as for custom fields and link types
   (question A).
4. **The rules of a name**: 1 to 60 characters, trimmed, without control characters; different, ignoring case, from what
   the other statuses present in the project show in English or in Italian. Two transitions may have the same name.
5. **Who**: an admin of the project (`odt.project.edit`), in the workflow editor, as for everything else of a workflow.
   «New status» and «New transition» ask for the name first; «Edit» changes it. The change is in the administration log. It
   raises the version of every workflow of the project that has the status, so two admins cannot overwrite each other
   (412).
6. **The API is additive and the code stays the key.** Every request goes on taking codes. The status and the transition
   of a workflow get `name` (what the admin wrote, or null) and `label` (what to show, in the language of the request).
   Answers that carry a status get its label beside the code: `statusLabel` where the code is `status`, `label` where the
   row is a status. In a change of a status or transition a `name` left out changes nothing, an empty one removes it.
7. **Webhooks, guards and automation do not change**: `status` is the code there. `{status}` in the comment of a rule
   stays the code too.
8. **One place decides the text.** `Workflows` gives the label of a code in a project and a language, and the boards,
   mails, bell, export and move dialog use it; their copies of the three texts go. A mail or a message reads the name when
   it is written or shown, so a rename also changes the messages already in the bell.
9. **ODQL** goes on finding statuses by code, and by the names of the built-in ones. It also accepts the names given by
   the projects the user sees: `status = "In review"` finds the codes with that name. A code wins over a name. The
   suggestions show the name and write the code, so a filter built with them survives a rename (question C).
10. **The workflow window** gets the line «This work item can be moved to», with the statuses the user can reach now, and
    the names of the transitions on the edges.
11. **Boards.** A board without columns of its own has one per status, headed by its label. The columns written by hand
    keep listing codes.

### What needs Quadrava

In 0.43.0 a column takes its text, its colour and its filter from one value, translated by a key. A name comes from the
data, so tables need two things, optional for everybody else (request Q76):

- on a column of the tables: the field of the row that holds the text to show, and the field that picks the colour, while
  sorting, filters and groups stay on the value;
- on the changes of the activity feed: the fields that hold the texts of «from» and «to».

Everything else already takes a text from the data: the status button and its menu, the graph, the board, the donut and
the recent activity of the Summary.

### Two steps

- **Step 1, without Quadrava**: the names, the editor, the API, the status button with the statuses it leads to, the
  workflow window, boards, Summary, move dialog, mails, bell, export, ODQL.
- **Step 2, with the release that has Q76**: the name, and the colour of the category, in the issue list, search, backlog,
  dashboards, subtasks and linked work items; the names in the history of an issue. Until then those places show the code,
  as today. The phase closes with step 2.

## Questions for the maintainer (each proposal accepted)

- **A. One language or two.** Proposal: one name, as for custom fields and link types; the built-in statuses stay
  translated. Alternative: one name per language (`{"en": …, "it": …}`), better for a team that reads both, but two texts
  to keep for each status and a pattern that nothing else in the project has.
- **B. Renaming the built-in statuses.** Proposal: allowed. «In progress» can become «In sviluppo» in one project, the
  same text for both languages; removing the name brings the translation back. Alternative: only the statuses added by
  the project have a name; simpler to explain, but a project cannot adapt the three it starts with, as it can in Jira.
- **C. Names in ODQL.** Proposal: accepted, as point 9 says, since the name is all that a user sees. The cost: a filter
  typed with a name finds nothing after a rename. Alternative: codes only, and the suggestions translate; safer, but
  `status = "In review"` would fail with no visible reason. *Corrected on 30 December 2026:* a status that no visible
  project has, by code or by name, is refused with its position, as ADR-20 (A.3) says; so after a rename a filter typed
  with the old name says why it finds nothing.

## Consequences

- A new migration (V67) with the table and the column. No data to convert: the projects of today have no names.
- `docs/openapi.json`, `docs/api.md` and the guides of workflows, issues, search and boards change with the code.
- In a search over several projects one code can have different names. Each row shows the one of its project; the filter
  of the column goes by code and shows one of the names.
- An issue moved to another project (ADR-27) keeps matching its status by code, and its history reads the names of the
  project it is in now. Matching by name would be a change of ADR-27.
- Tests: the rules of point 4, a user without the right (403), two admins at once (412), a name shared by two workflows,
  a removed status in the history, the language of the built-in ones, ODQL by code and by name; in a browser the button
  and the window, in both languages.

## Options considered

- **A column `name` in `odt_workflow.status`.** The obvious place, but the same status is a row in each workflow of the
  project: every rename would have to write them all, and the name would go with a removed status, leaving its code in
  the history. Rejected.
- **Names in the catalogues of the screens.** They are files of the release, the same for every tenant. Rejected.
- **A readable text made from the code** (`in_review` → «In review»). No data and no editor, but no accents, no capital
  letters of one's own, and a change of what every project shows today. Rejected.
- **A code that can be renamed.** One concept in place of two, but it would break saved filters, rules and the programs
  that use the API at every rename. Rejected.
