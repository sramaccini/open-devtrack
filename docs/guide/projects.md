# Projects and members

A project holds issues, its members, its workflows, its boards and its sprints. Projects belong to a tenant: the
people of another tenant never see them.

## The projects

![The list of projects](images/project-list.png)

Projects › All projects lists the projects you are a member of, with your role in each one. «Issues» opens the issue
list of a project, and «Open» opens its [Summary](#the-summary).

«New project» is shown to the users with the role «Project creator». A project needs:

- a **key** of 2 to 10 capital letters or digits, starting with a letter. It prefixes the issues (`WEB-42`), it is
  unique in the tenant, and it never changes;
- a **name**, and a description if you like.

Whoever creates a project becomes its lead and its admin.

## The views of a project

Under the title of each view of a project there is the same bar, the current view underlined:

- **Summary**: the project at a glance (below);
- **List**: its issues ([Issues](issues.md));
- **Board**: its first board, with the others and «New board» in the button above it; **Backlog** and **Sprints**,
  its sprints ([Boards, backlog and sprints](boards.md));
- **Reports**: the charts of the project ([Dashboards and reports](dashboards.md));

«…» at the end of the bar has **Archived issues**, for every member: the search of the
[archived issues](issues.md#archive) of the project. Whoever may edit the project also has there **Settings** (below),
the **Administration log** and the **Webhooks**.

The key of the project in the path at the top of a screen also opens its Summary.

## The Summary

![The Summary of a project, under the bar of its views](images/project-summary.png)

The Summary answers «how is the project doing now», as the Summary of a Jira space:

- **Completed**, **Updated** and **Created** in the last 7 days, and **Due soon**: the issues not done that are due in
  the next 7;
- **Status overview**: the issues by status, with their total in the middle, each status with its
  [name](workflows.md#statuses) and the colour of its category (grey to do, coloured in progress, green done);
- **Recent activity**: the last 50 creations, changes and comments of the last 30 days, newest first and by day, each
  with its issue and the name of its status now, scrolling when they are many; the issue opens with a click. A change of
  status reads the names too, from one to the other;
- **Priority breakdown**: the issues by priority, from the highest;
- **Types of work** and **Team workload**: the issues by type and by assignee, each with its share as a bar
  («Unassigned»: the issues assigned to nobody).

«Assignee» above narrows the indicators and the charts to one person; the activity stays that of the whole project.
Everything counts only the issues you see ([Security levels](#security-levels)). The indicators and the charts leave
[archived issues](issues.md#archive) out; the recent activity keeps them, marked «Archived».

## The settings of a project

![A project, on its tab General](images/project-detail.png)

The settings of a project, under the name of the project, are in tabs. **General** has its fields (name, lead, description, permission scheme), «Save»
and, for its admins, «Change the permission scheme». The **Administration log** and the **Webhooks** of the project are
in «…» at the end of the bar.

Each other tab is one part of the project, with the button that adds to it:

- **Boards**: «New board», then «Open», «Edit» and «Remove» on each one ([Boards](boards.md#boards));
- **Members** and **Groups**: below;
- **Workflows**: «New workflow», and «Open» on each one ([Workflows](workflows.md));
- **Custom fields**: «New field», and «Edit» on each one ([Issues](issues.md#custom-fields)).
- **Fields by type**: «Edit» on each type, for its hidden and required fields, its custom fields and its description
  template ([Issues](issues.md#fields-by-type)).
- **Security levels**: «New level», and «Edit» and «Remove» on each one ([below](#security-levels)).
- **Automation**, for the admins: «New rule», and «Edit» and «Remove» on each one ([below](#automation)).
- **Repositories**, for the admins: «Connect a repository», and «Copy the payload URL» and «Disconnect» on each one
  ([below](#repositories)).

The buttons that change the project are shown only to whoever may change it.

## Members and roles

Only the members of a project see its issues and its workflows. Each member has a role:

| Role | What it gives, with the default permission scheme |
| --- | --- |
| Viewer | Sees the issues, their comments and attachments, the boards and the reports |
| Developer | Also creates and edits issues, changes their status, comments, attaches files and manages the sprints |
| Admin | Also deletes issues, moves them to another project, changes their reporter, edits the project (workflows, boards, custom fields, webhooks) and manages the members |

«Add member» picks a user of the tenant and a role. «Change role» and «Remove» are on each row. A project always keeps
at least one admin, so the last one cannot be removed or made a developer.

The users with the tenant role «Admin of the projects» are admins of every project of the tenant.

### Groups

A group is a named set of users of the tenant, made in Administration › Groups by an admin of the projects. A group
can be a member of a project with a role, under **Groups** («Add group»). Then each of its users has that role in the
project. «Add group» picks one of the groups made in Administration, and the role; the tab says so above its table.

A user's role in a project is the highest of their own and of their groups. The column «Through groups» of the
members says which groups give it. Mentions, assignments and notifications are still per user.

### Permission schemes

What each role gives is a *permission scheme*. Every project starts with the default scheme of the tenant, in the
table above. The admins of the projects can change the default and add other schemes, in
Administration › Permission schemes.

The admin of a project picks one with «Change the permission scheme». Some rules hold in every scheme:

- every role sees the issues;
- the admin always edits the project and manages its members.

The permissions of a scheme are:

- see the issues;
- create issues, edit issues, delete issues, move issues to another project, change the reporter;
- [archive](issues.md#archive) and restore issues (the admins, in the default scheme);
- change the status;
- comment, attach files;
- manage the sprints;
- set the security level of the issues ([below](#security-levels));
- edit the project, manage the members.

## Security levels

A level restricts who sees the issues that have it ([Issues](issues.md#security-levels)). Its members, one per line:

| Line | Who |
| --- | --- |
| `role:developer` | The members with that role or a higher one, their own or through a group |
| `group:Leads` | The users of a group of the workspace |
| `user:luisa` | One user |
| `reporter` | The reporter of each issue |
| `assignee` | The assignee of each issue |

A project has no levels until an admin adds one, and at most 20, each with at most 50 members. A level that some
issues have is not removed: give them another one first. Archived issues count too: `level = "Name" AND archived = true`
finds them, to restore or delete. The changes are in the administration log.

## Automation

A rule does something to an issue after a change, as Jira automation does
([ADR-33](../adr-33-automation-rules.md)). The admins of the project write them in the tab **Automation**:

| Part | What |
| --- | --- |
| When | Issue created, Field changed (only for some fields, when «Fields» names them: `status` for a transition), or Comment posted |
| If | A CEL condition, as the guards of the workflows: `issue` (its fields after the change), `change` (`field`, `from`, `to`), `comment` (`text`, `author`) and `actor`, who made the change. Empty means always |
| Then | Up to 10 actions, one per line, below |

| Action | What |
| --- | --- |
| `transition done` | Moves the issue to that status through a transition of its workflow whose guard holds |
| `assign reporter` | Assigns the reporter, the `actor`, `nobody` or a member of the project |
| `set priority high` | Sets `priority`, `team`, `dueOn` (a day, or `none`) or a custom field (`custom.customer`) |
| `add label triage`, `remove label triage` | Adds or removes a label |
| `comment Thanks {actor}` | Posts a comment; `{key}`, `{summary}`, `{actor}` and `{status}` are replaced |

For example: When Issue created, If `issue.type == "bug"`, Then `add label triage` and `set priority high`.

A rule does nothing to an [archived issue](issues.md#archive): the run is «Skipped».

A rule runs right after the change, on its own: the change of the user never fails because of it. It acts as
«automation: name of the rule», with every permission of the project; the checks of the fields and the guards still
apply. Its changes are in the history and the activity under that name, and go to the notifications and the webhooks
as any other. A change made by a rule starts no rule. If one action fails, nothing of that rule stays, and the run
says why. A project has up to 50 rules and runs up to 100 a minute; the others are skipped. The runs are kept 30
days: the issue shows its recent ones to the admins, in the section Automation.

## Repositories

The admins of the project connect up to 10 repositories of GitHub, GitLab or Gitea (and Forgejo) in the tab
**Repositories** ([ADR-35](../adr-35-development-panel.md)): the issues then show their branches, commits and pull
requests ([Issues](issues.md#development)). «Connect a repository» asks the host and the web address of the
repository, then shows the **Payload URL** and the **secret**, once. On the host, add a webhook to the repository:

| Host | Where | Fields | Events |
| --- | --- | --- | --- |
| GitHub | Settings → Webhooks → Add webhook | Payload URL; Content type `application/json`; Secret | Pushes, Pull requests, Branch or tag creation and deletion |
| GitLab | Settings → Webhooks → Add new webhook | URL; Secret token | Push events, Merge request events |
| Gitea, Forgejo | Settings → Webhooks → Add webhook → Gitea | Target URL; POST; `application/json`; Secret | Push, Pull request, Create, Delete |

OpenDevTrack only receives: it needs no token and cannot write to the repository. The host must reach the address
of OpenDevTrack. A delivery answered 415 means the webhook is not sent as `application/json`: change its
content type on the host. «Disconnect» removes the connection with everything it brought; a lost secret is changed by
disconnecting and connecting again.

What OpenDevTrack does not receive, it never learns: it does not ask the host afterwards.

- **Deliveries that fail.** While OpenDevTrack is stopped or unreachable, or beyond 120 events a minute from one
  repository (answered 429), the events are lost. Each host lists its recent deliveries on the page of the webhook,
  where a failed one can be sent again («Redeliver» on GitHub, «Resend request» on GitLab, «Replay» on Gitea and
  Forgejo). GitHub does not retry on its own; GitLab disables a webhook that keeps failing, and it must be enabled
  again there.
- **Large pushes.** A push event carries only the newest commits: 20 on GitLab, and on Gitea and Forgejo the
  setting `[ui] FEED_MAX_COMMIT_NUM` of `app.ini`, 5 unless changed. The older commits of a larger push do not
  reach the issue; the branch and the pull request still do.

## The administration log

The **Administration log**, in «…» of the bar, shows the last 500 changes to the configuration of the project: members, groups, the permission
scheme, workflows, boards, custom fields, security levels, automation rules, repositories and webhooks. Each change has who made it, when, and the values before and
after. It is kept for two years. The work itself is not in it: issues, comments and sprints have their own history.
