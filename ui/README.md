# OpenDevTrack screens

The front end of OpenDevTrack is this Quadrava project: screens, navigation, themes and translations, as JSON documents
validated by the schemas of the pinned Quadrava version (0.45.0, ADR-01). No Angular code: the runtime image of Quadrava
loads them from the registry of the back end (module `uiregistry`, ADR-03).

| Path | Registry kind | What |
| --- | --- | --- |
| `project.json` | (not published) | Identifier `opendevtrack`, languages and themes; the runtime gets them from its configuration |
| `navigation.json` | `navigation/main` | Areas and items of the side bar, with the permission each one requires |
| `screens/*.json` | `screen/<id>` | One screen per file |
| `datasources/*.json` | `datasources/<id>` | Data sources shared by screens: `projects` (with members, the workflows and custom field definitions), `workflows` (one workflow, its statuses and transitions), `users`, `issues` (with transitions, comments, attachments, history and custom fields) |
| `themes/*.json` | `theme/<id>` | `odt-light` (the default) and `odt-dark`, with the palette of [brand/](../brand/README.md); `polar` («Polar night», from v0.24.0) and the other themes of the Quadrava examples (`examples/themes/*.json` of v0.40.0: `light`, `dark`, `classic`, `forest`, `graphite`, `high-contrast`, `lavender`, `midnight`, `ocean`, `sand`, `slate`, `sunset`), each with the logo and icons of `brand/` |
| `i18n/<lang>.json` | `messages/<lang>` | English and Italian texts, key → text; labels use `t('key', 'English default')` |

## Rules

