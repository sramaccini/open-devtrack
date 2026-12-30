# The OpenDevTrack API

OpenDevTrack has one REST API, `/api`: the one its screens use (ADR-21). This page is for scripts, integrations and
other services that call it. The definition, OpenAPI 3.1, is [openapi.json](openapi.json); an instance serves the
same at `/v3/api-docs` to any signed-in user. Open it with any OpenAPI viewer: the instance has no Swagger UI.

## Versions and stability

- The API is version 1.0. Within 1.x no public path or field is removed or renamed: one may be marked `deprecated`
  and removed in the next major version. New paths and new fields may come at any time, so a client ignores the
  fields it does not know.
- Paths marked `x-internal: true` serve only a screen (the counts of the personal dashboard, the suggestions of a
  field, the fields of a form): they work the same, but may change without notice.
- `docs/openapi.json` is generated from the code and checked by a test of the build (`OpenApiContractTest`): every
  change of the API shows up in review as a change of that file.

## Authentication

A client sends a Keycloak access token of the realm of the installation:

```http
Authorization: Bearer eyJhbGciOi...
```

- The token says who the user is; the roles and permissions are those of a session of that user (authz-library),
  resolved again at each request. No session is created.
- Only tokens issued to the clients the installation allows are accepted (their `azp`): `ODT_BEARER_CLIENTS`, by
  default `opendevtrack-tools`.
- A request with both the session cookie and a token is refused (400). Requests with a token need no CSRF token.
- The browser never holds a token: the screens use the session cookie of the BFF.

### A person

Their own token, from a client that gives one to a person. In development and in the stack, `opendevtrack-tools`
(public, password grant):

```bash
TOKEN=$(curl -s http://localhost:18180/realms/opendevtrack/protocol/openid-connect/token \
  -d grant_type=password -d client_id=opendevtrack-tools \
  -d username=mario.rossi --data-urlencode "password=$PASSWORD" | jq -r .access_token)
```

### A service account

For a machine (a CI job, a chat bot, a sync with another tool):

1. In Keycloak, a confidential client with only **Service accounts roles** (client credentials) enabled, for example
   `acme-ci`. Its user is `service-account-acme-ci`.
2. The client is added to `ODT_BEARER_CLIENTS` of the installation.
3. An admin of the tenant adds `service-account-acme-ci` as a user of the tenant, with its roles (as any user, in
   the RBAC administration of authz-library), and an admin of each project adds it as a member with a project role.

```bash
TOKEN=$(curl -s http://localhost:18180/realms/opendevtrack/protocol/openid-connect/token \
  -d grant_type=client_credentials -d client_id=opendevtrack-ci \
  --data-urlencode "client_secret=$CI_CLIENT_SECRET" | jq -r .access_token)
```

The stack and the e2e environment have such a client, `opendevtrack-ci` (its secret is `CI_CLIENT_SECRET` in
`.work/.env`), whose user is a member of the tenant `ACME`.

### The tenant

A user may work in several tenants. The header `X-Tenant` picks one; without it the request works on the tenant the
user last used. A tenant the user has no role in answers 403.

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H "X-Tenant: ACME" http://localhost:18080/api/projects
```

## Permissions

Each operation of the definition lists what it needs:

- `x-permissions`: permissions of the user in the tenant (`odt.project.browse`, `odt.project.create`…);
- `x-project-permissions`: permissions of the role of the user in the project of the request (`odt.issue.edit`,
  `odt.sprint.manage`…), as the permission scheme of the project gives them (ADR-22). Without them the answer is 403;
  a project the user does not see answers 404.

The answers carry `_perm`: what the user may do with that row or form (`{"edit": true, "delete": false}`), so a
client need not compute the roles. `_perm.watchers` of an issue says whether the user adds and removes other watchers.

## Writing: versions and 412

A resource that can change has a `version`. A change sends the `version` it read; if someone changed it meanwhile the
answer is **412** and the client reads it again:

```bash
curl -s -X PUT -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  http://localhost:18080/api/issues/WEB-42 \
  -d '{"summary": "Crash when saving a draft", "type": "bug", "priority": "high", "version": 7}'
