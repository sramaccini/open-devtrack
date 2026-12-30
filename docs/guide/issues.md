# Issues

An issue is one piece of work of a project: a task, a bug, a story or an epic. Its key is the key of the project and
a number (`WEB-4`), and it never changes.

## The list of a project

![The issues of a project](images/issue-list.png)

**List**, in the bar of a project, or «Issues» from the list of projects, is the search of the issues of that project:
the query starts as `project = WEB ORDER BY updated DESC`, the most recently updated first, and changes as in
[Search and ODQL](search.md), with its suggestions. The columns sort, filter and group the results, as in the
search; «Late» shows «Overdue» for an issue past its due date and not done. The button next to the query saves it as a
filter, found then in Search and on the dashboard. «New issue» creates an issue.

## A new issue

![A new issue](images/issue-new.png)

Developers and admins of the project create issues. The fields:

| Field | What |
| --- | --- |
| Summary | One line: what it is about. Required |
| Type | Task, Bug, Story, Epic or Subtask ([below](#parent-and-subtasks)). Required |
| Parent | The epic of a story, task or bug, or the story, task or bug of a subtask, in the same project. Required for a subtask |
| Priority | Lowest, Low, Medium, High or Highest. Required |
| Assignee | The member who does it; «Assign to me» under the field, for developers and admins when the issue is not yours yet and you are not its reviewer |
| Reviewer | The member who checks it: not the assignee |
| Start date | The day the work should start, as in Jira; never after the due date |
| Due date | The day it should be done. Past it, and not done, the issue is overdue |
| Labels | Words that group issues across types: lower-case letters, digits, dots, dashes and underscores. Enter or a comma adds one, and the labels already used in the project are suggested |
| Security level | Who sees the issue ([below](#security-levels)); shown to who may set it, when the project has levels |
| Description | Text with simple formatting (Markdown), from the toolbar of the field: bold, italic, lists, links |

The custom fields of the project come after these ([below](#custom-fields)). A new issue starts in the first status
of its workflow ([Workflows](workflows.md)).

## An issue

![An issue: its summary, description, attachments, links and activity on the left, its details on the right](images/issue-detail.png)

The screen of an issue has two columns; on a phone the right one comes below the left one.

On the left is what the issue says and what happened to it:

- its **summary**, as a title, and its **description**, as text: developers and admins click one to change it, as in
  Jira. The summary is confirmed with ✓ or Enter, the description with «Save» or Ctrl+Enter; ✕, «Cancel» or Escape
  leave it as it was. Each is saved on its own;
- under the summary, **+** (Add), as in Jira: «Add subtask» («Add child work item» on an epic), «Attachment» and
  «Link work item», each for whoever may do it, without going down to their sections. «Link work item» opens the form
  of the links and brings it into view, the cursor in Issue;
- **Attachments**: the files of the issue ([below](#attachments));
- **Linked work items**: the other issues it is linked to; «Add linked work item», under them, adds one ([below](#links));
- **Activity**: its comments and its history in one list, as in Jira ([below](#history)).

The page has keyboard shortcuts, as in Jira; **?** lists those you may use. **E** edits the description, **A** opens
Assignee, **I** assigns the issue to you (not when you are its assignee or its reviewer), **L** opens Labels and **K**
opens the form of the links, the cursor in Issue, and **M** puts the cursor in the comment box of the Activity. They
are off while you type in a field or a window is open.

On the right is what describes it. It stays in view while the page scrolls, with the row of the status at its top, and has a
scroll of its own when it is taller than the window; on a phone it scrolls with the page:

- the **status** button at the top, coloured by the category of the status (grey to do, blue in progress, green done).
  Its menu lists the statuses the issue can move to now, as badges, with the names that the project
  [gave them](workflows.md), and the name of the transition beside the badge when it has one: choosing one runs that
  transition. A transition with a condition that is not met is not listed. «View workflow» says which statuses the issue
  can move to now, and shows its workflow as a graph, with its statuses, the transitions between them and the current
  status outlined. «Connection names» («Nomi dei collegamenti») above the graph writes the names of the transitions on
  its lines;
- next to it, a red flag while the issue is flagged (developers and admins remove the flag with it), then the eye
  with the number of people watching the issue, highlighted while you watch it: its menu
  has «Watch» or «Stop watching», and «Watchers», a window with who is watching it ([below](#watchers));
- the thumb with the number of votes, highlighted when you voted: it adds your vote or takes it back;
- the link: «Copy link» puts the address of the issue in the clipboard, to paste it anywhere;
- «Share»: up to ten members of the project, with an optional message; each gets a
  [notification](notifications.md);
- «…», more actions: «Add flag» or «Remove flag», «Add vote» or «Remove vote» ([below](#flag-and-votes)), «Clone», «Move» ([below](#move)),
  «Print», the three exports ([below](#export)), «All issues», and, for the admins of the project, «Archive»
  ([below](#archive)) and «Delete». «Clone» asks the summary of the copy («CLONE -»
  and this one) and opens it: it has the type, priority, assignee, reviewer, start and due dates, description, labels
  team and custom fields of this issue, you as reporter, the first status of its workflow and the link «clones» to this one; comments,
  attachments, watchers, votes, the flag and the plan stay here. «Print» prints the page without menus and buttons. Delete cannot be undone, and the
  comments, attachments and links of the issue go with it;
- **Details**: its key, type, priority, assignee, reviewer, team, reporter, start and due dates, labels and custom
  fields. The team is any team of the workspace ([Administration › Teams](../admin/administration.md#groups-and-permission-schemes)): who does the work, not who may see it;
- **Planning**: its story points (0 to 999, empty when not estimated) and the sprint it is planned in;
- under them, when it was **created** and last **updated**, as a time from now («3 days ago»); the date and time, in
  your time zone, are in the tooltip.

The fields of Details and Planning are changed in place, like the summary: a click opens one of them. A
choice from a list (type, priority, assignee, reviewer, sprint, a list or a user among the custom fields) is saved as
soon as it is picked; the other fields are saved with ✓ or Enter; ✕ or Escape cancels; a checkbox is saved when it is ticked.
The sprint is one not completed of the project, or the backlog, for whoever plans the sprints. The key only reads;
the reporter is changed by an admin of the project (a member of the project, as in Jira), and the new reporter watches
the issue.

Each field, or box, saves only itself, and shows the issue again as saved. What you typed and did not save stays while the
rest of the page changes: you can open more fields and save each with its own ✓, vote, log work or change the status. A
field you opened and did not change closes when you open another. Leaving or reloading the page drops what is not saved.
So does a session that ended: the first save after that opens the login page, and the text typed is lost. Copy a long text
before you save it if you left the page open for hours.

If someone else, an automation rule or you in another tab change the field you are typing in, a notice under it shows the
value saved now, as soon as the page reads the issue again. «Keep mine» keeps your text, which you can then save over that value; «Use theirs» drops it. Until
you choose, the field cannot be saved. If they changed other fields and the page had not read them yet, saving says so and
shows the latest values: your text is still there, save it again.

### Comments and mentions

Every member sees the comments, and the developers and admins write them. A comment takes the same simple formatting
as the description, and Ctrl+Enter publishes it. Under the empty box, «Who is working on this…?», «Status update…» and
«Thanks…» start one, as in Jira: a click puts their text in the box, ready to be completed, and publishes nothing.

Typing `@` offers the members of the project: a comment that names one with `@username` *mentions* them. They get a
message ([Notifications](notifications.md)) and start watching the issue. A name that is not a member stays plain
text, and so does an email address.

The author edits and deletes their comments. An edited comment is marked as such, and only the people mentioned for
the first time are told. The admins of the project also delete the comments of others.

### Time tracking

Time tracking, on the right under Planning, shows the time logged against the time logged plus what remains, as in
Jira, with the original estimate and the remaining estimate as fields. Durations are written as `1w 2d 3h 30m`, any of
the parts in this order (a bare number is minutes); a day is 8 hours and a week 5 days unless the installation says
otherwise ([configuration](../admin/configuration.md)). The first original estimate is also what remains.

«Log work», in «…» and under the work logged, asks for the time spent, when the work started (now if empty), what
remains after it (if empty, it goes down by the time spent, never below zero) and a description. Developers and admins
log work; the author changes or deletes their logs, from the list of Time tracking or from the Activity, and the
admins of the project also those of others. Changing or deleting a log moves what remains by the difference. The work
logged is in the Activity, under «Work log». The start is shown and written in the time zone of your browser.

### Attachments

Under the list of files, a dashed area with «Add attachment» uploads files at once, chosen with the button or dropped
on the area: up to 10 at a time, each with its progress and, when refused, its own reason; 25 MB per file and 100
files per issue. Clicking the name of a file downloads it. A picture (PNG, JPEG, GIF, WebP) shows small in the list;
«Preview» shows pictures and PDFs as large as the page, one after the other with ‹ and › (or the arrow keys), with a
button to download them.
Whoever attached a file removes it, and so do the admins of the project.

An installation may also set:

- a quota for the attachments of each project;
- an antivirus. A file in which it finds something is refused.

### Links

A link says how two issues are related. It is read from both ends. Every workspace starts with these types, and its
admin adds others, as «causes» / «is caused by», in Administration › Link types
([administrator guide](../admin/administration.md#link-types)):

| From one end | From the other |
| --- | --- |
| blocks | is blocked by |
| relates to | relates to |
| duplicates | is duplicated by |
| clones | is cloned by |

These four are shown in your language until the admin changes their descriptions; the others as the admin wrote them.
The links are grouped by relation, as in Jira: «blocks», «is blocked by» and so on, each issue with the
[name](workflows.md#statuses) of its status in its own project. «Add linked work item» opens, in the section, the
relation and the other issue, by its key or by words of its summary; «Link» adds it, «Cancel» closes it. The other issue
may be in another project of the tenant. A link to an issue you cannot see is not shown.

### Watchers

The watchers of an issue are told of its comments and of the changes of its status. These people watch an issue
without asking:

- its reporter;
- each assignee, from the assignment;
- whoever is mentioned.

Anyone who sees the issue can start watching it or stop, from the menu of the eye. «Watchers», in the same menu, lists
who is watching it and since when; there developers and admins add a member with «Add watcher…», or remove one.

### Flag and votes

A flag marks an issue as impeded. Developers and admins add it with «Add flag» in the «…» menu: a panel under the menu then
asks why, to tell the team in a comment; closing it adds no comment. «Remove flag» takes it away. Both are in the history
of the issue, as «Flagged». A flagged issue stands out in yellow, with the flag, on boards, in the list of issues, in the backlog, in the
search results and on the dashboard, and `flagged IS NOT EMPTY` finds them all ([Search](search.md)).

A vote says that you want the issue done. Anyone who sees the issue votes for it once, with the thumb or «Add vote»,
and takes the vote back the same way or with «Remove vote». As in Jira, the reporter does not vote for their own issue,
and once the issue is done its votes no longer change: the thumb still shows them, but cannot be pressed.

### Export

Whoever sees an issue exports it from «…», as in Jira:

- **«Export Word (.docx)»** and **«Export OpenDocument (.odt)»**: a document to read or send, which opens in
  Microsoft Word, LibreOffice and the other office suites. It has the fields in a table, the description, the linked
  work items, the attachments listed and the comments, in your language, and the names that each project gives to its
  statuses. The description and the comments are their Markdown as written; times carry their zone (that of the reports,
  `ODT_REPORTING_ZONE`).
- **«Export JSON»**: everything about the issue for other tools: the fields, the custom fields with their names, the
  links, the watchers, the votes, the comments, the attachments listed and the whole history. `status` is the code of a
  status and `statusLabel` its text; the history has the codes. Its field `schema` says the version of its shape.

The content of the attachments is not in the export: download them from the issue. Only the links to issues you see
are in it.

### Move

An admin of the project moves an issue to another project with «Move» in «…», as in Jira, if they can create issues
there. The dialog offers only those projects, then the type and, if you want, the status there. The issue takes the next key of that project (WEB-16 becomes MOB-4);
the old key keeps leading to it, in links, bookmarks, mentions and the search (`key = WEB-16`).

- Without a status chosen, it keeps the same status, the one with the same code in the workflow of the target, else it
  takes the first of the same category, else its first status; the dialog proposes that one first. The statuses in the
  dialog have the names of the target, which can call the same status in another way ([Workflows](workflows.md#statuses)).
- Custom fields that the target has with the same key and type keep their value; the others are lost.
- The assignee and the reviewer who are not members of the target are cleared.
- The issue leaves its sprint and goes to the bottom of the backlog of the target.

Before anything changes, the screen lists what would be lost and asks to confirm. Comments, attachments, history, links,
watchers, votes, labels, the flag and the story points follow the issue; the history records the move. Watchers who are
not members of the target stay in the list but get no notification while they cannot see the issue. One issue moves at
a time, never to another organisation. A story, task or bug moves with its subtasks, which take keys of the target
and keep leading to them by the old ones, and leaves its epic; an epic moves alone, and its children stay without an
epic. The confirm names both.

### Archive

An issue that is no longer needed, but must not be lost, is archived, as in Jira: it leaves the views people work in,
becomes read-only and can be restored at any time. An archive is not a status, and not a delete: the issue keeps its
status, fields, key, comments, attachments, links and history. Any issue can be archived, in any status.

The admins of a project archive and restore its issues: it is the permission «Archive and restore issues» of the
[permission scheme](projects.md#permission-schemes), which another scheme may give to other roles.

«Archive» in «…» asks once, with one sentence for each thing that happens: that the issue is not done, when it is not;
the subtasks archived with it, or that the children of an epic stay active; the sprint the issue leaves; and that it
becomes read-only until it is restored.

On an archived issue nothing changes: not its fields, status, sprint or story points, and no comment, attachment, work
log, link, vote, flag, subtask or move. What you can still do:

- read it, print it and export it;
- share it, watch it or stop watching it; whoever edits issues also adds and removes other watchers;
- clone it: the copy is a new, active issue, linked to it with «clones». The copy of an issue under an archived epic
  has no epic; a subtask of an archived parent is cloned only after the parent is restored;
- delete it, if you may delete issues.

Its page opens by its key, also by an old one, with a notice at the top that says who archived it and when. A link to
it can be removed from the other, active issue, and a story can leave an archived epic; no new link or child reaches it.

**Subtasks and epics.** Archiving a story, task or bug archives its subtasks with it, and restoring it brings those
back; a subtask archived on its own before stays archived. A subtask can also be archived alone: it leaves the list and
the progress of its parent. It is not restored while its parent is archived: restore the parent, whose key the notice
says if you see it. The children of an archived epic stay active and keep it as their parent, shown as «Archived».
Deleting or moving an issue takes its archived subtasks too, which the confirm names.

**Sprints.** An archived issue leaves a planned sprint, and the active one unless it is done: a done one stays in the
active sprint, out of sight, until the sprint is completed, and counts there. Completed sprints do not change. The
subtasks archived with it do the same.

**Where it is, and where it is not.** The boards, the backlog, the list of the project, the panel of the epics, the
choices of a parent or of an issue to link and the search box of the top bar never show an archived issue. The search
finds it only when the query names it (`archived = true`, [Search](search.md#fields)). The links of other issues, the
parent and the path of an issue under it, the column «Epic» of the backlog, the Word and OpenDocument exports of those
issues and the recent activity of the project still show it, marked «Archived».

**Find and restore.** «Archived issues», in «…» of the bar of a project, is there for every member: it opens the search
with `project = WEB AND archived = true`. Open the issue and press «Restore», in the notice. It comes back with the
status, fields, story points and place in the order of the project it had, in the backlog and not in the sprint it
left; a done issue restored before its sprint was completed is still in that sprint.

Watchers, assignee and reporter are [told](notifications.md) of an archive and of a restore, and both are in the
[history](#history). The [rules](projects.md#automation) of the project leave an archived issue alone, and the
[dashboards](dashboards.md) say which numbers count it. A change of the settings still reaches it: a status removed from
a workflow, a team or a user that is removed.

### Parent and subtasks

Issues have three levels, as in Jira: an **epic** groups stories, tasks and bugs, and each of these may have
**subtasks**, the steps of the work. «Parent» in the details of an issue is its epic, or the issue of a subtask.
Developers and admins change it: an epic for a story, task or bug (or none), a story,
task or bug for a subtask (always one), in the same project. The change is in the history, and the watchers of the
child are told as for any field.

Below the description, «Subtasks» (on an epic «Child work items») lists the children with the name of their status, in
the colour of its category, and how many are done; «Add subtask» (on an epic «Add child work item», a task) creates one
with only its summary, and its page sets the rest. A parent can be done while some children are open.

- An issue with children keeps its level: an epic stays an epic, a story with subtasks stays a story, task or bug.
- A subtask made a task leaves its parent; a task made a subtask needs one in the same change.
- A subtask has no story points: they go on its parent, so velocity and burndown count what the team commits to.
- The backlog lists the stories, tasks, bugs and epics; subtasks are on the page of their parent and on the boards.
- Deleting an issue deletes its subtasks, which the confirm names; the children of a deleted epic stay, without an epic.
- Archiving an issue archives its subtasks with it; the children of an archived epic stay active ([Archive](#archive)).
- A subtask does not move to another project alone: move its parent ([above](#move)).

### History

Every change of a field is a row of the history: who made it, when, and the value before and after. So are its
parent, its links, its attachments and its flag.

Activity shows the comments and the history together, newest first, as in Jira: «changed Priority from Medium to High»,
«set Assignee to anna.bianchi», «cleared Due date». A change of status reads the [names](workflows.md#statuses) of the
project, also of a status that was removed since. An archive reads «changed the issue from active to archived», a
restore «changed the issue from archived to restored»; for a subtask that followed its parent, the key of the parent
follows («archived with WEB-1»). **All**, **Comments** and **History** above it choose what it shows,
and **Newest first** turns the order. The box for a comment stays under every choice. The creation of the issue and the
values it was created with are not changes: they are in Created and in the fields.

## Custom fields

The admins of a project add fields of its own to its issues, in the tab **Custom fields** of the project («New
field»):

| Field | What |
| --- | --- |
| Key | Lower-case letters, digits and `_`, from a letter. It never changes, and the search uses it (`custom.customer`) |
| Label | What the forms show |
| Type | Text (up to 1000 characters), Number, Date, Check box, One choice, Several choices, or Member of the project. It never changes |
| Options | For One choice and Several choices: one per line, as `value` or `value: Label` |
| Required when | A condition, below. Empty for never, `true` for always |

A project has up to 50 custom fields. An archived field leaves the forms and keeps its values in the issues.

«Required when» is a condition in CEL on the issue and the user, the same language as the conditions of the
transitions ([Workflows](workflows.md#conditions)). For example:

```
issue.type == "bug"
issue.type == "bug" && issue.priority == "highest"
```

The condition is checked each time the issue is saved. A required field left empty is highlighted, and the issue is
not saved.

## Security levels

An issue can be seen by only some members of its project, as a restricted item of Jira
([ADR-34](../adr-34-security-levels.md)). The admins of the project add its levels in the tab **Security levels**
([Projects](projects.md#security-levels)); the field **Security level** of an issue gives it one.

- Only the members of the level see the issue: anyone else does not find it, in the list of the project, the search,
  the boards, the backlog, the links and the subtasks of the others, and is not told of it. It answers *not found*,
  as an issue of a project they are not a member of.
- The field is set by who has the permission «Set the security level» (the admins of the project, in the default
  scheme), and only to a level they belong to, so that they do not lock themselves out. «Everyone in the project»
  takes the level away.
- A subtask has the level of its parent and follows it. A clone keeps the level of its original; an issue moved to
  another project leaves its level behind, since the levels belong to a project.
- The change is in the history of the issue, by the name of the level.

Neither the admin of the workspace nor the admins of the project see past a level they are not in; they can always
change its members. The webhooks still send every event, and the reports still count every issue.

## Automation

The rules of the project ([Projects](projects.md#automation)) can change an issue right after a change: their work
is in its history and activity under «automation: name of the rule». The admins of the project see the last 20
runs on the issue in the section **Automation**, with their outcome (Done, Condition not met, Failed, Skipped); the
tooltip of a failed run says why.

## Development

When the project has a connected repository ([Projects](projects.md#repositories)), the issue shows the section
**Development** ([ADR-35](../adr-35-development-panel.md)): how many branches, commits and pull requests name it,
and their lists, the newest first (20 each). A branch belongs to the issue when its name holds the key
(`WEB-4-the-menu`, `feature/WEB-4`, also in lower case: `web-4_fix`), a commit when any line of its message or
its branch does, a pull request when its title or its branch does; a pull request whose title stops naming the issue
leaves it. The rows show what the host sent, as text; «Open on the host» opens its page in a new tab, when it is an `https`
address.

«Create branch» copies `git checkout -b WEB-4-the-menu-does-not-open`, a name made from the key and the summary:
OpenDevTrack writes nothing to the repositories. An [archived](#archive) issue goes on recording what names it.
Only what happens after the connection is shown; the search finds
it with `development = pr-open` and the others ([Search](search.md#odql)).

## Fields by type

![The tab Fields by type of a project](images/project-layouts.png)

The admins of a project choose, in its tab **Fields by type**, what the issues of each type show ([ADR-32](../adr-32-field-layout-and-templates.md)).
«Edit» on a type sets:

| Setting | What |
| --- | --- |
| Hidden | Reviewer, Team, Start date, Due date, Labels, Story points or Original estimate: not drawn on the issue and in a new issue. The value stays, and the search and the export still have it |
| Required | Some of the same fields: an issue of the type is not saved without them, and clearing one is refused. A subtask has no story points |
| Custom fields | The keys of the custom fields of the type, in the order shown; «All the custom fields» keeps every field of the project in its order |
| Description template | Markdown, up to 10 000 characters: a new issue of the type starts from it, and «Apply template» adds it to an issue |

Key, type, parent, priority, assignee, reporter, status and summary are always shown. A type that has never been
edited shows every field and requires none of them.

The required fields are checked when the type changes and when an issue moves to another project, as Jira does.
The story points are checked by Planning when they change. The quick «Create issue» dialog has only type and summary:
for a type that requires more, it says to create the issue from its project.

A new issue shows the custom fields of the type chosen, and changes them with the type. Choosing a type puts its
template in the description while it is empty or still holds the template of the type before; a description the
user wrote stays. On the issue page, «Apply template» in the «+» menu adds the template after the description and
opens it for editing: nothing is saved until Save.