- **Brand**: colours from `brand/README.md` (ink `#13233F`, teal text `#0F766E`, `HEAD` `#0D9488`/`#2DD4BF`, background
  `#F8FAFC`/`#0B1220`). The logos and icons are the files of `brand/`, as they are, in the asset pack `assets/odt.json`
  (Quadrava 0.31.0), which the themes name `asset:odt/logo` and so on ([below](#brand-asset-pack)). `polar` and the other themes of the Quadrava examples have
  their own palettes, chosen by the maintainer as options next to the two of the brand; their logo and icons are those of
  `brand/`, as in every theme.
- **Permissions**: an area, item or screen that needs one says so with `requires` (`odt.<resource>.<action>`, ADR-07).
  Global permissions with `can()`; those of a project role with the `_perm` the back end puts on each row and form
  (`/authz/check` also answers them for a `project` or `issue` resource, A1, but `_perm` needs no extra request).
- **Texts**: every visible text goes through `t()` and has its key in both catalogues. The shell texts of the runtime
  (`app.*`) are built into it in English and Italian; the catalogues keep only `app.title` and the names of the
  themes (`app.theme.<id>`), and a shell key here would override the built-in text.
- **Field widths** (Quadrava 0.13.0): forms use `layout: "flow"` and each field a `width` by what it holds: `xs`
  short codes, keys and estimates; `s` dates, statuses, priorities, types; `m` names, users, choices; `l` titles and
  free text of one line. Descriptions, labels and lists of choices have none and take a line of their own; so do the
  templates of the custom fields (`fieldsFrom`), by type. A field without `width` stops at 560px; the descriptions of
  an issue in `issue-detail` and of a project in `project-detail` have `width: "full"` (Quadrava 0.19.0, Q26) and
  take the whole line.
- **Icons** (Quadrava 0.19.0, Q27): every button and action has an `icon` before its text, by what it does: `plus`
  creates, `user-add` adds a person or a group, `edit` changes, `delete` removes, `save` saves, `move` plans or
  reorders, `play` starts or sends a test, `check` completes or turns on, `close` signs out or turns off, `link`,
  `eye` and `eye-invisible` for links and watching, `download` exports, `reload` delivers again or renews a secret,
  `filter` and `search` for filters and the search, `settings` for the project, `back` to the page above, `external`
  to another page, `clock-circle` (an Ant Design name, Quadrava 0.29.0, since the set has no clock) logs work. The
  views of the bar of a project (ADR-37) have Ant Design names too, as in Jira: `global` Summary, `unordered-list`
  List, `project` Board, `ordered-list` Backlog, `line-chart` Reports.
- **Issue page**: `issue-detail` is a `grid` of 12 columns, as the page of a work item in Jira: on the left (8)
  the summary and the description, two forms with `edit: inline` (Quadrava 0.27.0, Q43) on `issue`, between them the
  `menuButton` «+» (`display: icon`, T15: the popover of «Add subtask», a dialog with the dropzone of the attachments and a
  «Link work item», which opens `link-form` with `state.linking` and the step `focus` on its field `issue`, Quadrava
  0.34.0, Q55): the summary with `display: heading`; the screen has `shortcuts` (Quadrava 0.34.0, Q53): E and L and
  A the step `focus` on `description`, `labels` and `assignee`, K that of «Link work item», I `issues/assign`
  (`PATCH` with `assignee` and `version`) with the user, hidden to the assignee and to the reviewer, M the step
  `focus` on the writing box of `comment-thread` (Quadrava 0.35.0, Q56), and three `starters` under the empty box (Quadrava 0.36.0, Q59);
  each field saved on its own by `onSave` with `patchIssue`, then the sections Attachments, Subtasks («Child work items» on an epic: a `progress` and a `table` on `children`,
  «Add subtask» a `popover` with the summary that calls `addChild` with the `childType` of the answer, ADR-28), Linked
  work items and Activity (the activity feed of Quadrava 0.34.0, Q49: `comments` on `issues/activity` with
  `kindField: kind`, `changes` translated with `values.issue_field` and `values`, `filters`, `orderToggle` newest
  first, `orderBind` `state.activityOrder`, `workLog` with `minutes` and its own `onEdit` and `onDelete` (Quadrava 0.35.0, Q57): the dialog of the table of the work logs, the time from `minutes` as `2h 30m`, and `removeWorkLog`; every step that changed the issue refreshes `activity`); on the right (4) the section `issue-side`, which stays in view (`sticky`, Quadrava 0.43.0, Q75) with its first component `issue-head` fixed at its top (`stickyHeader`): a row with the status and, as icons, the flag, the menu Watchers, the votes, Copy link (the `copyLink` step, Quadrava 0.29.0, Q45), Share and the menu More actions, then Details, Planning and Time tracking (ADR-30: a `progress` of `timeSpentMinutes` against it plus `remainingEstimateMinutes`, the form `time-form` on `issue` with the two estimates saved by `patchIssue`, the table of `worklogs` (who and time spent, the start in the tooltip) (who, the start as `relative` and the time spent) with Edit, a `dialog` with `started` in a `datetime` field with `zone: offset` (Quadrava 0.35.0, Q58), as in «Log work», and Delete in «⋯» (`rowActionsInline: 0`), and «Log work», also in «…», a `dialog` on `addWorkLog`). Details and Planning are forms with `edit: inline` too (Quadrava 0.28.0, Q44: lookups and
  selects confirm on pick, checkboxes on toggle, the fields of `fieldsFrom` alike), each field saved on its own by
  `onSave`. The five inline forms of the page have `drafts` (Quadrava 0.43.0, Q74): a changed field stays open, with its
  own ✓, when another opens and when the source is read again, and a notice asks «Keep mine» or «Use theirs» when its
  saved value has changed; on a 412 they show `issues.changed_meanwhile` and refresh their source, so the text stays and
  the next ✓ goes with the new version. The issue forms call `patchIssue` (`issues/patch`, `PATCH /api/issues/{key}`): only the field that
  changed and the version; a custom field (`field` is then `custom.<key>`) goes by its key alone inside `custom`, so a
  custom field not yet saved, or changed by someone else, is not sent;
  Planning calls `savePlan` for the points, with the version of the points read from `plan` (`form.version`, in the
  body of the screen and in `boards/savePlan`; a body of a reference replaces the one of the data source, so both carry
  it): another save in between answers 412; an order or a sprint changed
  in between does not matter, because that version moves with the points only. It calls `moveToSprint` (`boards/backlogPlan`, the move of the backlog) for
  the sprint, a lookup on the columns of the backlog shown when `_perm.plan` (else its name as text). The two menus are `menuButton`s with `display: icon` (Quadrava 0.24.0, Q40): the eye with `count` (the
  watchers) and `pressed` (watching), whose menu has watch or stop and «Watchers», a `view` step with the table of
  the watchers and «Add watcher…», Share as an icon (a `dialog` with `tags` suggested from the members and a message), and «…» with Clone (a `dialog` for the summary, then `call` with `as` and `navigate` to the copy), Archive, Move (a `dialog` whose lookups read the targets and, from the project and type in `form`, their statuses; a dry run of `moveToProject`, an `if` with a `confirm` of what is lost, then the move), Export Word, OpenDocument and JSON (the `download` step on `export` with the format), Print (the `print`
  step) and Delete in `tone: danger`, whose confirm names the subtasks deleted with it (the `keys` of `children`).
  «Parent» in Details is the lookup `parentKey` on `parents` (the candidates for the type in `form`); `patchIssue`
  sends it as `parent`, since a field name has no dots. The parent is in the path above the title, as ADR-28 wants: an
  item of `breadcrumb` with `visibleIf` (Quadrava 0.33.0, #61), only on an issue that has one. «Assign to me» is an
  action under Assignee (Quadrava 0.33.0, Q47): its `value` `user.username` is saved through the `onSave` of the
  inline form, and it hides once the issue is the user's, and to its reviewer (who cannot be its assignee, #69). The flag
  and the votes are `button`s (Quadrava 0.25.1, Q41): the flag with `tone: danger` and `pressed`, shown only while
  flagged; the thumb with `count`, two buttons by `visibleIf` (vote, take the vote back). «Add flag» opens a
  `popover` under «…» for the optional comment. Buttons are icon-only unless a text is
  asked for; the label stays as the accessible name and the tooltip. The status is a `menuButton` (Quadrava
  0.23.0, Q39) on the data source `workflow`: its items are the transitions (a badge of the status they lead to,
  toned by its category) and «View workflow», a `view` step with a `graph` of the workflow. The texts come from the API
  (ADR-38), without a `valueKey`, which would win over the name of a built-in status: an item has `toLabel` as its badge
  and `name` as its text, not `label`, so the menu of a project that names no transition shows the badges alone. The nodes
  and the edges of the graph have `label`; the edges start without it (`edgeLabels: false`), as a large workflow is hard to
  read with every name on; a long text is shortened on the button and in the graph, whole in the tooltip (Quadrava
  0.44.0, Q77). Content and Details are two
  forms on the same `issue`, saved by `saveContent` (the values in `form`) and `saveDetails`: each sends its own fields and takes the
  others from `data.issue`, so that a save never empties the other box.
- **Project page**: `project-detail` has the tabs General (the form, its buttons and those of the permission scheme
  and the administration log), Boards, Members, Groups, Workflows and Custom fields, in a card (a `section` without a
  title). Each of the last five has the button that adds to it above its table; the label of the tab is its heading.
- **Bar of a project** (ADR-37): `project-summary`, `issue-list`, `board`, `backlog`, `project-dashboard` and
  `project-detail` name the bar of links `project` of `navigation.json` (`"tabBar": "project"`, Quadrava 0.38.0), as do `project-log` and `webhook-list`: its
  items read the key from `params.key` (every link to a `board` passes it too), and Board opens
  `data.projectBoards[0]` (`boards/ofProject`, declared by each screen of the bar), current on every board
  (`currentBy: "screen"`); with no board, the item `board-none` opens `project-boards` («New board»). On `board`
  a `menuButton` lists `boards/ofProject` and ends with «New board» (the dialog of `project-detail`, then the new
  board opens through `as`). Its `more` (Quadrava 0.39.0) is the «…» of the project: «Archived issues», for every member, opens `search` with
  `q` = `project = KEY AND archived = true` (ADR-39); Settings, Administration log and Webhooks are for
  `data.project._perm.edit`. A project opens on `project-summary`, which reads
  `reports/overview`, `reports/breakdown` (one data source per `by`) and `reports/activity` (a `comments` feed by day,
  with `item`, scrolling past 600 pixels; the donut reads `label` of the statuses and the feed `statusLabel`, the texts
  made by the back end, ADR-38), with `state.assignee` as the filter; its parts are two `box` columns in a `grid`, as a grid stretches the cells of a row.
- **Lanes of a board** (Quadrava 0.22.0, Q38): `board` has `moveAcrossLanes`; `moveIf` lets a card change lane
  only with `row._perm.lane` (`odt.issue.edit`), written as a change (`lane == fromLane || …`), and `onMove` asks
  for confirmation with `laneLabel` before sending `lane` (empty for the lane of nobody, null when it stays).
- **Breadcrumbs** (Quadrava 0.21.0, Q37): the screens of the menu show its path; every other screen declares its own
  `breadcrumb`, the path up to the menu: Projects, then the project by its key (`params.key`, which every screen of a
  project has, so no screen loads the project only for it), then the page above it if any, then the screen itself.
  The record at the end is named by its data source with `has()` (`has(data.board) ? data.board.name : ''`), so the
  label is empty while it loads. Every item but the last one has `navigate`.
- **Validation**: `quadrava validate ui` (the Quadrava CLI, in CI) checks the documents as the runtime reads them:
  schemas, references to data sources, CEL expressions, themes and catalogues. In the back end, `SchemaValidationTest`
  checks them with the validator of the registry and `UiCataloguesTest` that every `t('key')` is in both catalogues.

## Publishing

The Quadrava CLI (`@logicwarez/quadrava-cli@0.45.0`, the version of the runtime) is on npmjs and needs no token to
install. From the root of the repository, with a Keycloak access token of the client `opendevtrack-tools` in `QUADRAVA_TOKEN`:

```bash
npx --yes @logicwarez/quadrava-cli@0.45.0 validate ui
npx --yes @logicwarez/quadrava-cli@0.45.0 publish ui --registry http://localhost:28080 --app opendevtrack --env development
```

The same command publishes to `testing` and `production`: the registry has no protected environments (ADR-12), the
review is the one of the code before it reaches `main`.

`e2e/authz/run.sh up` publishes it to `development` as `mario.rossi` and starts the runtime on it
(http://localhost:28090).

## Comments and messages

The Activity of `issue-detail` is the `comments` thread of Quadrava: Markdown with `@` to pick a member
(`assignees`), posted through `issues/addComment`. The box shows to
those who may comment (`postIf` on `data.issue._perm.comment`, the answer the issue form loads; Quadrava 0.8.0, Q9). The author edits a comment in
place and deletes it, an admin of the project deletes those of others (`editIf`, `deleteIf` on the `_perm` of the
comment; Quadrava 0.10.0, Q8); an edited comment is marked as such (`editedField`). The bell of the shell reads `/api/notifications` (`notifications` in `navigation.json`, every
60 seconds) and opens the issue of a message.

## Labels

The labels of an issue are a `tags` field in `issue-new` and `issue-detail` (Quadrava 0.10.0, Q5), with the labels
already used in the project as suggestions (`issues/labels`); the back end keeps them in lower case and refuses
spaces. `search` and `issue-list` show them in a column.

## Due date and reviewer

`issue-new` and `issue-detail` have «Reviewer» (a lookup of the members, as «Assignee») and «Due date» (a `date` field)
(ADR-19). `issue-list` and the results of `search` show «Due» and, past it and not done, a badge «Overdue» from the
field `overdue` of the rows: the `badges` of a Quadrava column colour by value, so the back end gives the value.

The column «Status» of `issue-list`, `search`, `backlog`, `dashboard`, and of the subtasks and the linked work items of
`issue-detail`, has `textField` `statusLabel`, and `toneField` `category` with its `tones` (ADR-38, Quadrava 0.44.0,
Q76): the text is the name that the back end gives, the colour that of the category, also for a status added by a
project. The badge of a status in the recent activity of `project-summary` takes its colour in the same way (Quadrava 0.45.0,
Q81). Sorting, filters, groups and the requests go on working on `field`, the code. In a `serverDataTable` the choices
of the filter and the headers of the groups come from the service without rows, and take the text of the first loaded
row with that code. Without one they read the text of `valueKey`, which stays for this: the name of a built-in status,
else the code. The `changes` of the two activity feeds (`issue-detail`, `project-summary`) have `fromTextField`
`fromLabel` and `toTextField` `toLabel`, empty but for a change of status or of the archive: the other fields go on with
`valueKey`.

An archived issue (ADR-39) is named with a word wherever another screen shows it. The subtasks (or child work items) and
the linked work items of `issue-detail` have a column `archived` (badge, `valueKey` `values.issue_archived`), shown only
when one of their rows needs it (`visibleIf` with `exists`); the breadcrumb of an archived parent, the label of the field
`parentKey`, the column Epic of `backlog` (`textField` `parentLabel`, from the back end; sorting and filters stay on
`parent`) and the items of the recent activity of `project-summary` say it too. The two activity feeds take the name of
the field `archived` of the history from `values.issue_field.archived`, and its values from the back end. The confirmation
of a delete names the archived children that go with the issue (`archivedKeys` of `issues/children`).

On the page of the issue, «Archive» in the «…» menu (`data.issue._perm.archive`) asks once, with one sentence for each thing
that applies (not done; its subtasks, or the child work items that stay; the sprint it leaves, from `plan` and `workflow`),
then calls `issues/archive` with the `version` of the page. The page of an archived issue (`data.issue.archived`) starts with
the notice `issue-archived`, an `alert` with who archived it (`archivedBy`) and the day (`archivedAt`, `fmtDate`) beside
«Restore» (`data.issue._perm.restore`, `issues/restore`), the one command there with its word. A subtask of an archived
parent (`data.issue.restoreParentFirst`) is told to restore the parent first, without its key when the user does not see
it (`data.issue.parent` is null). The other commands follow `_perm` of the issue and of the rows, so the two calls refresh
links, attachments and work logs too, also when they are refused (409, 412); «Add watcher…» reads `_perm.watchers`.

## Templates and fields by type

`issue-new` follows the layout of the type chosen (ADR-32): the `onChange` of `type` writes `form.description` with
the template of the type while the description is empty or still a template (Quadrava 0.37.0, Q60), and
`issues/newFields` has `params.type` `{{ form.type }}`, so `fieldsFrom` reloads with the type (Q61). In
`issue-detail`, «Apply template» in the «+» menu is a `set` with `form: "issue-description-form"`, which opens the
inline editor with the template appended. The tables of the section Development open the pages on the host with a
row action `externalHref` (Q62).

## Attachments

The Attachments section of `issue-detail` lists the attachments, with remove for whoever may; under them a `file`
input with `display: dropzone` (Quadrava 0.26.0, Q42), a dashed area with «Add attachment» and the limit as its
`hint`, uploads files at once, chosen or dropped, `multiple` up to 10 with a progress each (Quadrava 0.34.0, Q52;
`issues/uploadAttachment`, shown when `data.issue._perm.attach`); the first column draws `thumbnail` with the
format `image` and «Preview» (`eye`, on pictures and PDFs) runs the step `preview` on `attachments` from `url`; after the upload a `set` step empties the input, so the last file is not shown again.
Linked work items is a `dataTable` grouped by `relation` (the headers take its `valueKey`) and has «Add linked work item», `tone: neutral`, in a `box` with `variant: dashed`, the same look: it sets `state.linking`, which shows the form `link-form` (`layout: flow`, relation and a lookup on `linkCandidates`) in place of the box; «Link» calls `addLink` with the fields of the form and hides it again.
The name of a file downloads it
(`href` of the column, Quadrava 0.9.0, request Q10), and the field allows 25 MB, as the back end: the runtime image
forwards requests up to `QUADRAVA_MAX_BODY_SIZE` (100m by default, 26m in `e2e/authz/compose.yaml`; request Q11).

## Brand in the browser tab

The title of the tab is `brand.name` of the active theme and its icons are `brand.icons` (`svg`, `png32`,
`appleTouch`), images of the pack `odt`. Until the theme is loaded the tab reads «Quadrava».

## Brand asset pack

`assets/odt.json` is the asset pack `odt` (ADR-29 of Quadrava, 0.31.0) made from `brand/pack.json`, which lists the
files of `brand/` the themes use (logos, mark, tab icons) as images. The Quadrava CLI keeps them as they are: PNG
files byte for byte and, from 0.32.0, SVG files with their drawing untouched (it removes only scripts, event
attributes, links and embedded rasters, which the files of `brand/` do not have). `quadrava publish`
publishes the pack to the registry with the entries the themes use, so the runtime needs no files mounted. After a
change in `brand/` or `brand/pack.json`, rebuild it from a zip of the folder (`zip -r` on Linux and macOS,
`tar -a -cf` on Windows):

```
cd brand && zip -r ../odt-brand.zip pack.json svg png && cd ..
npx --yes @logicwarez/quadrava-cli@0.45.0 assets add odt-brand.zip ui
```

## Workflow

The Workflows tab of `project-detail` (ADR-20, B) lists the workflows of the project (name, default, the issue types
each one serves, how many statuses and transitions), with New workflow above the table (a copy of the default), Open
and Remove (only a workflow that serves no type, not the default). `workflow-detail` (params `key`, `workflow`; data
sources `workflows/*`) shows one: its name and the issue types it serves (read-only for the default, which serves the
types no other workflow maps), saved together; then a table of the statuses (position, label, code, category, how many
issues of its types) and one of the transitions (label, code, from, to, condition), with New status and New transition
among the buttons and Edit and Remove on each row, for an admin of the project (ADR-20, A). Removing a status asks
where its issues go (a lookup on the statuses). The rows carry the version of the workflow: a change made on an older
copy answers 412 and the screen says so. The text of a status or a transition is the `label` of the back end (the name
given by an admin, else the built-in text in the language of the user, else the code: ADR-38), so the tables have no
`valueKey` on it, and the code has a column of its own; the lookups show the label and send the code. New and Edit
have the field `name`: it starts from the `name` of the row, never from its label, so a built-in text is not saved as
a name, and a cleared one is sent as an empty text, which removes it. A name already shown by another status answers
409. Categories are `values.category.*`.

## Boards and backlog

`board` is the generic screen of ADR-06 (params `board`): the `kanban` of Quadrava with the columns and the cards of
the back end (`columnsFrom`), one component whose lanes follow `data.board.lane`
(`laneField` and `lanes` as expressions, Q12); a flagged card has a `highlight` (Quadrava 0.30.0, Q46), as
the rows of `issue-list` (`flagged` in the rows of the list) and, from Quadrava 0.32.0 (Q50), those of the
`serverDataTable` of `backlog`, `search` and `dashboard` (`flag` in the rows of the search). `backlog` (params `key`) is a search (ADR-26): the query field
of `search`, filled with the sprints not completed and the backlog of the project in their order, and a
`serverDataTable` on `search/active` grouped by `sprint` (also groupable by `team`, as in `search`: `active` is the search
with `activeOnly`, so that no archived issue shows here, whatever is written in the query, ADR-39), with the row actions «Move to sprint…» (a `lookup` on
`boards/planColumns`, the sprints of the row's project) and «To the top», «To the bottom» (`boards/backlogPlan`),
and a selection (`state.chosen`, by key) with the bulk action «Move to sprint…» (`boards/projectColumns`,
`boards/backlogPlanMany`, Q28), on for rows of the project only. A `menuButton` «Epic» above the query (`issues/epics`, the
chosen one in `state.epicName`, cleared when the query is changed by hand) sets `parent = KEY` in the query, «All
issues» and «Without epic» set it back, and the table has the column Epic and «Set epic…» per row and for the selection
(`issues/setEpic`, a lookup on `issues/epics`, when `_perm.edit`); «New sprint» above it; the sprints are in `sprint-list` (Sprints, after Backlog in the bar: new, start, complete,
edit, remove). `board-list` (Projects › Boards) lists
the boards of the projects of the user; `project-detail` manages those of a project and `issue-detail` sets the story
points. A card opens its issue (`onOpen`) and its badges show the values in the language of the user (`valueKey`):
both from Q12, Quadrava 0.11.1. A board may have an ODQL filter (ADR-16), set in the dialogs of `project-detail`
and checked as one types (`search/check`), shown above the board when it has one.

## Search

`search` (Projects › Search, params `q`) is the ODQL search of ADR-16: a text field that suggests fields, operators
and values as one types (`suggest` from `/api/search/words`), the results in a `serverDataTable` with column filters
and groups computed by the back end, and the saved filters below (use, edit, remove; save the current query as a new
one). The field checks the query on the back end as one types and says where it is wrong; Enter runs it.
`issue-list` (List of the bar of a project) is the same search on one project, with no Project column and no table
of saved filters, starting from `project = KEY ORDER BY updated DESC` (or `q`). Its source is `search/active`, the search
with `activeOnly`: the list of a project never has archived issues, which `search` shows to a query that names
`archived` (ADR-39). The column Time spent (ADR-30) is sortable; the
estimates are in the rows of the API but not columns, since the table has no chooser of columns.

The top bar (`topBar` in `navigation.json`, Quadrava 0.34.0, Q54) is the screen `top-bar`: a `search` on
`search/quick` (`/api/search/quick`, `summary` with `key` under it) whose `onPick` opens `issue-detail` and whose
`onSubmit` opens `search` with `q` = `text ~ "…"`, and «Create» (`plus`, icon only), shown when
`projects/creatable` (`/api/projects?creatable=true`) is not empty, which runs `openScreen` on `issue-create`: a window
with project (a lookup on the same source), type and summary that calls `issues/quickCreate`, says «WEB-19 created» and
runs `close`.

## Dashboards

`dashboard` (Home › Dashboard, the first screen) is the personal dashboard of ADR-17: six indicators («Overdue» and «In review by me» from
ADR-19), the user's open
issues (`serverDataTable` on the search) and their filters marked «On my dashboard» with what each finds.
`project-dashboard` (params `key`, from the «Dashboard» button of `project-detail`): indicators, burndown, velocity,
cumulative flow and created vs resolved, on the `stats` and `chart` of Quadrava. The days are ISO dates with
`categoryFormat: "date"`: the chart leaves out the labels that do not fit and shortens them (Q14, Quadrava 0.12.0).
The sprint of the burndown is a `lookup` in an `input` bound to `state.sprint`, passed as `sprint` to `reports/burndown`
(which reloads when it changes); empty, the back end takes the active sprint, else the last one.

## Notification settings

`notification-settings` is the «Notifications» section of the settings dialog (`settings` in `navigation.json`, from
the user menu; Q13, Quadrava 0.12.0), the form of ADR-18: the address of the mails, read only, and for each kind a
switch (in the application) and a choice (by email: off, at once, in the daily summary), whose rows come from the back
end (`fieldsFrom` into `channels`). When the installation has no mail server it says so. The screen has no title: the
tab names it. `/?settings=notification-settings` opens the dialog on it (Q15, Quadrava 0.12.1), the link in the footer
of the mails; the query parameter `settings` belongs to the shell, so no screen takes one with that name.

## Webhooks

`webhook-list` (params `key`, from «Webhooks» in the `more` of the bar `project`, shown to the admins of the project) and
`webhook-detail` (params `key` and `id`), on `datasources/webhooks.json` (ADR-21, B). The list has New, Edit, «Send a
test», «New secret» and Remove; the secret is shown once, in a dialog with a read-only field after the creation or
the rotation. The answer of a `call` with `as` stays in its own sequence, so the dialog of the creation passes the
secret to the next one through `state.secret`, emptied afterwards. `webhook-detail` shows the last 50 deliveries with
«Deliver again».

ADR-21 puts the webhooks in a section of `project-detail`. They are a screen of their own because the list answers
403 to whoever is not an admin of the project, and a data source of a screen loads for everybody who opens it: a
member would see the table fail. The value `*` (every event, those added later too) shows
as «All events»: a key of the catalogues cannot hold `*`, so `optionKeys` and `valueKeys` (Quadrava 0.14.0) give it
the key `values.webhook_event.all`.

## Administration

The area `admin` (ADR-22), shown to whoever holds `authz.rbac.manage` in the tenant of the session, on
`datasources/admin.json`, which calls the admin API of authz-library 2.2.0 (`/api/v1/admin`) as it is:

- `admin-users`: the users of the tenant and their roles. «Add user» creates the user (user name, email) and gives
  the roles; a user already known in another tenant answers 409, and the roles are given all the same. Row actions:
  Roles (replaces the roles of the user in the tenant), «Sign out everywhere» (`DELETE /bff/admin/users/{u}/sessions`,
  shown with `authz.session.revoke`), Turn off and Turn on (only for the global admin: authz-library changes a user
  only with `authz.rbac.manageglobal`).
- `admin-roles`: the global roles with their permissions; the global admin edits the description and the permissions
  of those that are not system roles.
- `admin-tenants` (`authz.rbac.manageglobal`): the tenants, and «New tenant».
- `admin-access-log`: the last 200 entries of the log of authz-library, with the actions and kinds translated.
- `admin-config-log` (`odt.project.admin`): the audit log of the administration of OpenDevTrack (ADR-22), the newest
  500, filtered by project, user, kind and days (inputs bound to `state`, so the table reloads by itself). The
  column «Changes» names the fields as the API does (`role`, `name`…): they are not translated.
- `project-log` (params `key`): the same log for one project, opened by «Administration log» in the `more` of
  the bar `project`, shown to the admins of the project. A screen of its own and not a table in `project-detail`:
  every GET data source of a screen loads, so the members who are not admins would get a 403.
- `admin-groups` and `admin-group-detail` (params `id`) (`odt.project.admin`): the groups of the tenant (New, Edit,
  Remove, Open) and the members of one (Add member with a lookup on the users, Remove). A multiselect cannot list the
  users (the options of Quadrava are static), so members are added one at a time. A removal that would leave a project
  without an admin answers 409 and the toast says so.
- `admin-teams` and `admin-team-detail` (params `id`) (`odt.project.browse`, ADR-31): the teams of the tenant, which
  everyone reads; New, Edit (name, description, lead) and Remove follow `can('odt.project.admin')` and `_perm`, and
  Add member and Remove on a team follow `_perm.members` (the admin or the lead). The Team of an issue is the lookup
  `team` on `issues/teams` in Details, after Reviewer, and in `issue-new`, by name; the search has the column Team.
- `admin-permission-schemes` (`odt.project.admin`, the admin of the projects of the tenant): the permission schemes of
  OpenDevTrack (`/api/permission-schemes`), New (a copy of the default), Edit (name, description, the permissions of
  each project role), Remove (not the default, not one in use). A refused change (400) says the rules: every role sees
  the issues, the admin always edits the project and manages its members.
- `admin-link-types` (`odt.project.admin`): the link types of the tenant (`/api/link-types`, ADR-29) with their links,
  New (code and a description from each end), Edit (the descriptions) and Remove: a type with no links after a
  confirm, one in use with a dialog that moves its links to another type, a lookup on `/api/link-types?except=` with
  the code of the row, or deletes them when it is left empty. On `issue-detail` the relation of «Add linked work item»
  is a lookup on `/api/link-types/relations`, and the links are grouped by their `label`.

Each item has its own `requires`; an area with no item to show is hidden, so the area shows to the admin of the users
and to the admin of the projects alike. In `project-detail` the form shows the scheme of the project, and «Change the
permission scheme» (for whoever edits the project) picks another one with a lookup on the schemes. It is a button of
its own under the form, with its own dialog, since it does not save the fields of the form; the actions of the form
wrap when they do not fit (Quadrava 0.14.0, Q17). The members table of `project-detail` shows through which groups a
user is a member, and a «Groups» table under it lists the groups of the project with Change role and Remove; «Add
group» is the button of that table.

Passwords and sign-in stay in Keycloak, and the users screen says so. ADR-22 asks for a link to the console of
Keycloak for the tenant: there is no address of the console in the configuration of the front end, so the text names
it without a link. The roles and permissions in the pickers are static lists (the options of Quadrava are strings):
the role of global admin is offered to the admin of a tenant too, and authz-library refuses it with 403. It refuses
with 403 a change to one's own roles too; the toast names both reasons, since the screen cannot tell them apart.