```

`PUT /api/issues/{key}` sends every field; `PATCH` sends only those that change, with the same checks: an absent field
keeps its value, `null` clears it (not the type, the priority or the summary; a custom field by its key in
`custom`), and the custom fields given leave the
others as they are. The issue page saves each field this way.

```bash
curl -s -X PATCH -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \n  http://localhost:18080/api/issues/WEB-42 -d '{"assignee": null, "custom": {"customer": "ACME"}, "version": 8}'
```

`PUT /api/issues/{key}/plan` sets the story points and takes an optional `version`: the one `GET` of the same URL
answers, raised only when the story points change, so an order or a sprint changed in between does not matter. A save
over points that someone else changed answers **412**; without `version` the points are saved as they come.

A write that waits for another one on the same issue decides on what that one leaves, and answers **412** also when the
issue, the parent or epic it names or the issue it links to has left its project or was deleted meanwhile, with or
without a `version` (**404** for some writes on an issue that is gone).

`POST /api/issues/{issueKey}/archive` and `POST /api/issues/{issueKey}/restore`, with `{"version": 7}`, archive and
restore an issue (ADR-39) and answer it; both need `odt.issue.archive` in its project (403 without it; in the default
scheme the admins have it), and `_perm.archive` and `_perm.restore` of the issue say whether the user may do it now.
**409**: the issue is already archived, or is not archived, or is a subtask whose parent is archived; **412**: the
issue has changed, or no `version` was sent. A story, task or bug is archived with its active subtasks and restored
with those; an epic and a subtask alone. On an archived issue every other write answers **409** «The issue is
archived: restore it first» (fields, transition, move, comments, attachments, work logs, links, votes, flag, story
points, sprint, board), and so does a new tie to it (a link, a parent, an epic, a subtask). It is still read,
exported, shared, watched, cloned and deleted.

Issues change status only through the transitions of their workflow: `GET /api/issues/{key}/transitions`, then
`POST /api/issues/{key}/move` with `{"project": "MOB", "type": "bug", "version": 7, "fields": {"drop": ["region"]}}`
moves an issue to another project (ADR-27): `status` is optional, the custom fields the target cannot keep must be
listed in `fields.drop` (400 names them otherwise), and `"dryRun": true` answers what would be dropped and cleared
without moving. The old key keeps answering. A story, task or bug moves with its subtasks (`subtasks` in the answer)
and an epic alone (`detached`: its children, which lose it); a subtask answers 409.

The parent of an issue (ADR-28) is the field `parent`: the key of an epic for a story, task or bug, of a story, task
or bug for a subtask (`"type": "subtask"`, which needs it), in the same project; in `POST /api/projects/{key}/issues`
and in the `PATCH` of an issue, where `null` removes it. The issue answers `parent` (`key`, `summary`, `type`,
`status`) and `parentKey`; `GET /api/issues/{key}/children` lists the children with `progress` by category, `done`
and `total`. A change of the parent is a change of the field `parent` in the history and in `issue.changed`. For the panel of the
backlog, `GET /api/projects/{key}/epics?q=` lists the epics not done with `done`, `total` and `progress` («2/5»),
and `POST /api/projects/{key}/epic` with `{"issues": ["WEB-2", "WEB-3"], "epic": "WEB-1"}` (no `epic` to take
them out) sets the epic of up to 100 stories, tasks and bugs, all or none, answering `changed`. `POST /api/issues/{key}/transitions` with `{"transition": "start", "version": 7}`. `GET /api/issues/{key}/workflow` gives
the whole workflow the issue follows, to draw it: its name, the status of the issue, the statuses with their category and
every transition with `from` (absent when it starts from any status) and `to`, without the guards. `statusLabel` is the
text to show for the status of the issue.

A status and a transition of a workflow may have a name (ADR-38), given by an admin of the project with the requests of
`/api/projects/{key}/workflow` and `/api/projects/{key}/workflows/{id}` (`/statuses`, `/transitions`). They answer
`name`, what the admin wrote or null, and `label`, the text to show: the name, else the text of a built-in one in the
language of the request (`Accept-Language`), else the code; a transition has `fromLabel` and `toLabel` too. The code
never changes and is what every request takes: `label` and `statusLabel` are only to be shown.

The answers about issues have the same texts beside the codes, in the language of `Accept-Language`: `statusLabel` beside
`status` in an issue, its `parent`, its children, its links (with the `category` of the status, and the names of the
project of the linked issue), the list of a project and the epics. A transition of an issue has `name`, `label` and
`toLabel`, the text for the status it leads to; the statuses and the transitions of `GET /api/issues/{key}/workflow` have
`name` and `label`. A card of a board (`GET /api/boards/{id}/cards`) and the answer of its move have `statusLabel` too;
the columns of a board without its own are headed by the same texts, while `columns`, in the requests, takes codes.
`GET /api/issues/{key}/move/statuses` gives in `name` the text to show for each status in the target project.

`GET /api/projects/{key}/reports/breakdown?by=status` has `label` beside the code in `value`. A change of the status has
`fromLabel` and `toLabel` beside `from` and `to`, in the history (`GET /api/issues/{key}/history`) and in the activity of
an issue and of a project (`GET /api/issues/{key}/activity`, `GET /api/projects/{key}/activity`). A change of the links
has them too: `relates to WEB-2` for `relates WEB-2`, in the language of the request. They are null for the other fields,
but for an archive and a restore (below). Each row of the activity of a project has the `statusLabel` and the `category` of its issue too. The names are those
of the project the issue is in now, also for the changes made before it moved there. A status that was removed keeps its
name in the history.

An archive and a restore are in the history and in both activities as a change of the field `archived` (ADR-39): from
`active` to `archived`, then from `archived` to `restored`. For a subtask that followed its parent the new value has the
key of the parent after a space (`archived WEB-1`). `fromLabel` and `toLabel` say them in words, in the language of the
request: «active», «archived», «restored», «archived with WEB-1», «restored with WEB-1». Each row of the activity of a
project has `archived`: whether its issue is archived now.

`GET /api/issues/{key}/export?format=json` has the code in `status` and the text in `statusLabel`, for the issue, its
parent, its children and its links, each with the names of its own project; the history has the codes. It has `archived`
for the issue, its parent, its children and its links, and `archivedAt` and `archivedBy` for the issue. `schema` is still
1. The documents (`docx`, `odt`) have only the texts, with «Archived» beside the status of what is archived and beside an
archived parent.

- In a change, `name` left out changes nothing and an empty one removes it.
- The name of a status is of the project: every workflow with that status shows it, and a status removed and added again
  has it back. That of a transition is of its workflow, and a new workflow copies those of the default one.
- **403**: who does not see the issues of the project reads neither its workflows nor their statuses and transitions.
- **400**: more than 60 characters after trimming, or a control, bidirectional or zero-width character (the joiners
  U+200C and U+200D are accepted).
- **409**: another status of the project shows the same text, in English or in Italian, ignoring case. Two transitions
  may have the same name.
- **412**: an old `version`. A rename of a status raises the version of every workflow of the project that has it, so
  read them again after one.

## Lists and the search

- Lists are not paged unless they say so; each has a limit: the issues of a project at most 500 (newest first),
  the history of an issue at most its last 500 changes.
- `GET /api/projects/{key}/issues` leaves archived issues out; with `archived=true` it lists only them.
- The `parent` of an issue, each of its children and each of its links have `archived`: whether that issue is archived.
  `GET /api/issues/{key}/children` leaves the archived children of an issue that is not archived out of `items`,
  `progress`, `done`, `total` and `keys`, and names them in `archivedKeys` (empty when there are none); an archived issue
  lists all its children. The epics of a project leave archived epics and issues out.
- `POST /api/search` runs an ODQL query (ADR-16) and pages: `page` from 0, `size` up to 100 (25 by default), with
  `total` in the answer. Each row has `parent`, the key of its parent, `parentLabel`, the same key as a list shows it,
  with «Archived» beside it when the parent is archived and the user sees it, `statusLabel`, the text to show for its status
  with the name given by its project, `category`, the category of the status, `archived`, whether the issue is archived,
  and `_perm` with `plan`, `rank` and `edit`, all `false` on an archived issue. Filters, groups and sorting take the code
  of the status. With `activeOnly: true` the answer has no archived issue, in its rows, groups, totals and values,
  whatever the query says: it is what a list of the issues people work on sends.
- An issue has `archived`, and `archivedAt` and `archivedBy` when it is archived. `restoreParentFirst` is true on an
  archived subtask whose parent is archived too, also a parent that the user does not see: neither the issue nor the
  **409** of its restore names that one. A query that does not name the field
  `archived` finds only issues that are not archived; `archived = true` finds the archived ones, and
  `archived IN (true, false)` all of them ([the guide](guide/search.md#fields)).
- In a query a status is its code or one of its names, in quotes when it has spaces: `status = "In review"`, ignoring
  case. A name finds every code that the projects the user sees call so, and a code wins over a name
  ([the guide](guide/search.md#statuses)). A client that keeps a query should write the codes: they never change.

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  http://localhost:18080/api/search -d '{"query": "project = WEB AND status != done ORDER BY updated DESC", "size": 50}'
```

