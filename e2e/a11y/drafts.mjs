// Unsaved edits on the issue page (JIRA-04): text typed in a box and not saved must survive what else happens on the
// page. Each scenario types in a box, does something else (saves another field, votes, switches field, …) and looks at
// the box again, in a headless browser, signed in as a user of the development tenants. It writes data: it makes its own
// project, with its own issues, and so refuses any --front that is not on this machine.
//
//   node e2e/a11y/drafts.mjs --front http://localhost:28090 --user mario.rossi --password … [--only draft-details,switch]
//
// One line per scenario: "ok   name: …" when the text is kept, "FAIL name: …" (with the text typed and the text shown)
// when it is lost, "ERROR name: …" when the scenario could not run (an element not found is an ERROR, never an ok).
// A last line gives the three counts. The exit code is 2 with an ERROR or an unknown name in --only (always), 1 with a
// FAIL and --strict, else 0: without --strict the script only reports.
//
// --only takes scenario names or group names (drafts, switch, cause, body, points), separated by commas.
// --locale (default en-GB), --channel msedge (or chrome) uses a browser installed on the machine instead of the Chromium
// of Playwright.
import { chromium } from 'playwright';

const argv = process.argv.slice(2);
const args = Object.fromEntries(argv.reduce((pairs, value, i, all) =>
  value.startsWith('--') ? [...pairs, [value.slice(2), all[i + 1]]] : pairs, []));
// A flag without a value is read by the parser above as the name of the next option: look for it by itself
const strict = argv.includes('--strict');
for (const name of ['front', 'user', 'password']) {
  if (!args[name]) {
    console.error(`missing --${name}`);
    process.exit(2);
  }
}
let host;
try {
  host = new URL(args.front).hostname;
} catch {
  console.error('--front is not an address');
  process.exit(2);
}
if (host !== 'localhost' && host !== '127.0.0.1') {
  console.error(`refusing ${host}: this check writes projects and issues, run it against a local installation only`);
  process.exit(2);
}
const front = args.front.replace(/\/$/, '');

const SAVED = 'Saved description of the issue';
const TYPED = 'A sentence typed and not saved';
const TIMEOUT = 15000;

// What a scenario sees on the page ------------------------------------------------------------------------------

/** The box of a field of a form: the read view, the editor (when open) and its save button. */
const field = (page, name) => {
  const box = page.locator(`main [data-lc-input$="-${name}"]`).first();
  return {
    name,
    box,
    view: box.locator('[id$="-view"]'),
    editor: box.locator('[contenteditable="true"], input:not([type="hidden"]), textarea').first(),
    save: box.locator('.editor-actions button').first(),
  };
};

/** The text in the editor of a field, null when it is closed. */
async function shown(f) {
  if (await f.editor.count() === 0) {
    return null;
  }
  return f.editor.evaluate((node) => node.isContentEditable ? node.textContent : node.value);
}

/** Opens the editor of a field and types the text in it. */
async function type(f, text) {
  await f.view.waitFor({ timeout: TIMEOUT });
  await f.view.click();
  await f.editor.waitFor({ timeout: TIMEOUT });
  await f.editor.fill(text);
  const typed = await shown(f);
  if (typed !== text) {
    throw new Error(`the editor of ${f.name} did not take the text: it shows ${JSON.stringify(typed)}`);
  }
}

/** Opens the page of an issue and waits until it is drawn and quiet. */
async function open(page, issue) {
  await page.goto(`${front}/projects/issue-detail?key=${project}&issue=${issue}`);
  await page.waitForLoadState('networkidle');
  await field(page, 'description').view.waitFor({ timeout: TIMEOUT });
  await field(page, 'priority').view.waitFor({ timeout: TIMEOUT });
}

const isIssueGet = (issue) => (response) => response.request().method() === 'GET'
  && new URL(response.url()).pathname === `/api/issues/${issue}`;

/**
 * Runs an action of the page, checks that it wrote (every write answered 2xx) and waits for the GET of the issue that
 * follows, then lets the page draw it. An action that did not write is not a scenario that ran.
 */
async function act(page, issue, action) {
  const writes = [];
  const onResponse = (response) => {
    const { pathname } = new URL(response.url());
    if (response.request().method() !== 'GET' && pathname.startsWith('/api/')) {
      writes.push(`${response.request().method()} ${pathname} ${response.status()}`);
    }
  };
  page.on('response', onResponse);
  const reloaded = page.waitForResponse(isIssueGet(issue), { timeout: TIMEOUT });
  reloaded.catch(() => {});
  try {
    await action();
    await reloaded;
  } finally {
    page.off('response', onResponse);
  }
  await page.waitForTimeout(600);
  if (!writes.length) {
    throw new Error('the action sent no write request');
  }
  const refused = writes.filter((w) => !/ 2\d\d$/.test(w));
  if (refused.length) {
    throw new Error(`the action was refused: ${refused.join(', ')}`);
  }
  return writes;
}

