# End-to-end check of authz-library (F0)

Result on 31 October 2026: **all checks passed**. The OpenDevTrack back end, built on the authz-library 2.0.1
libraries, talks to the Quadrava runtime 0.45.0 as the contracts of Quadrava ask, with the versions OpenDevTrack targets.

## What runs

```
browser / kits ──▶ quadrava-runtime 0.45.0 (:28090) ──/bff /authz /logout /oauth2──▶ backend/ (:28080, profile dev)
                                                                                    │ authz-bff, authz-session, authz-rbac 2.0.1
                         Keycloak 26.8.0 (:28180, realm opendevtrack) ◀── OIDC ─────┤
                         PostgreSQL 18.6 (:25432) ◀── RBAC schema + odt.* catalogue ┤
                         Redis 8.2 (:26379) ◀── Spring Session (indexed) ───────────┤
                         Mailpit 1.27 (SMTP :21025, mails :28025) ◀── outbox ───────┘
```

- `backend/`: the OpenDevTrack monolith as it is in F0, only the libraries and one `SecurityFilterChain`
  (`platform/SecurityConfig.java`). No Modulith modules yet: they are F1.
- `R__odt_permission_catalogue.sql`: the global permissions and roles of OpenDevTrack, applied by the Flyway of
  `authz-rbac` after its own migrations (ADR-07). With the `dev` profile, `V100__dev_tenants_and_users.sql` adds two
  tenants (ACME, GLOBEX) and two users: `mario.rossi` (one tenant) and `anna.bianchi` (two tenants).
- From F1 the registry kit calls `backend/` directly (`:28080/registry/**`) with access tokens of the public client `opendevtrack-tools` (password grant, development only).
- `e2e/authz/`: Compose file, Keycloak realm `opendevtrack` and the script. Credentials are generated at each first
  start into `e2e/authz/.work/.env` (gitignored).

## How to run it

```bash
export JAVA_HOME=<JDK 25>
e2e/authz/run.sh up
e2e/authz/run.sh check
e2e/authz/run.sh down
```

Maven must reach the authz-library packages: see [backend/README.md](../backend/README.md).

## Results

| Check | Result |
| --- | --- |
| Quadrava kit `conformance-bff`, no session | 6 checks run, 7 skipped (they need a session), 0 failed |
| Quadrava kit `conformance-authz`, sessions of `mario.rossi` and `anna.bianchi` | 11 of 11 |
| `odt.*` permissions in the session of `mario.rossi` | `odt.project.browse`, `odt.project.create`, `odt.user.browse` |
| Quadrava kit `conformance-bff`, session of `anna.bianchi` with two tenants | 13 of 13 (tenants, switch by POST only, CSRF, logout) |
| Quadrava kit `conformance-registry`, bearer tokens of `mario.rossi` (author) and `anna.bianchi` (reviewer), from F1 | 25 of 25 with `--protected-env none` (validation, If-Match, four eyes, references, asset packs; the four checks of a protected environment skipped, ADR-12) |
| `ui/` published to the registry (`development`) and served by the runtime, from F1 | 7 documents; home and projects screens in both themes and languages |
| A mention mailed at once through the outbox (ADR-18), from F4 | the mail of the new issue in Mailpit |
| Tenant switch kept for the next login (ADR-08) | ACME → GLOBEX, then GLOBEX after a new login |
| The sessions of a user (A7), from F5 | `GET /bff/sessions` lists the current one; Sign out of the user in the admin API of Keycloak ends the session of the BFF (back-channel logout) |
| The sample projects of `stack/samples.sh` (`run.sh samples`), from F5 | added by the API as the local stack and the demo do, with their named statuses read back |
| axe-core on 12 main screens, signed in as `mario.rossi` (ADR-23, `e2e/a11y`), from F5 | no serious or critical violation outside `e2e/a11y/allowlist.json`, empty since Quadrava 0.14.0 (Q19), and no violation of the Content-Security-Policy reported by the browser |
| Unsaved text on the issue page and changes of someone else (`e2e/a11y/drafts.mjs`, two users), from F5 | all the scenarios in English, those with a notice or a message also in Italian, axe-core with the editors and the notice open |
| The side panel of the issue page (`e2e/a11y/drafts.mjs`, group `panel`), from F5 | in view and scrolling by itself on a desktop and a short window, from the keyboard, at 200%, after a reload; as the rest of the page on a phone and on paper; English and Italian |
| The names of statuses and transitions (`e2e/a11y/drafts.mjs`, group `names`, ADR-38), from F5 | given and removed in the workflow editor; shown on the status button, in its menu, in the workflow window and on its graph, on the boards, in «Move», in the search and in the Summary, while the page sends the codes; in the six tables with a status, in the colour of the category, and in the history, also after the status is removed (Quadrava 0.44.0, Q76); a project without names as before; names with HTML and Markdown shown as written; a name of 60 characters inside the button and the graph (Q77); shortened in the tables, with the actions of the row in view (Q79); a graph wider than its window with the current status in view (Q80); the colour of the category in the recent activity (Q81); typing in a window while it opens (Q78, Q82); English and Italian |
| ZAP baseline scan through the runtime, signed in (`run.sh zap`, ADR-23), from F5 | no medium or high alert outside `e2e/zap/allowlist.json` (only the public ids of the sessions, whose digits can pass as a card number; since Quadrava 0.14.0 the pages carry a CSP, Q18, tightened in 0.15.0, Q21); low: the `XSRF-TOKEN` cookie of authz-library is readable by scripts, as the front end needs, and has no `SameSite` |
| In the browser: login through the runtime, the user menu | «Spazio di lavoro» with both tenants, GLOBEX selected, 2 permissions |

The kits come from the Quadrava tag `v0.45.0`, the pinned release (downloaded file by file, not cloned); until 0.2.0
they came from `main` at `9fa1916`, since the authorization kit with session cookies was not in `v0.1.0`.

## Found along the way

- **The login rate limit of authz-library works**: 20 starts of the login per minute per IP; a browser login right
  after the kits got `429` with a Problem. Expected, but the `check` makes about ten logins: running it twice in a
  minute fails. From F5 `check` waits a minute before the browser of axe-core signs in, and `zap` tries its login again
  after the window.
- **Problem texts in Italian** in authz-library («Troppi tentativi di accesso»): request A3.
- **RBAC tables in the `public` schema**: authz-rbac had no schema setting; request A2, released in authz-library
  2.2.0 and adopted: the tables are in the schema `authz`.
- **Maven packages need a token**: GitHub Packages answers `401` without one, also to read. This machine has no
  `settings.xml`: the build used the copies of 2.0.1 already in the local Maven repository (installed by the
  authz-library build), not a download. No longer so since authz-library 2.9.0, which is on Maven Central (A11).
- **The demo screens of the runtime show nothing to these users** («Nessuna funzione disponibile»): correct, the
  navigation is filtered by permissions they do not have.