## Errors

Errors are Problems (RFC 9457, `application/problem+json`) with an English `title`:

| Status | When |
| --- | --- |
| 400 | The request is not valid; `errors` lists the fields, `path` a JSON Pointer into the body and `code` what is wrong |
| 401 | No token, or one not valid, expired or of a client not allowed |
| 403 | The user may not do it, or the tenant of `X-Tenant` is not theirs |
| 404 | Not found, or in a project of another tenant or one the user does not see |
| 409 | It conflicts with the state of something else (a key already used) |
| 412 | The `version` sent is not the current one, or an issue has moved or gone while the request waited for it |
| 429 | Too many requests (below) |

A JSON body is first checked against the schema of its operation in `docs/openapi.json`: a field of the wrong type or
format gets 400 with the title «The body does not match the API definition» and `code` the keyword of JSON Schema that
failed (`type`, `format`, `required`, `additionalProperties`). A `null` is a field not given; a field the schema does
not name is refused, with its own `path` (send only the fields of the operation, not a record read before).

```json
{ "type": "about:blank", "title": "Summary is required", "status": 400,
  "errors": [{ "path": "/summary", "code": "required" }] }
```

## Limits

Requests are limited per user or service account: 600 a minute by default with a token, and 600 a minute across the
sessions of a user (`ODT_SESSION_RATE_LIMIT`), both counted on Redis by authz-library. Past it the answer is 429 with
`Retry-After` in seconds.