/** Picks another priority in Details: a list saves as soon as a value is picked. */
async function choosePriority(page) {
  await field(page, 'priority').view.click({ timeout: TIMEOUT });
  await page.locator('.ant-select-item-option[title="High"]').click({ timeout: TIMEOUT });
}

/** Details shows the new priority: the save went through and the field is closed again. */
async function seePriority(page) {
  const priority = field(page, 'priority');
  await priority.view.waitFor({ timeout: TIMEOUT });
  if (!/High/.test(await priority.view.innerText())) {
    throw new Error('Details does not show the new priority');
  }
}

async function pickPriority(page) {
  await choosePriority(page);
  await seePriority(page);
}

/** The other actions of the panel on the right, each of them ends with a reload of the issue (D-05). */
const vote = (page) => page.getByRole('button', { name: /Votes/ }).click({ timeout: TIMEOUT });

async function watch(page) {
  await page.getByRole('button', { name: /Watchers/ }).click({ timeout: TIMEOUT });
  // The creator watches their own issue: the menu offers to stop, else to start
  await page.getByRole('menuitem', { name: /^(Watch|Stop watching)$/ }).click({ timeout: TIMEOUT });
}

async function moreActions(page, item) {
  await page.getByRole('button', { name: 'More actions' }).click({ timeout: TIMEOUT });
  await page.getByRole('menuitem', { name: item }).click({ timeout: TIMEOUT });
}

const flag = (page) => moreActions(page, 'Add flag');

async function logWork(page) {
  await moreActions(page, 'Log work');
  const dialog = page.getByRole('dialog');
  await dialog.locator('[data-lc-input$="-timeSpent"] input').fill('30m', { timeout: TIMEOUT });
  await dialog.getByRole('button', { name: 'Log', exact: true }).click({ timeout: TIMEOUT });
}

async function changeStatus(page) {
  await page.locator('main').getByRole('button', { name: /^(To do|In progress|Done)/ }).first().click({ timeout: TIMEOUT });
  await page.getByRole('menuitem').filter({ hasNotText: /workflow/i }).first().click({ timeout: TIMEOUT });
}

// The verdicts ----------------------------------------------------------------------------------------------------

const quote = (text) => text === null ? 'nothing, the editor is closed' : JSON.stringify(text);
const kept = (typed, now, how) => now === typed
  ? { ok: true, text: `${how}: the text typed is still in the editor` }
  : { ok: false, text: `${how}: typed ${quote(typed)}, shown ${quote(now)}` };

// The scenarios ---------------------------------------------------------------------------------------------------

/** Types in a box, does something else on the page, and looks at the box. */
const draft = (name, box, typed, how, action) => ({
  name,
  group: 'drafts',
  async run(page, issue) {
    await open(page, issue);
    const f = field(page, box);
    await type(f, typed);
    await act(page, issue, () => action(page));
    return kept(typed, await shown(f), how);
  },
});

/** Waits for a request of the page and checks what it answered. */
const exchange = (page, method, path) => {
  const wait = page.waitForResponse((r) => r.request().method() === method && new URL(r.url()).pathname === path,
    { timeout: TIMEOUT });
  wait.catch(() => {});
  return wait;
};

