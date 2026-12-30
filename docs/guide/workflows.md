# Workflows

A workflow is the set of statuses an issue goes through, and the transitions that lead from one to another. The status
of an issue changes only through a transition: from the status button of the issue, or by moving its card on a board.

## The default workflow

Every project starts with a copy of the built-in workflow:

| Transition | From | To |
| --- | --- | --- |
| Start | To do | In progress |
| Finish | In progress | Done |
| Reopen | Done | To do |

Each project changes its own copy, and the other projects are not affected.

## Editing a workflow

![A workflow, with its statuses and transitions](images/workflow-detail.png)

The admins of a project open a workflow from the table **Workflows** of the project («Open»).

### Statuses

- **Name**: what everybody reads, in the language of the team, for example on the status button of an issue. A status
  without a name shows its code; a built-in one shows its own text, in the language of the user.
- **Code**: lower-case letters, digits and `_`, from a letter. It never changes. The columns written by hand on a board,
  the conditions and the public API use the code, so the table shows it beside the name.
- **Category**: To do, In progress or Done. Boards, reports and the search group statuses by category: an issue is
  resolved when its status is in the category Done.
- **Position**: the order of the statuses, from 1.

Some rules keep a workflow usable:

- the first status, where new issues start, is in the category To do;
- each category keeps at least one status;
- a code has the same category in every workflow of the project;
- a name has at most 60 characters, at least one that can be seen, and no hidden ones;
- a new status, or a new name, does not read as another status of the project, in English or in Italian; capital letters
  make no difference.

«New status» asks for the name first and adds the status, last when its position is empty. «Edit» changes the name,
the category and the position. The name belongs to the project: every workflow with that status shows it.

A built-in status can have a name too: «In progress» can become «Under way». That name replaces the text in both
languages. Empty the name in «Edit» to remove it, and the built-in text comes back in the language of each user.

«Remove» on a status asks where its issues go. They move there, each move recorded in their history, and the
transitions from or to that status are removed.

These places show the name:

- the status button of an issue, its menu and the window «View workflow»;
- the tables: the list of issues, the search, the backlog, the dashboard, and the subtasks and the linked work items of
  an issue, in the colour of the category;
- the history of an issue and the recent activity of the Summary: a change reads from which status to which;
- the header of the columns, on a board without columns of its own;
- the statuses to choose from when an issue moves to another project;
- the exported files;
- the rest of the Summary of a project: the status overview and the status of each issue in the recent activity
  ([Projects](projects.md#the-summary));
- the search, which finds a status by its name and suggests it ([Search](search.md));
- the mails and the messages under the bell ([Notifications](notifications.md)).

A removed status keeps its name in the history. A long name is shortened on the button and in the graph: the whole name
is in the tooltip.

These keep the code, so a new name breaks nothing:

- the conditions of the transitions;
- the [automation rules](projects.md#automation): their conditions, their actions, and `{status}` in a comment;
- the [webhooks](api.md#webhooks);
- the columns of a board written by hand ([Boards](boards.md)).

### Transitions

A transition has a name, a code, a status it starts from, and the status it leads to. The name follows the same rules
as that of a status, but it may be empty, and two transitions may have the same one. Without a name the table shows
the code, or the text of a built-in transition in the language of the user. Its «From status» may be empty: then it
starts from every status but the one it leads to. A transition may also have a condition (below).

«New transition» adds one. «Edit» changes its name, its statuses and its condition, and «Remove» takes it away. The
issues stay where they are.

### Conditions

A condition decides whether a transition can run now. It is an expression in CEL (Common Expression Language) on two
variables:

- `issue`: the fields of the issue: `key`, `project`, `type`, `summary`, `description`, `status`, `priority`,
  `assignee`, `reporter`, `reviewer`, `dueOn` (a date as text, `2026-11-30`), `labels`, and `custom.<key>` for the
  custom fields. Codes are in lower case (`bug`, `highest`), and an empty field is `null`;
- `user`: who runs it, with `username` and `roles`.

The function `can('<permission>')` asks whether the user holds a permission in the project. Some examples:

```
issue.assignee != null
issue.reviewer != null && user.username == issue.reviewer
can('odt.issue.delete')
issue.type != "bug" || "regression" in issue.labels
```

The condition is checked when it is saved, so a mistake is found at once. A condition that fails while it runs counts
as false. A transition whose condition is false is not offered in the menu of the status button, and a card moved on a board with only
such transitions goes back.

The permissions are:

| Permission | Lets you |
| --- | --- |
| `odt.issue.browse` | see the issues |
| `odt.issue.create` | create issues |
| `odt.issue.edit` | edit issues |
| `odt.issue.transition` | change the status |
| `odt.issue.comment` | comment |
| `odt.issue.attach` | attach files |
| `odt.issue.delete` | delete issues |
| `odt.issue.move` | move an issue to another project (with `odt.issue.create` there) |
| `odt.issue.archive` | [archive](issues.md#archive) and restore issues |
| `odt.reporter.edit` | change the reporter of an issue |
| `odt.sprint.manage` | manage the sprints |
| `odt.project.edit` | edit the project |
| `odt.member.manage` | manage the members |

## Several workflows in a project

A project may give each issue type its own workflow: bugs through a triage, for example, and the other types through
the default one.

- «New workflow» in the project makes a copy of the default workflow, with a name.
- In the new workflow, «Issue types» picks the types it serves, and «Save» saves the name and the types together.
- The types that no other workflow takes follow the default one, so its types cannot be changed by hand.

When a type moves to another workflow, its issues keep their status if the new workflow has it. Otherwise they move
to its first status of the same category. The same happens when the type of an issue is changed.

A workflow that serves no type can be removed. The default one cannot.

The workflow screen shows how many issues each status holds. When someone else changed the workflow in the meantime,
saving says so: reload it and make the change again.