## Webhooks

A project can tell other systems what happens in it (ADR-21, B): an admin of the project (`odt.project.edit`) adds up
to 10 webhooks under `/api/projects/{key}/webhooks`, or in the «Webhooks» screen of the project. Each has a name, an
`https` address on the internet, the events it wants (`*` for all, the future ones too) and an `active` flag.

| Method and path | What it does |
| --- | --- |
| `GET /api/projects/{key}/webhooks` | The webhooks, with the last delivery |
| `POST /api/projects/{key}/webhooks` | A new one: `name`, `url`, `events`; 201 with the `secret`, shown only here |
| `GET`, `PUT`, `DELETE /api/projects/{key}/webhooks/{id}` | One webhook; `PUT` with `version` (412 when it changed) |
| `POST /api/projects/{key}/webhooks/{id}/secret` | A new secret, in the answer; the old one signs too for 24 hours |
| `POST /api/projects/{key}/webhooks/{id}/ping` | «Send a test»: a `ping` event, at once |
| `GET /api/projects/{key}/webhooks/{id}/deliveries` | The last 50 deliveries |
| `POST /api/projects/{key}/webhooks/{id}/deliveries/{delivery}/again` | The same delivery queued again, with its id and body |

An address that is not `https`, has a user and password or a fragment, or resolves to a loopback, private, link-local,
shared or metadata address is refused (400, `/url`); it is checked again before each delivery, since DNS can change.
A name used by another webhook of the project, or an eleventh webhook, is 409.