const scenarios = [
  draft('draft-details', 'description', TYPED, 'a priority picked in Details', pickPriority),
  draft('draft-vote', 'description', TYPED, 'a vote', vote),
  draft('draft-watch', 'description', TYPED, 'watching changed', watch),
  draft('draft-flag', 'description', TYPED, 'a flag added', flag),
  draft('draft-worklog', 'description', TYPED, 'work logged', logWork),
  draft('draft-status', 'description', TYPED, 'a status change', changeStatus),
  draft('draft-summary', 'summary', 'A summary typed and not saved', 'a priority picked in Details', pickPriority),
  draft('draft-estimate', 'originalEstimate', '3h', 'a priority picked in Details', pickPriority),

  // Two fields of one form (Time tracking): the editor of the first one when the second one is opened
  {
    name: 'switch-changed',
    group: 'switch',
    async run(page, issue) {
      await open(page, issue);
      const first = field(page, 'originalEstimate');
      const second = field(page, 'remainingEstimate');
      await type(first, '3h');
      await second.view.click();
      await second.editor.waitFor({ timeout: TIMEOUT });
      await page.waitForTimeout(400);
      return kept('3h', await shown(first), 'the remaining estimate opened after typing in the original estimate');
    },
  },
  {
    name: 'switch-unchanged',
    group: 'switch',
    async run(page, issue) {
      await open(page, issue);
      const first = field(page, 'originalEstimate');
      const second = field(page, 'remainingEstimate');
      await first.view.click();
      await first.editor.waitFor({ timeout: TIMEOUT });
      await second.view.click();
      await second.editor.waitFor({ timeout: TIMEOUT });
      await page.waitForTimeout(400);
      const closed = (await first.editor.count()) === 0 && await first.view.isVisible();
      return closed
        ? { ok: true, text: 'an original estimate opened and not changed closes when the remaining estimate opens' }
        : { ok: false, text: 'an original estimate opened and not changed is still open when the remaining estimate opens' };
    },
  },

  // Where the loss comes from: the reload of the issue, and nothing else
  {
    name: 'cause-held',
    group: 'cause',
    async run(page, issue) {
      await open(page, issue);
      const description = field(page, 'description');
      await type(description, TYPED);
      // The reload of the issue that follows the save is held back until the script lets it go
      let held;
      const requested = new Promise((resolve) => {
        held = resolve;
      });
      await page.route(new RegExp(`/api/issues/${issue}$`), (route) =>
        route.request().method() === 'GET' ? held(route) : route.continue());
      const patched = exchange(page, 'PATCH', `/api/issues/${issue}`);
      await choosePriority(page);
      const saved = await patched;
      if (saved.status() !== 200) {
        throw new Error(`the save of the priority answered ${saved.status()}`);
      }
      const route = await Promise.race([requested,
        new Promise((_, reject) => setTimeout(() => reject(new Error('the page did not reload the issue')), TIMEOUT))]);
      await page.waitForTimeout(600);
      const during = await shown(description);
      const reloaded = page.waitForResponse(isIssueGet(issue), { timeout: TIMEOUT });
      reloaded.catch(() => {});
      await route.continue();
      await reloaded;
      await page.waitForTimeout(600);
      await seePriority(page);
      const after = await shown(description);
      const text =`while the reload is held ${during === TYPED ? 'the text is still there' : `the text is ${quote(during)}`}; ` +
        `after it is let go ${after === TYPED ? 'the text is kept' : `the text is lost, shown ${quote(after)}`}`;
      return { ok: during === TYPED, text };
    },
  },
  {
    name: 'cause-plan',
    group: 'cause',
    async run(page, issue) {
      await open(page, issue);
      const description = field(page, 'description');
      await type(description, TYPED);
      let issueReloads = 0;
      page.on('request', (request) => {
        if (request.method() === 'GET' && new URL(request.url()).pathname === `/api/issues/${issue}`) {
          issueReloads += 1;
        }
      });
      const points = field(page, 'points');
      await points.view.click({ timeout: TIMEOUT });
      await points.editor.waitFor({ timeout: TIMEOUT });
      await points.editor.fill('5');
      const put = exchange(page, 'PUT', `/api/issues/${issue}/plan`);
      const reloaded = exchange(page, 'GET', `/api/issues/${issue}/plan`);
      await points.save.click();
      const saved = await put;
      if (saved.status() !== 200) {
        throw new Error(`the save of the story points answered ${saved.status()}`);
      }
      await reloaded;
      await page.waitForTimeout(600);
      const result = kept(TYPED, await shown(description), 'story points saved, which reload only the plan');
      return { ...result, text: `${result.text} (the issue was reloaded ${issueReloads} times)` };
    },
  },

  // The story points: the page sends the version it read, and a save over points that someone else changed is refused
  {
    name: 'points-version',
    group: 'points',
    async run(page, issue, { api }) {
      await open(page, issue);
      const points = field(page, 'points');
      await type(points, '5');
      // Someone else saves other points for the same issue, from the same session
      const read = (await api('GET', `/api/issues/${issue}/plan`)).json;
      const other = await api('PUT', `/api/issues/${issue}/plan`, { points: 9, version: read.version });
      if (other.status !== 200) {
        throw new Error(`the other save of the points answered ${other.status} ${other.text}`);
      }
      const request = page.waitForRequest((r) => r.method() === 'PUT'
        && new URL(r.url()).pathname === `/api/issues/${issue}/plan`, { timeout: TIMEOUT });
      request.catch(() => {});
      const put = exchange(page, 'PUT', `/api/issues/${issue}/plan`);
      await points.save.click({ timeout: TIMEOUT });
      const body = (await request).postDataJSON();
      const status = (await put).status();
      const problems = [];
      if (typeof body.version !== 'number') {
        problems.push(`the body has version ${JSON.stringify(body.version)}, not a number`);
      }
      if (status !== 412) {
        problems.push(`the save answered ${status}, not 412`);
      }
      const toast = await page.getByText(/Someone else changed it in the meantime/).first()
        .waitFor({ timeout: 5000 }).then(() => true, () => false);
      if (!toast) {
        problems.push('the page showed no message that someone else changed the points');
      }
      const after = (await api('GET', `/api/issues/${issue}/plan`)).json;
      if (after.points !== 9) {
        problems.push(`the points are now ${JSON.stringify(after.points)}, the other save had set 9`);
      }
      return problems.length
        ? { ok: false, text: `points saved over a newer value: ${problems.join('; ')} (body ${JSON.stringify(body)})` }
        : { ok: true, text: `points saved over a newer value: the body is ${JSON.stringify(body)}, refused with 412, the message is shown, the points are still 9` };
    },
  },
  {
    name: 'points-reorder',
    group: 'points',
    async run(page, issue, { api }) {
      await open(page, issue);
      const points = field(page, 'points');
      await type(points, '5');
      // The order of the backlog changes in between: it must not refuse the save
      const moved = await api('POST', `/api/projects/${project}/backlog/cards/${issue}/move`, { to: 'top' });
      if (moved.status !== 200) {
        throw new Error(`the move to the top of the backlog answered ${moved.status} ${moved.text}`);
      }
      const request = page.waitForRequest((r) => r.method() === 'PUT'
        && new URL(r.url()).pathname === `/api/issues/${issue}/plan`, { timeout: TIMEOUT });
      request.catch(() => {});
      const put = exchange(page, 'PUT', `/api/issues/${issue}/plan`);
      await points.save.click({ timeout: TIMEOUT });
      const body = (await request).postDataJSON();
      const status = (await put).status();
      const after = (await api('GET', `/api/issues/${issue}/plan`)).json;
      const problems = [];
      if (typeof body.version !== 'number') {
        problems.push(`the body has version ${JSON.stringify(body.version)}, not a number`);
      }
      if (status !== 200) {
        problems.push(`the save answered ${status}, not 200`);
      }
      if (after.points !== 5) {
        problems.push(`the points are now ${JSON.stringify(after.points)}, not 5`);
      }
      return problems.length
        ? { ok: false, text: `points saved after a reorder: ${problems.join('; ')} (body ${JSON.stringify(body)})` }
        : { ok: true, text: `points saved after a reorder: the body is ${JSON.stringify(body)}, the save answered 200, the points are 5` };
    },
  },

  // What the page sends when one custom field is saved (D-03, D-09): that field alone, and the version
  {
    name: 'body-custom',
    group: 'body',
    async run(page, issue, { api }) {
      await open(page, issue);
      const customer = field(page, 'custom.customer');
      await type(customer, 'Initech');
      const request = page.waitForRequest((r) => r.method() === 'PATCH'
        && new URL(r.url()).pathname === `/api/issues/${issue}`, { timeout: TIMEOUT });
      request.catch(() => {});
      const patched = exchange(page, 'PATCH', `/api/issues/${issue}`);
      await customer.save.click({ timeout: TIMEOUT });
      const body = (await request).postDataJSON();
      const saved = await patched;
      if (saved.status() !== 200) {
        throw new Error(`the save of the customer answered ${saved.status()}`);
      }
      const keys = Object.keys(body.custom ?? {});
      const after = (await api('GET', `/api/issues/${issue}`)).json;
      const problems = [];
      if (keys.length !== 1 || keys[0] !== 'customer' || body.custom.customer !== 'Initech') {
        problems.push(`custom holds ${JSON.stringify(body.custom)} instead of the customer alone`);
      }
      if (typeof body.version !== 'number') {
        problems.push(`version is ${JSON.stringify(body.version)}, not a number`);
      }
      if (Object.keys(body).some((key) => key !== 'custom' && key !== 'version')) {
        problems.push(`the body also holds ${Object.keys(body).filter((key) => key !== 'custom' && key !== 'version').join(', ')}`);
      }
      if (after?.custom?.region !== 'Emea') {
        problems.push(`the region is now ${JSON.stringify(after?.custom?.region)}, it was "Emea"`);
      }
      return problems.length
        ? { ok: false, text: `a custom field saved: ${problems.join('; ')} (body ${JSON.stringify(body)})` }
        : { ok: true, text: `a custom field saved: the body is ${JSON.stringify(body)}, the region is still "Emea"` };
    },
  },
];

