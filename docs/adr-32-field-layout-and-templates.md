# ADR-32: Field layout and description templates per issue type

Status: Accepted (29 November 2026; decided by the maintainer, each proposal of A to C accepted) — F5

## Context

In Jira the fields an item shows depend on its project and type. A **field configuration** says which fields are
hidden or required, a **screen scheme** says which fields the create and edit screens show, and the gear on Details
lets an administrator choose which fields the panel shows and in what order. A bug may ask for a due date and show a
field «Severity», while an epic hides both. Jira also gives each type a **description template**, the text a new item
starts with («Steps to reproduce / Expected / Actual» for a bug), and the «…» of the page can apply a template later.

OpenDevTrack shows the same fields on every issue of every project. Details lists, after Key, Type and Parent:
Priority, Assignee, Reviewer, Team, Reporter, Start date, Due date and Labels. Planning holds the story points and the
sprint, and Time tracking holds the estimates. The custom fields of ADR-11 are defined per project and shown on every
type, through the `fieldsFrom` of Quadrava. Their `required_if` in CEL can already depend on the type
(`issue.type == 'bug'`). A new issue starts with an empty description. These are tasks T14 and T15 of the plan towards
Jira.

The screens are JSON documents reviewed before they are published (ADR-03), so a layout chosen at run time cannot
rewrite them. What they can do without new Quadrava is read the layout from a data source. A `visibleIf` hides a
field, a `requiredIf` marks it, and `fieldsFrom` already draws the custom fields from a list the service returns, in
its order.

## Decision

1. **A layout per project and issue type**, in `odt_issue.field_layout (project_id, issue_type, hidden text[],
   required text[], custom text[], template text, version)`, one row per type that has one. A type without a row
   behaves as today, so nothing changes until an administrator sets a layout.
   - `hidden` and `required` name **optional system fields**: `reviewer`, `team`, `startOn`, `dueOn`, `labels`,
     `points` and `originalEstimate`. Key, type, priority, status, reporter and the summary are always shown and keep
     their rules. The parent keeps the rules of ADR-28 (required for a subtask). Assignee stays as it is: in Jira too
     it is always on the page.
   - `custom` lists the **custom fields of the type, in their order**. A field not listed is not shown on that type.
     An empty list (not a missing row) means none. Without a row, every field of the project is shown in its order.
2. **What the layout does.**
   - **Screens:** Details, Create issue and the dialog of a new issue hide the hidden fields and mark the required
     ones. The custom fields come from `GET /api/projects/{key}/fields?type=` in the order of the layout. Planning hides
     the story points, and Time tracking hides the original estimate, when hidden.
   - **Service:** a required field must have a value when the issue is created. A `PATCH` that clears it is refused
     with 400 on the field, as `required_if` already is. A hidden field is only hidden: its value stays, the API still
     reads and writes it, and the search still finds it (question B).
   - **Type change:** changing the type of an issue, or moving it (ADR-27), checks the required fields of the new
     type, as Jira does.
3. **Description templates.** `template` is Markdown, at most 10 000 characters. Create issue fills the description
   with the template of the chosen type when the description is empty, and a new type puts its template in place of
   an untouched one. «Apply template» in the «+» menu of the page appends the template to the description. It is an
   item only when the type has one and the user may edit. Nothing is saved until the user saves, as for any edit.
4. **Who and where.** `odt.project.edit`, the same permission as the custom fields, manages the layout of the project
   from a new tab «Fields by type» of the project. It shows one card per type, with the system fields as a list of
   «Shown / Required / Hidden», the custom fields with their order, and the template in a `richtext` field.
   `GET|PUT /api/projects/{key}/layouts/{type}`. Every user who sees the project gets the layouts of the issue page
   in one call, `GET /api/projects/{key}/layouts`.
5. **History and audit.** A change of a layout is written to the log of the project (`project-log`), not to the
   history of the issues.

## Questions for the maintainer (each proposal accepted)

- **A. Order of the system fields.** Proposal: the system fields keep their order on the page and only the custom
  fields are ordered. A field order chosen at run time for the system fields would need Details built entirely from a
  list (`fieldsFrom` for every field, including lookups with their actions such as «Assign to me»). That is a request
  to Quadrava for a smaller gain. Alternative: ask Quadrava for it now.
- **B. A hidden field with a value.** Proposal: it stays on the issue, in the API, the export and the search, and is
  only not drawn, as in Jira. Alternative: the service refuses a value in a hidden field, which needs a migration rule
  for the values already there.
- **C. Templates.** Proposal: per project and type, inside the layout. Alternative: templates of the tenant that
  projects choose from, simpler for many projects with the same types but one more screen and table; or several
  named templates per type to pick from, as in the template galleries of Jira, at the price of a picker on Create
  issue.

## As built

- **`custom` may be absent** (`NULL`): the type keeps every custom field of the project in its order, as a type without
  a layout. The API says it with `allCustom`; an empty list still means none.
- **The template is applied in the form** (Quadrava 0.37.0, Q60): in a new issue, choosing a type puts its template
  in a description that is empty or still holds the template of another type (`onChange` of the type, `set` on
  `form.description`); «Apply template» in the «+» menu of the page appends it to the description and opens its
  editor, without saving. The service still fills an empty description of a new issue with the template of its
  type, for the first type of the form (Task, chosen before the user changes anything), the quick dialog and the
  API. A clone keeps the description of its original.
- **The custom fields of a new issue follow its type** (Quadrava 0.37.0, Q61): `issues/newFields` reads
  `GET /api/projects/{key}/fields?type={{form.type}}`, again when the type changes. The issue page reads them by
  its type, in the order of the layout.
- **The story points are checked by Planning**, which keeps them: `PUT /api/issues/{key}/plan` refuses to clear them
  when the type requires them. A new issue has no points yet, so they are not asked on create. A subtask cannot
  require them.
- **A required field is checked on every save** of the issue, as `required_if` is: an issue saved before a field became
  required must get it at its next change. A board move that changes a field checks it too.
- The issue answers its `layout` (`hidden`, `required`, `template`), which the screens read for `visibleIf` and the
  `validation` of the fields. A new issue reads `GET /api/projects/{key}/layouts`. The errors are
  `{path: "/dueOn", code: "fieldRequired"}`, on the field. The change of a layout is `customfield.layout_changed` in
  the log of the project, under the kind «Custom fields».
- The quick dialog has only type and summary: for a type that requires more fields it says to use the full form.

## Consequences

- One migration in `issue`, two endpoints, a tab of the project, the `visibleIf` and `requiredIf` of about ten fields
  on three screens, and the parameter `type` on the custom fields.
- The guides of issues and of projects, the API guide and the OpenAPI change, and the layout is in the export of a
  project if one is added later.
- ODQL does not change: it searches every field, shown or hidden.

## Options considered

- **Field configurations and screen schemes as in Jira**, shared across projects and mapped per type. They are
  powerful, but three levels of indirection (scheme → configuration → field) are what Jira administrators find
  hardest. Rejected for now: a layout per project and type covers what the plan asks for.
- **A layout per project only, not per type.** It is simpler, but the first example of the plan (a bug with a field
  an epic does not have) needs the type. Rejected.
- **Hidden fields refused by the API.** Stricter, but a layout change would make issues invalid. Kept as question B.