### Events

| Type | `data` |
| --- | --- |
| `issue.created` | `key`, `url` of the issue in the API, `changes`: the fields set, as in the history |
| `issue.changed` | `key`, `url`, `changes`: `[{ "field", "from", "to" }]` |
| `issue.deleted` | `key` |
| `issue.moved` | `key` (the new one), `movedFrom`, `url`, `changes`: project, key, type, status and the values lost; sent to the webhooks of both projects |
| `issue.archived`, `issue.restored` | `key`, `url`; for a subtask that followed its parent, `with`: the key of the parent. One for each issue, without `changes`: no `issue.changed` comes with it |
| `comment.posted` | `key`, `url` of its comments, `comment` (id), `edited`; not the text |
| `attachment.added`, `attachment.removed` | `key`, `url` of its attachments, `attachment` (id), `filename` |
| `worklog.created`, `worklog.updated`, `worklog.deleted` | `key`, `url` of its work log, `worklog` (id), `minutes`; not the comment. The issue also sends `issue.changed` with `timeSpent` and `remainingEstimate` |
| `sprint.started` | `sprint` (id), `name`, `url` of the sprints, `startsOn`, `endsOn`, `committedPoints` |
| `sprint.completed` | `sprint`, `name`, `url`, `done`, `carried`, `donePoints`, `carriedPoints` |
| `ping` | `webhook`: its name |

Every request is a `POST` of JSON:

```json
{ "id": "1f0c…", "type": "issue.changed", "time": "2026-11-12T10:15:00Z",
  "tenant": "ACME", "project": "WEB", "actor": "mario.rossi",
  "data": { "key": "WEB-42", "url": "https://odt.example.org/api/issues/WEB-42",
            "changes": [{ "field": "status", "from": "todo", "to": "in_progress" }] } }
```

A status is always its code, in `from` and `to`, also when the project gives it a name: a new name sends no event and
changes nothing in the next ones. The text to show is in the API (`statusLabel`, `label`).

The payload holds no copy of the resource: the receiver reads more through the API when it needs it. The fields of
`data` follow the rule of the versions above: new ones may come in 1.x, none goes away.

### Signature

The requests follow [Standard Webhooks](https://www.standardwebhooks.com/), so its libraries verify them. Each one
carries:

- `webhook-id`: the `id` of the payload, the same in every attempt of a delivery;
- `webhook-timestamp`: seconds since 1970 of this attempt;
- `webhook-signature`: `v1,<base64 HMAC-SHA256 of "<id>.<timestamp>.<body>">`, the key being the bytes of the secret
  after `whsec_`, base64-decoded. After a rotation there are two, separated by a space, for 24 hours.

A receiver computes the signature of the body it got, as it got it, compares it in constant time with each one of the
header, and refuses a timestamp more than 5 minutes away from its clock. In Java:

```java
byte[] key = Base64.getDecoder().decode(secret.substring("whsec_".length()));
Mac mac = Mac.getInstance("HmacSHA256");
mac.init(new SecretKeySpec(key, "HmacSHA256"));
String expected = "v1," + Base64.getEncoder().encodeToString(
        mac.doFinal((id + "." + timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
```

### Delivery

- Any 2xx answer within 10 seconds is a delivery; redirects are not followed.
- Anything else is tried again after 1, 5 and 30 minutes, then 2, 6 and 12 hours, and given up after the seventh
  attempt.
- A webhook whose deliveries have been given up for 3 days is turned off, and the admins of the project get a message
  in the application. Turned on again (`PUT` with `active: true`), it starts with the new events.
- The order is not guaranteed and a delivery can arrive twice: `time` and `id` let a receiver sort and drop
  duplicates.
- Deliveries are kept for 30 days.