// What it does ----------------------------------------------------------------------------------------------------

const known = new Set(scenarios.flatMap((s) => [s.name, s.group]));
const only = args.only ? args.only.split(',').map((s) => s.trim()).filter(Boolean) : null;
const unknown = (only ?? []).filter((name) => !known.has(name));
if (unknown.length || (args.only && !only.length)) {
  console.error(`unknown name in --only: ${unknown.join(', ') || args.only} (known: ${[...known].join(', ')})`);
  process.exit(2);
}
const wanted = scenarios.filter((s) => !only || only.includes(s.name) || only.includes(s.group));

const counts = { ok: 0, FAIL: 0, ERROR: 0 };
const line = (kind, name, text) => {
  counts[kind] += 1;
  // Whatever an error says, the password is not in it
  console.log(`${kind.padEnd(4)} ${name}: ${String(text).split(args.password).join('***')}`);
};

const browser = await chromium.launch({ channel: args.channel });
let project;
let signedIn;
try {
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 }, locale: args.locale ?? 'en-GB' });
  signedIn = await context.newPage();
  // Sign in through the runtime and Keycloak, as a person does
  await signedIn.goto(`${front}/`);
  await signedIn.fill('#username', args.user);
  await signedIn.fill('#password', args.password);
  await Promise.all([signedIn.waitForURL(`${front}/**`), signedIn.click('#kc-login')]);

  const api = (method, path, body) => signedIn.evaluate(async (call) => {
    const xsrf = decodeURIComponent((document.cookie.match(/XSRF-TOKEN=([^;]+)/) || [])[1] || '');
    const response = await fetch(call.path, {
      method: call.method,
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf },
      body: call.body === undefined ? undefined : JSON.stringify(call.body),
    });
    const text = await response.text();
    let json = null;
    try {
      json = text ? JSON.parse(text) : null;
    } catch {
      json = null;
    }
    return { status: response.status, json, text: text.slice(0, 300) };
  }, { method, path, body });
  const need = async (what, status, call) => {
    const answer = await call;
    if (answer.status !== status) {
      throw new Error(`${what}: answered ${answer.status} ${answer.text}`);
    }
    return answer.json;
  };

  // Its own data: a project with a key of its own, a developer and two custom fields
  project = `D${Date.now().toString(36).toUpperCase().slice(-7)}`;
  const issueFor = async (label) => {
    const created = await need(`creating an issue for ${label}`, 201, api('POST', `/api/projects/${project}/issues`, {
      summary: `Drafts ${label}`, type: 'task', description: SAVED, originalEstimate: '2h', remainingEstimate: '1h',
      custom: { customer: 'Acme', region: 'Emea' },
    }));
    // A reporter cannot vote for their own issue: the reporter is someone else
    await need(`setting the reporter of ${created.key}`, 200,
      api('PATCH', `/api/issues/${created.key}`, { reporter: 'anna.bianchi', version: created.version }));
    return created.key;
  };
  if (wanted.length) {
    try {
      await need('creating the project', 201, api('POST', '/api/projects', { key: project, name: `Unsaved edits ${project}` }));
      await need('adding anna.bianchi', 200, api('POST', `/api/projects/${project}/members`,
        { username: 'anna.bianchi', role: 'developer' }));
      for (const [key, label] of [['customer', 'Customer'], ['region', 'Region']]) {
        await need(`defining the field ${key}`, 201,
          api('POST', `/api/projects/${project}/field-definitions`, { key, label, type: 'text' }));
      }
    } catch (error) {
      line('ERROR', 'setup', error.message);
      throw error;
    }
  }

  for (const scenario of wanted) {
    let page;
    try {
      const issue = await issueFor(scenario.name);
      page = await context.newPage();
      const result = await scenario.run(page, issue, { api });
      line(result.ok ? 'ok' : 'FAIL', scenario.name, result.text);
    } catch (error) {
      line('ERROR', scenario.name, String(error.message ?? error).split('\n')[0]);
    } finally {
      await page?.close();
    }
  }
} catch (error) {
  if (!counts.ERROR) {
    line('ERROR', 'setup', error.message);
  }
} finally {
  await browser.close();
}
console.log(`result: ${counts.ok} ok, ${counts.FAIL} FAIL, ${counts.ERROR} ERROR`);
process.exit(counts.ERROR ? 2 : strict && counts.FAIL ? 1 : 0);
