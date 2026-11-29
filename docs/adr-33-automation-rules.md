# ADR-33: Automation rules per project, with conditions in CEL

Status: Accepted (29 November 2026; decided by the maintainer, each proposal of A to C accepted) — F5

## Context

Jira automation runs **rules**: a trigger (an item created, a field changed, a transition, a comment, a schedule),
optional conditions, then actions (transition, assign, edit a field, comment, send a web request…). A rule belongs to
a project or to many. It runs as a special actor, «Automation for Jira», and keeps an audit log of its runs. The page of
an item shows an Automation section with «Recent rule runs» and «Create new automation rule». Rules do not trigger each
other unless a rule allows it, and the runs per period are limited.

OpenDevTrack has the pieces a light engine needs, so no rule engine framework is required (AGENTS.md, «light,
governable solutions»):
- events after every change: `IssueCreated`, `IssueChanged` with its field changes (the status too), `IssueMoved`,
  `IssueDeleted`, `CommentPosted` and the work log events, which the webhooks already send out (ADR-21);
- CEL with cel-java in `shared/Conditions`, the language of the workflow guards (ADR-10) and of `required_if`
  (ADR-11), with `issue`, `user` and `can()`;
- the operations an action needs, behind the API: the transitions with their guards, `IssueEditor` for fields, the
  comments of `collaboration`.

This is task T20 of the plan towards Jira.

## Decision

1. **A module `automation`**, listening to the events of `issue` and `collaboration` after their commit, as
   `integration` does for the webhooks. It acts through the public services of those modules, never their tables.
2. **A rule**: `odt_automation.rule (id, project_id, name, enabled, trigger, fields text[], condition_cel, actions
   jsonb, created_by, updated_at, version)`.
   - **Triggers:** `issue.created`; `issue.changed`, optionally only for some `fields` (`status` makes it «Work item
     transitioned»); `comment.posted`.
   - **Condition:** one CEL expression with `issue` (the fields after the change), `change` (`field`, `from`, `to`,
     for `issue.changed`), `comment` (`text`, `author`), `actor` (who made the change). It is checked when the rule is
     saved (400 with the position) and evaluated with the limits of `Conditions`. Empty means always.
   - **Actions,** in order, at most 10:
     - `transition` to a status, through the workflow and its guard;
     - `assign`: a user, the reporter, the actor, or nobody;
     - `setField`: priority, labels added or removed, team, due date, a custom field;
     - `comment`: a text with `{key}`, `{summary}`, `{actor}` and `{status}` replaced, nothing else.
3. **When and how it runs.** Asynchronously after the commit of the change, each rule in its own transaction. The
   user's change never fails because of a rule. A failed action stops that rule's run, which is logged with its reason.
   The changes a rule makes appear in the history and the Activity under the author **«automation: <rule name>»**,
   and webhooks and notifications go out as for any change.
4. **Loops and limits.** A change made by a rule does not trigger rules (Jira's default). A project has at most 50
   rules, and at most 100 runs a minute (the others are logged as skipped). The CEL limits apply to every condition.
5. **The run log.** `odt_automation.run (id, rule_id, issue_id, at, outcome success | no-match | failed | skipped,
   message)`, kept 30 days. It is shown on the rule, and as «Recent rule runs» in a section Automation of the issue
   page, for those who manage rules.
6. **Who.** `odt.project.edit` manages the rules of the project, in a tab «Automation» of the project: a list with on
   or off, an editor with the trigger, the fields, the condition as a text field and the actions as a repeater.
   API: `GET|POST /api/projects/{key}/rules`, `GET|PUT|DELETE /api/projects/{key}/rules/{id}`,
   `GET /api/projects/{key}/rules/{id}/runs`, `GET /api/issues/{key}/rule-runs`. A change to a rule goes into the log
   of the project.

## Questions for the maintainer (each proposal accepted)

- **A. With which rights a rule acts.** Proposal: as its own actor, with no permission check beyond its project. The
  workflow guards still apply to its transitions. Whoever manages rules (`odt.project.edit`) can already change the
  workflow and the fields, so a rule gives them nothing new. Alternative: it acts with the rights of the user who
  triggered it, which makes a rule fail depending on who made the change.
- **B. Scheduled rules** («every day, the issues past their due date»), with an ODQL query. Proposal: a second step
  after this one, since they need a scheduler per tenant and a limit on the issues per run. Alternative: now.
- **C. «Send web request» as an action.** Proposal: not in this step. The webhooks (ADR-21) already send every event,
  signed, to the allowed hosts (`ODT_WEBHOOKS_ALLOWED_HOSTS`). An action would need the same checks per rule.
  Alternative: add it, reusing the delivery and the allowed hosts of `integration`.

## As built

- **The actions are written one per line**, as the members of a security level (ADR-34), rather than in a repeater:
  `transition done`, `assign reporter|actor|nobody|<user>`, `set priority|team|dueOn|custom.<key> <value>` (`none`
  clears), `add label x`, `remove label x`, `comment <text>`. The API takes and answers that text in `actions`; the
  table keeps them as JSON. A status, a priority, a member and a day are checked when the rule is saved; a team and a
  custom field when it runs.
- **`transition` names a status**, not a transition: the rule takes the first transition of the workflow from the
  current status to it whose guard holds. Without one the run fails («No transition from todo to done…»).
- The rule acts through `issue/IssueAutomation` and `collaboration/IssueComments.post`, with every permission of the
  catalogue and a session of its actor in the tenant of the issue, so the checks of the fields, the required fields
  (ADR-32) and the guards run as for a user. A run of a rule is one transaction: a failed action rolls back the
  actions before it.
- `change` is the first change of the event that the rule waits for (any, without `fields`), so a rule runs once per
  change of the user even when several of its fields change. An edited comment starts nothing.
- The limit of 100 runs a minute is counted per project in the memory of each instance of the backend.
- The runs of a rule are in `GET /api/projects/{key}/rules/{id}/runs`; the screen shows only the runs on an issue
  (`GET /api/issues/{key}/rule-runs`, empty for those who are not admins of the project). The tab of the rules is in
  the screen of the project, shown to its admins. A change of a rule is `automation.rule_*` in the administration log,
  under the kind «Automation».
- A rule posts its comments without checking the security level (ADR-34) of who it mentions; the notifications still
  leave out who cannot see the issue.

## Consequences

- A new module with two tables, about ten endpoints and two screens (the tab of the project and the section of the
  issue page). Spring Modulith checks that it uses only the public services of `issue`, `workflow` and `collaboration`.
- The history and the Activity get a new kind of author. The guides of projects and issues, the API guide and the
  OpenAPI change. The run log is personal data only through `actor`, which is pseudonymised on erasure like the
  other authors.
- Rules across projects (Jira's global rules) are left out: a tenant copies a rule to each project.

## Options considered

- **A rule engine (Drools, Easy Rules).** Its own language and runtime for what a CEL condition and a list of actions
  express. Rejected, as AGENTS.md asks.
- **Rules as webhooks to an external service** (n8n, a script). They are possible today, but they cannot change an
  issue without a token and are not visible on the issue. Kept as what the webhooks already allow, not as the feature.
- **Synchronous rules in the transaction of the change.** A rule would see and change the issue atomically, but a slow
  or failing rule would block or fail the user's change. Rejected.
