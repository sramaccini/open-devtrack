// Unsaved edits on the issue page (JIRA-04): text typed in a box and not saved must survive what else happens on the
// page, and a change of someone else is never overwritten in silence. Each scenario types in a box, does something else
// (saves another field, votes, switches field, …) and looks at the box again, in a headless browser, signed in as a user
// of the development tenants; the someone else is anna.bianchi, with the same password. The group panel looks at the side
// panel, which stays in view while the page scrolls (JIRA-05). The group names looks at the names of statuses and
// transitions (JIRA-03, ADR-38): its scenarios change a workflow, so each has a project of its own. The group archive
// archives and restores issues (ADR-39), from the confirmation to the lists they leave, each in a project of its own. It
// writes data: it makes its own projects, with their issues, and so refuses any --front that is not on this machine.
//
//   node e2e/a11y/drafts.mjs --front http://localhost:28090 --user mario.rossi --password … [--only draft-details,switch]
//
// One line per scenario: "ok   name: …" when the text is kept, "FAIL name: …" (with the text typed and the text shown)
// when it is lost or something else is wrong, "ERROR name: …" when the scenario could not run (an element not found is
// an ERROR, never an ok). A last line gives the three counts. The exit code is 2 with an ERROR or an unknown name in
// --only (always), 1 with a FAIL and --strict, else 0: without --strict the script only reports.
//
// --only takes scenario names or group names (drafts, switch, cause, body, points, conflict, axe, panel, names, members,
// archive), separated by commas. --locale (default en-GB; with it-IT the groups conflict, axe, panel, names, members and
// archive, and points-version), --channel msedge
// (or chrome) uses a browser installed on the machine instead of the Chromium of Playwright.
import { readFileSync } from 'node:fs';
import { chromium } from 'playwright';
import { AxeBuilder } from '@axe-core/playwright';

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
const OTHER = 'A description saved by someone else';
const TIMEOUT = 15000;

// The texts of the page in the language of the run: those of ui/, and those built into Quadrava
const locale = args.locale ?? 'en-GB';
const language = locale.startsWith('it') ? 'it' : 'en';
const here = (path) => JSON.parse(readFileSync(new URL(path, import.meta.url), 'utf8'));
const texts = here(`../../ui/i18n/${language}.json`);
const CHANGED = texts['issues.changed_meanwhile'];
// The last ones are not in ui/: the history of an archive has its words from the back end (audit/texts)
const NOTICE = language === 'it'
  ? { keep: 'Tieni il mio', use: 'Usa il loro', panel: 'Pannello laterale', edges: 'Nomi dei collegamenti',
    filter: 'Filtra {label}', changed: 'ha modificato {field} da {from} a {to}', history: 'Cronologia',
    active: 'attiva', archived: 'archiviata', restored: 'ripristinata' }
  : { keep: 'Keep mine', use: 'Use theirs', panel: 'Side panel', edges: 'Connection names',
    filter: 'Filter {label}', changed: 'changed {field} from {from} to {to}', history: 'History',
    active: 'active', archived: 'archived', restored: 'restored' };
const allowed = here('allowlist.json').allowed;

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
    cancel: box.locator('.editor-actions').first().locator('button').last(),
    notice: box.locator('.draft-notice'),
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

const MENU = '.ant-dropdown';
const LIST = '.ant-select-dropdown';
const WINDOW = '.ant-modal';

/**
 * A menu, a list or a window has finished opening. Before that it is still growing: a click on it can miss the button, and
 * what is under it can be seen. A page behind the others may draw one frame a second, so the time it takes is not known,
 * and in Edge the classes of the animation can stay on the element after its end: only the animation itself says it.
 */
async function still(page, what) {
  await page.locator(what).first().waitFor({ timeout: TIMEOUT });
  await page.waitForFunction((selector) => document.querySelector(selector)?.getAnimations()
    .every((one) => one.playState === 'finished'), what, { timeout: TIMEOUT });
}

/** The menu closed before is gone: opened again while it closes, a menu is taken away together with the old one. */
const menuGone = (page) => page.locator(MENU).waitFor({ state: 'detached', timeout: TIMEOUT });

/** The menu of the status button has finished opening: the button says so first, then the menu stops moving. */
async function statusMenuOpen(page) {
  await page.locator('[data-node-id="issue-status"] button[aria-expanded="true"]').waitFor({ timeout: TIMEOUT });
  await still(page, MENU);
}

/** Opens the page of an issue and waits until it is drawn and quiet. */
async function open(page, issue, key = project) {
  await page.goto(`${front}/projects/issue-detail?key=${key}&issue=${issue}`);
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
const vote = (page) => page.getByRole('button', { name: new RegExp(texts['issues.votes']) }).click({ timeout: TIMEOUT });

async function watch(page) {
  await page.getByRole('button', { name: /Watchers/ }).click({ timeout: TIMEOUT });
  // The creator watches their own issue: the menu offers to stop, else to start
  await page.getByRole('menuitem', { name: /^(Watch|Stop watching)$/ }).click({ timeout: TIMEOUT });
}

async function moreActions(page, item) {
  await page.getByRole('button', { name: texts['issues.more_actions'] }).click({ timeout: TIMEOUT });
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

/** The outcome of a scenario that checks more than one thing. */
const verdict = (how, problems, good) => problems.length
  ? { ok: false, text: `${how}: ${problems.join('; ')}` }
  : { ok: true, text: `${how}: ${good}` };

/** The bodies of the writes the page sends to a path from now on. */
function sent(page, method, path) {
  const bodies = [];
  page.on('request', (request) => {
    if (request.method() === method && new URL(request.url()).pathname === path) {
      bodies.push(request.postDataJSON());
    }
  });
  return bodies;
}

/** Someone else, in a session of their own, saves a change of the issue. */
async function otherSaves(other, issue, change) {
  const { version } = (await other('GET', `/api/issues/${issue}`)).json;
  const saved = await other('PATCH', `/api/issues/${issue}`, { ...change, version });
  if (saved.status !== 200) {
    throw new Error(`the save of the other user answered ${saved.status} ${saved.text}`);
  }
}

/** The description typed here, saved by someone else, and the page reloaded by a vote: the notice is under the editor. */
async function openNotice(page, issue, other, saved = OTHER) {
  await open(page, issue);
  const description = field(page, 'description');
  await type(description, TYPED);
  await otherSaves(other, issue, { description: saved });
  await act(page, issue, () => vote(page));
  await description.notice.waitFor({ timeout: TIMEOUT });
  return description;
}

/** axe-core on the page as it is now, with the rules and the allow-list of axe.mjs. */
async function axe(page, how) {
  const result = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
  const found = result.violations.filter((v) => ['serious', 'critical'].includes(v.impact)
    && !allowed.some((a) => a.rule === v.id && (!a.screens || a.screens.includes('issue-detail'))));
  return verdict(how, found.map((v) => `${v.impact} ${v.id} (${v.nodes.slice(0, 3).map((n) => n.target.join(' ')).join(' | ')})`),
    'no serious or critical violation');
}

// The side panel --------------------------------------------------------------------------------------------------

/** Where the panel and its first row are now, in pixels of the window, and whether the panel scrolls by itself. */
const layout = (page) => page.evaluate(() => {
  const box = (node) => {
    const { top, bottom, left, height } = node.getBoundingClientRect();
    return { top, bottom, left, height };
  };
  const panel = document.querySelector('[data-node-id="issue-side"]');
  const style = getComputedStyle(panel);
  return {
    panel: box(panel), head: box(document.querySelector('[data-node-id="issue-head"]')),
    title: box(document.querySelector('[data-node-id="issue-title-form"]')),
    window: { width: innerWidth, height: innerHeight }, pageWidth: document.documentElement.scrollWidth,
    position: style.position, scrollTop: panel.scrollTop, tabindex: panel.getAttribute('tabindex'),
    scrolls: panel.scrollHeight > panel.clientHeight + 1 && style.overflowY !== 'visible',
  };
});

const node = (page, id) => page.locator(`[data-node-id="${id}"]`).first();

/** What is drawn at the centre of an element is the element itself: it is in the window, not covered and not cut. */
const seen = (locator) => locator.evaluate((element) => {
  const { left, top, width, height } = element.getBoundingClientRect();
  const hit = document.elementFromPoint(left + width / 2, top + height / 2);
  return !!hit && element.contains(hit);
});

const statusButton = (page) => node(page, 'issue-status').locator('button').first();

/** Scrolls the page, whatever element scrolls it, until the end of Activity is in the window. */
async function toTheEnd(page) {
  await node(page, 'issue-activity').evaluate((element) => element.scrollIntoView({ block: 'end' }));
  await page.waitForTimeout(400);
}

async function scrollPanel(page, top) {
  await node(page, 'issue-side').evaluate((element, to) => element.scrollTo(0, to), top);
  await page.waitForTimeout(300);
}

/** A page longer than the window: a long description and some comments. */
async function lengthen(issue, api) {
  const { version } = (await api('GET', `/api/issues/${issue}`)).json;
  const description = Array.from({ length: 30 }, (_, i) => `Paragraph ${i + 1} of a long description.`).join('\n\n');
  const saved = await api('PATCH', `/api/issues/${issue}`, { description, version });
  if (saved.status !== 200) {
    throw new Error(`the long description answered ${saved.status} ${saved.text}`);
  }
  for (let i = 1; i <= 6; i += 1) {
    const comment = await api('POST', `/api/issues/${issue}/comments`, { body: `Comment ${i}` });
    if (comment.status !== 201) {
      throw new Error(`the comment answered ${comment.status} ${comment.text}`);
    }
  }
}

/** A scenario of the side panel, on a long page in a window of the size given. */
const panel = (name, viewport, run) => ({
  name,
  group: 'panel',
  viewport,
  async run(page, issue, tools) {
    await lengthen(issue, tools.api);
    await open(page, issue);
    return run(page, issue, tools);
  },
});

const px = Math.round;

// The names of statuses and transitions ---------------------------------------------------------------------------

/** A call of the API that prepares a scenario: its answer, or an error when it is not a success. */
async function must(api, method, path, body) {
  const answer = await api(method, path, body);
  if (answer.status < 200 || answer.status > 299) {
    throw new Error(`${method} ${path} answered ${answer.status} ${answer.text}`);
  }
  return answer.json;
}

let projects = 0;

/**
 * A project of its own, whose workflow has one more status, in_review, with the name given or none, and a transition
 * that leads to it from every status. Gives its key, the id of its workflow and the path of the workflow in the API.
 */
async function reviewProject(api, name = 'In review') {
  projects += 1;
  const key = `N${Date.now().toString(36).toUpperCase().slice(-7)}${projects.toString(36).toUpperCase()}`;
  await must(api, 'POST', '/api/projects', { key, name: `Names ${key}` });
  const workflow = (await must(api, 'GET', `/api/projects/${key}/workflows`))[0].id;
  const path = `/api/projects/${key}/workflows/${workflow}`;
  await must(api, 'POST', `${path}/statuses`, { code: 'in_review', category: 'in_progress', ...(name ? { name } : {}) });
  await must(api, 'POST', `${path}/transitions`, { code: 'review', to: 'in_review' });
  return { key, workflow, path };
}

/** The cells of the row of a code, in a table of the workflow editor; null when there is none. */
async function cells(page, table, code) {
  const rows = await node(page, table).locator('tbody tr').evaluateAll((all) =>
    all.map((row) => [...row.querySelectorAll('td')].map((cell) => cell.innerText.trim())));
  return rows.find((row) => row.includes(code)) ?? null;
}

/** The row of a code in a table of the workflow editor has these texts, in this order: null, or what it has. */
async function rowIs(page, table, code, expected) {
  let row;
  for (let i = 0; i < 25; i += 1) {
    row = await cells(page, table, code);
    if (row && row.join('|').includes(expected.join('|'))) {
      return null;
    }
    await page.waitForTimeout(200);
  }
  return `the row of ${code} is ${JSON.stringify(row)}, not ${JSON.stringify(expected)}`;
}

/** Opens «Edit» on the row of a code and gives the window. */
async function editRow(page, table, code) {
  const row = node(page, table).locator('tbody tr').filter({ has: page.getByRole('cell', { name: code, exact: true }) });
  await row.getByRole('button', { name: texts['common.edit'] }).click({ timeout: TIMEOUT });
  return page.getByRole('dialog');
}

const input = (dialog, name) => dialog.locator(`[data-lc-input$="-${name}"] input`).first();

/** Sends the window with its button, checks the answer and gives the body that the page sent. */
async function submit(page, dialog, button, method, path, status) {
  await still(page, WINDOW);
  const answer = exchange(page, method, path);
  await dialog.getByRole('button', { name: texts[button], exact: true }).click({ timeout: TIMEOUT });
  const response = await answer;
  if (response.status() !== status) {
    throw new Error(`${method} ${path} answered ${response.status()}, not ${status}`);
  }
  if (status < 300) {
    await dialog.waitFor({ state: 'hidden', timeout: TIMEOUT });
  }
  return response.request().postDataJSON();
}

/** The text of the interface for a built-in status or transition. */
const builtIn = (kind, code) => texts[`values.${kind}.${code}`];

/** Changes a transition of the workflow, at its version now. */
async function changeTransition(api, path, code, change) {
  const { version } = (await must(api, 'GET', `${path}/statuses`))[0];
  await must(api, 'PUT', `${path}/transitions/${code}`, { ...change, version });
}

/** An issue of the project, open on the page. */
async function openNew(page, api, key) {
  const issue = await must(api, 'POST', `/api/projects/${key}/issues`, { summary: 'An issue with a status', type: 'task' });
  await open(page, issue.key, key);
  return issue.key;
}

/** The status button reads this text: null, or what it reads. */
async function buttonIs(page, expected) {
  let text;
  for (let i = 0; i < 25; i += 1) {
    text = (await statusButton(page).innerText()).trim();
    if (text === expected) {
      return null;
    }
    await page.waitForTimeout(200);
  }
  return `the status button reads ${JSON.stringify(text)}, not ${JSON.stringify(expected)}`;
}

/** Opens the menu of the status button: its transitions, each as «text [badge]» or «[badge]», without «View workflow». */
async function statusMenu(page) {
  await menuGone(page);
  await statusButton(page).click({ timeout: TIMEOUT });
  await page.getByRole('menuitem', { name: texts['issues.view_workflow'] }).waitFor({ timeout: TIMEOUT });
  await statusMenuOpen(page);
  return page.getByRole('menuitem').evaluateAll((all) => all.filter((item) => item.querySelector('nz-tag')).map((item) => {
    const badge = item.querySelector('nz-tag').textContent.trim();
    const text = item.textContent.trim();
    return `${text.slice(0, text.length - badge.length).trim()} [${badge}]`.trim();
  }));
}

/** Opens «View workflow» from the menu, already open, and shows the names of the transitions on the graph. */
async function workflowWindow(page) {
  await page.getByRole('menuitem', { name: texts['issues.view_workflow'] }).click({ timeout: TIMEOUT });
  const dialog = page.getByRole('dialog');
  const names = dialog.getByRole('button', { name: NOTICE.edges });
  await names.waitFor({ timeout: TIMEOUT });
  await still(page, WINDOW);
  const before = await dialog.locator('svg .edge-label').count();
  await names.click({ timeout: TIMEOUT });
  await dialog.locator('svg .edge-label').first().waitFor({ timeout: TIMEOUT });
  // The whole text is in the title of each; what is drawn is that text, or its start with «…» when it is long
  const read = (selector) => dialog.locator(selector).evaluateAll((all) => all.map((one) => {
    const title = one.querySelector('title').textContent.trim();
    const bare = (text) => text.replace(/\s/g, '');
    const drawn = bare([...one.querySelectorAll('tspan')].map((line) => line.textContent).join('')
      || [...one.childNodes].filter((child) => child.nodeType === Node.TEXT_NODE).map((child) => child.textContent).join(''));
    const whole = drawn.endsWith('…') ? drawn.length > 1 && bare(title).startsWith(drawn.slice(0, -1)) : drawn === bare(title);
    return whole ? title : `${title}, drawn as ${drawn}`;
  }).sort());
  return {
    dialog,
    before,
    current: (await node(dialog, 'workflow-current').innerText()).trim(),
    reachable: (await node(dialog, 'workflow-reachable').innerText()).trim(),
    nodes: await read('svg .node'),
    edges: await read('svg .edge-label'),
  };
}

/** What was read is what was expected: nothing, or the difference. */
const same = (what, now, expected) => JSON.stringify(now) === JSON.stringify(expected) ? []
  : [`${what}: ${JSON.stringify(now)}, not ${JSON.stringify(expected)}`];

/** The badges in the column of the status of a table, by the key of the issue: the text and the colours of each. */
const badges = (page, table) => node(page, table).evaluate((element, status) => {
  const at = [...element.querySelectorAll('thead th')].findIndex((th) => th.innerText.trim() === status);
  return Object.fromEntries([...element.querySelectorAll('tbody tr')].flatMap((row) => {
    const key = row.innerText.match(/\bN[0-9A-Z]+-\d+\b/)?.[0];
    const tag = row.querySelectorAll('td')[at]?.querySelector('nz-tag');
    const style = tag && getComputedStyle(tag);
    return key ? [[key, { text: tag?.textContent.trim() ?? null, colour: style && `${style.color} on ${style.backgroundColor}` }]] : [];
  }).sort(([a], [b]) => a.localeCompare(b, 'en', { numeric: true })));
}, texts['issues.status']);

/** The table has these issues with these texts, and gives a named status the colour of «In progress», not of «To do». */
async function badgesAre(page, table, expected) {
  await node(page, table).locator('tbody nz-tag').first().waitFor({ timeout: TIMEOUT });
  let now;
  let read;
  for (let i = 0; i < 25; i += 1) {
    now = await badges(page, table);
    read = Object.fromEntries(Object.entries(now).map(([key, { text }]) => [key, text]));
    if (JSON.stringify(read) === JSON.stringify(expected)) {
      break;
    }
    await page.waitForTimeout(200);
  }
  const colours = (text) => [...new Set(Object.values(now).filter((badge) => badge.text === text).map((badge) => badge.colour))];
  const [named, started, waiting] = ['In review', builtIn('status', 'in_progress'), builtIn('status', 'todo')].map(colours);
  return [...same(table, read, expected),
    ...same(`${table}: the colour of the named status`, named, started),
    ...(JSON.stringify(started) === JSON.stringify(waiting) ? [`${table}: «In progress» has the colour of «To do», ${waiting}`] : [])];
}

/**
 * The lines of a feed about a change of status, or of the field given, newest first, each as «from → to», when they are as
 * expected or at the end.
 */
async function statusChanges(page, feed, expected, field = 'values.issue_field.status') {
  const [start, middle, end] = NOTICE.changed.replace('{field}', texts[field]).split(/\{from\}|\{to\}/);
  await node(page, feed).locator('.line').first().waitFor({ timeout: TIMEOUT });
  let lines;
  for (let i = 0; i < 25; i += 1) {
    lines = (await node(page, feed).locator('.line').allTextContents()).map((text) => text.trim())
      .filter((text) => text.startsWith(start)).map((text) => text.slice(start.length, text.length - end.length).split(middle).join(' → '));
    if (JSON.stringify(lines) === JSON.stringify(expected)) {
      break;
    }
    await page.waitForTimeout(200);
  }
  return same(feed, lines, expected);
}

/** Waits until a query of the search finds as many issues as said: the index is written after the answers. */
async function indexed(page, api, query, expected) {
  for (let i = 0; i < 50; i += 1) {
    if ((await must(api, 'POST', '/api/search', { query })).total === expected) {
      return;
    }
    await page.waitForTimeout(200);
  }
  throw new Error(`the search does not find ${expected} issues with ${query}`);
}

/** The columns of the board, each as «header [keys of its cards]», when they are as expected, or as they are at the end. */
async function boardColumns(page, expected) {
  let columns;
  for (let i = 0; i < 25; i += 1) {
    columns = await node(page, 'board-kanban').locator('section.column').evaluateAll((all) => all.map((column) =>
      `${column.querySelector('h3 .name').textContent.trim()} [${[...column.querySelectorAll('.card .description')]
        .map((key) => key.textContent.trim()).join(', ')}]`));
    if (JSON.stringify(columns) === JSON.stringify(expected)) {
      break;
    }
    await page.waitForTimeout(200);
  }
  return columns;
}

// Archived issues ---------------------------------------------------------------------------------------------------

/** A text of the interface with its parameters. */
const say = (key, params = {}) => texts[key].replace(/\{(\w+)\}/g, (all, name) => params[name] ?? all);

/** A project of its own, where the user of the browser is the admin; gives its key. */
async function archiveProject(api) {
  projects += 1;
  const key = `A${Date.now().toString(36).toUpperCase().slice(-7)}${projects.toString(36).toUpperCase()}`;
  await must(api, 'POST', '/api/projects', { key, name: `Archive ${key}` });
  return key;
}

/** A new issue of the project, a task unless said otherwise; gives its key. */
const add = async (api, key, summary, more) =>
  (await must(api, 'POST', `/api/projects/${key}/issues`, { summary, type: 'task', ...more })).key;

const issueNow = (api, issue) => must(api, 'GET', `/api/issues/${issue}`);

/** «archive» or «restore», at the version of the issue now. */
const command = async (api, issue, name) =>
  must(api, 'POST', `/api/issues/${issue}/${name}`, { version: (await issueNow(api, issue)).version });

const transit = async (api, issue, transition) =>
  must(api, 'POST', `/api/issues/${issue}/transitions`, { transition, version: (await issueNow(api, issue)).version });

/** Opens the «…» of the issue (the rows of its links have «More actions» too) and gives its items. */
async function headerMenu(page) {
  await menuGone(page);
  await node(page, 'issue-more').locator('button').click({ timeout: TIMEOUT });
  await still(page, MENU);
  return (await page.locator(MENU).getByRole('menuitem').allInnerTexts()).map((text) => text.trim());
}

async function closeMenu(page) {
  await page.keyboard.press('Escape');
  await menuGone(page);
}

/** Chooses an item of the «…» of the issue that asks before it acts: the question, its window still open. */
async function question(page, item) {
  await headerMenu(page);
  await page.locator(MENU).getByRole('menuitem', { name: item, exact: true }).click({ timeout: TIMEOUT });
  const asking = page.locator('.ant-modal-confirm');
  await asking.waitFor({ timeout: TIMEOUT });
  await still(page, WINDOW);
  return { asking, text: (await asking.locator('.ant-modal-confirm-content').innerText()).trim() };
}

/** Cancels the question, or confirms it. */
async function reply(asking, yes) {
  await asking.locator('.ant-modal-confirm-btns button').nth(yes ? 1 : 0).click({ timeout: TIMEOUT });
  await asking.waitFor({ state: 'detached', timeout: TIMEOUT });
}

/** The page of an archived issue, once its notice is drawn: the text of the notice. */
async function noticeText(page) {
  const text = node(page, 'issue-archived-text').locator('.ant-alert-message');
  await text.waitFor({ timeout: TIMEOUT });
  return (await text.innerText()).trim();
}

/** The notice expected: who archived the issue, the day, and what follows. */
async function expectedNotice(page, api, issue, who, then) {
  const { archivedAt } = await issueNow(api, issue);
  const when = await page.evaluate((at) => new Intl.DateTimeFormat(navigator.language, { dateStyle: 'short' }).format(new Date(at)),
    archivedAt);
  return `${say('issues.archived_by', { who, when })} ${then}`;
}

const restoreButton = (page) => node(page, 'btn-restore').locator('button');

/** The notice of an archived issue as drawn: its node stays on the page of an active one, with nothing in it. */
const drawnNotice = (page) => node(page, 'issue-archived').locator('.ant-alert');

/** Everything the page reads again after an archive or a restore, also a refused one: its paths under the issue. */
const READ_AGAIN = ['', '/activity', '/attachments', '/children', '/links', '/plan', '/transitions', '/watchers', '/workflow',
  '/worklogs'];

/** The paths under the issue, of those above, that are read from now on. */
function readAgain(page, issue) {
  const paths = new Set();
  const under = `/api/issues/${issue}`;
  page.on('request', (request) => {
    const { pathname } = new URL(request.url());
    const path = pathname.slice(under.length);
    if (request.method() === 'GET' && pathname.startsWith(under) && READ_AGAIN.includes(path)) {
      paths.add(path);
    }
  });
  return async () => {
    for (let i = 0; i < 25 && paths.size < READ_AGAIN.length; i += 1) {
      await page.waitForTimeout(200);
    }
    return [...paths].sort();
  };
}

/** What an archived issue has not, and an active one has. */
const writable = async (page) => ({
  'the box for a comment': await node(page, 'comment-thread').locator('textarea, [contenteditable="true"]').count() > 0,
  'the «+» menu': await node(page, 'issue-add').locator('button').count() > 0,
  'fields that open': await page.locator('main .view.editable').count() > 0,
});

/** The keys of the project in the rows of a table or in the cards of a board, once {@code present} is among them. */
async function keysIn(page, what, key, present) {
  await node(page, what).getByText(present, { exact: true }).first().waitFor({ timeout: TIMEOUT });
  await page.waitForLoadState('networkidle');
  const found = (await node(page, what).innerText()).match(new RegExp(`\\b${key}-\\d+\\b`, 'g'));
  return [...new Set(found)].sort();
}

/** «Archived issues» in the «…» of the bar of the project, from its list: the search that it opens. */
async function archivedIssues(page, key) {
  await page.goto(`${front}/projects/issue-list?key=${key}`);
  await page.waitForLoadState('networkidle');
  await page.getByRole('button', { name: texts['project.more'] }).first().click({ timeout: TIMEOUT });
  await still(page, MENU);
  const items = (await page.locator(MENU).getByRole('menuitem').allInnerTexts()).map((text) => text.trim());
  await page.locator(MENU).getByRole('menuitem', { name: texts['project.archived'], exact: true }).click({ timeout: TIMEOUT });
  await page.waitForURL(/\/projects\/search\?/, { timeout: TIMEOUT });
  await page.waitForLoadState('networkidle');
  return { items, query: await node(page, 'search-query').locator('input, textarea').first().inputValue() };
}

/** The lines of the history of the archive, under History on the page and in the recent activity of the Summary. */
async function archiveHistory(page, api, key, issue, when, changes) {
  for (let i = 0; i < 50; i += 1) {
    const rows = await must(api, 'GET', `/api/projects/${key}/activity`);
    if (rows.filter((row) => row.field === 'archived').length === changes.length) {
      break;
    }
    await page.waitForTimeout(200);
  }
  await open(page, issue, key);
  const chip = node(page, 'comment-thread').getByRole('button', { name: NOTICE.history, exact: true });
  await chip.click({ timeout: TIMEOUT });
  const problems = (await statusChanges(page, 'comment-thread', changes, 'values.issue_field.archived'))
    .map((text) => `History, ${when}: ${text}`);
  if (await chip.getAttribute('aria-pressed') !== 'true') {
    problems.push(`${when}: History is not the choice of the activity`);
  }
  await page.goto(`${front}/projects/project-summary?key=${key}`);
  await page.waitForLoadState('networkidle');
  problems.push(...(await statusChanges(page, 'activity-feed', changes, 'values.issue_field.archived'))
    .map((text) => `the Summary, ${when}: ${text}`));
  return problems;
}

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

  {
    name: 'draft-custom',
    group: 'drafts',
    async run(page, issue) {
      await open(page, issue);
      const customer = field(page, 'custom.customer');
      const summary = field(page, 'summary');
      await type(customer, 'Initech');
      await type(summary, 'A summary saved meanwhile');
      await act(page, issue, () => summary.save.click({ timeout: TIMEOUT }));
      return kept('Initech', await shown(customer), 'the summary saved while the customer is typed');
    },
  },
  {
    name: 'draft-points',
    group: 'drafts',
    async run(page, issue, { api }) {
      const sprint = await api('POST', `/api/projects/${project}/sprints`, { name: 'Sprint one' });
      if (sprint.status !== 201) {
        throw new Error(`creating a sprint answered ${sprint.status} ${sprint.text}`);
      }
      await open(page, issue);
      const points = field(page, 'points');
      await type(points, '5');
      const reloaded = exchange(page, 'GET', `/api/issues/${issue}/plan`);
      await field(page, 'sprintId').view.click({ timeout: TIMEOUT });
      await page.locator('.ant-select-item-option, [role="option"]').filter({ hasText: 'Sprint one' }).first().click({ timeout: TIMEOUT });
      await reloaded;
      await page.waitForTimeout(600);
      const plan = (await api('GET', `/api/issues/${issue}/plan`)).json;
      const now = await shown(points);
      return verdict('a sprint picked while the points are typed', [
        ...(plan.sprint === 'Sprint one' ? [] : [`the plan saved is ${JSON.stringify(plan)}`]),
        ...(plan.points == null ? [] : [`the points were saved too: ${plan.points}`]),
        ...(now === '5' ? [] : [`the points typed are now ${quote(now)}`]),
      ], 'the sprint is saved, the points typed are still in the editor');
    },
  },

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

  {
    name: 'switch-pick',
    group: 'switch',
    async run(page, issue) {
      await open(page, issue);
      const customer = field(page, 'custom.customer');
      await type(customer, 'Initech');
      const bodies = sent(page, 'PATCH', `/api/issues/${issue}`);
      await act(page, issue, () => pickPriority(page));
      const now = await shown(customer);
      const extra = bodies.flatMap((body) => Object.keys(body)).filter((key) => key !== 'priority' && key !== 'version');
      return verdict('a priority picked in the form of a customer typed', [
        ...(bodies.length === 1 && !extra.length ? [] : [`the page sent ${JSON.stringify(bodies)}`]),
        ...(now === 'Initech' ? [] : [`the customer typed is now ${quote(now)}`]),
      ], 'only the priority is sent, the customer typed is still in the editor');
    },
  },
  {
    name: 'switch-save-one',
    group: 'switch',
    async run(page, issue, { api }) {
      await open(page, issue);
      const customer = field(page, 'custom.customer');
      const region = field(page, 'custom.region');
      await type(customer, 'Initech');
      await type(region, 'Apac');
      const bodies = sent(page, 'PATCH', `/api/issues/${issue}`);
      await act(page, issue, () => region.save.click({ timeout: TIMEOUT }));
      const now = await shown(customer);
      const { custom } = (await api('GET', `/api/issues/${issue}`)).json;
      return verdict('✓ on the region while the customer is typed', [
        ...(bodies.length === 1 && JSON.stringify(bodies[0].custom) === '{"region":"Apac"}' ? []
          : [`the page sent ${JSON.stringify(bodies)}`]),
        ...(custom.region === 'Apac' && custom.customer === 'Acme' ? [] : [`saved now: ${JSON.stringify(custom)}`]),
        ...(now === 'Initech' ? [] : [`the customer typed is now ${quote(now)}`]),
      ], 'only the region is sent and saved, the customer stays open with its text');
    },
  },

  // Where the loss came from before the drafts of Quadrava 0.43.0: the reload of the issue, and nothing else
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
      return { ok: during === TYPED && after === TYPED, text };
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
      const toast = await page.getByText(CHANGED).first()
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

  // Someone else saves while a text is typed here
  {
    name: 'conflict-other',
    group: 'conflict',
    async run(page, issue, { api, other }) {
      await open(page, issue);
      const summary = field(page, 'summary');
      await type(summary, 'A summary typed here');
      await otherSaves(other, issue, { priority: 'high' });
      await act(page, issue, () => vote(page));
      const notices = await summary.notice.count();
      await act(page, issue, () => summary.save.click({ timeout: TIMEOUT }));
      const now = (await api('GET', `/api/issues/${issue}`)).json;
      return verdict('someone else changed another field', [
        ...(notices ? ['a notice is shown under the summary'] : []),
        ...(now.summary === 'A summary typed here' && now.priority === 'high' ? []
          : [`saved now: ${JSON.stringify({ summary: now.summary, priority: now.priority })}`]),
      ], 'no notice, the save goes through, both changes are saved');
    },
  },
  // The same user in another tab of the same session
  {
    name: 'conflict-tabs',
    group: 'conflict',
    async run(page, issue, { api }) {
      const tab = await page.context().newPage();
      try {
        await open(page, issue);
        const description = field(page, 'description');
        await type(description, TYPED);
        await open(tab, issue);
        const there = field(tab, 'description');
        const empty = await shown(there);
        await type(there, OTHER);
        await act(tab, issue, () => there.save.click({ timeout: TIMEOUT }));
        const text = await shown(description);
        await act(page, issue, () => vote(page));
        await description.notice.waitFor({ timeout: TIMEOUT });
        const now = (await api('GET', `/api/issues/${issue}`)).json.description;
        const after = await shown(description);
        return verdict('the same issue in two tabs', [
          ...(empty === null ? [] : [`the other tab opened with ${quote(empty)} in the editor`]),
          ...(text === TYPED && after === TYPED ? [] : [`the text typed is now ${quote(text)}, then ${quote(after)}`]),
          ...(now === OTHER ? [] : [`saved now: ${JSON.stringify(now)}`]),
        ], 'each tab keeps its own text, and the first one shows what the other saved');
      } finally {
        await tab.close();
      }
    },
  },
  // An automation rule changes the field being typed, because someone else changed another one
  {
    name: 'conflict-rule',
    group: 'conflict',
    async run(page, issue, { api, other }) {
      const rule = await must(api, 'POST', `/api/projects/${project}/rules`, { name: `Rule ${issue}`, enabled: true,
        trigger: 'issue.changed', fields: ['priority'], condition: `issue.key == "${issue}"`, actions: 'set custom.customer By a rule' });
      try {
        await open(page, issue);
        const customer = field(page, 'custom.customer');
        await type(customer, 'Initech');
        await otherSaves(other, issue, { priority: 'highest' });
        let now;
        for (let i = 0; i < 50 && now !== 'By a rule'; i += 1) {
          now = (await must(api, 'GET', `/api/issues/${issue}`)).custom.customer;
          await page.waitForTimeout(200);
        }
        if (now !== 'By a rule') {
          throw new Error(`the rule did not run: the customer is ${JSON.stringify(now)}`);
        }
        await act(page, issue, () => vote(page));
        await customer.notice.waitFor({ timeout: TIMEOUT });
        const notice = await customer.notice.innerText();
        const text = await shown(customer);
        return verdict('an automation rule changed the field being typed', [
          ...(notice.includes('By a rule') ? [] : [`the notice reads ${JSON.stringify(notice)}`]),
          ...(text === 'Initech' ? [] : [`the text typed is now ${quote(text)}`]),
        ], 'the text stays, the notice shows the value of the rule');
      } finally {
        await api('DELETE', `/api/projects/${project}/rules/${rule.id}`);
      }
    },
  },
  // The session ends with a text not saved: the text cannot be kept, as the guide says, and nothing else is saved
  {
    name: 'conflict-session',
    group: 'conflict',
    viewport: { width: 1280, height: 800, scale: 1 },
    async run(page, issue, { api }) {
      await open(page, issue);
      const description = field(page, 'description');
      await type(description, TYPED);
      await page.context().clearCookies();
      await description.save.click({ timeout: TIMEOUT });
      await page.locator('#kc-login').waitFor({ timeout: TIMEOUT });
      const now = (await must(api, 'GET', `/api/issues/${issue}`)).description;
      return verdict('the session ended before the save', now === SAVED ? [] : [`saved now: ${JSON.stringify(now)}`],
        'the login page opens, the description is the one saved before');
    },
  },
  {
    name: 'conflict-refused',
    group: 'conflict',
    async run(page, issue, { api, other }) {
      await open(page, issue);
      const summary = field(page, 'summary');
      await type(summary, 'A summary typed here');
      await otherSaves(other, issue, { priority: 'high' });
      const bodies = sent(page, 'PATCH', `/api/issues/${issue}`);
      const refused = exchange(page, 'PATCH', `/api/issues/${issue}`);
      const reloaded = exchange(page, 'GET', `/api/issues/${issue}`);
      await summary.save.click({ timeout: TIMEOUT });
      const status = (await refused).status();
      const message = await page.getByText(CHANGED).first().waitFor({ timeout: 5000 }).then(() => true, () => false);
      const read = await reloaded.then(() => true, () => false);
      await page.waitForTimeout(1500);
      const text = await shown(summary);
      const problems = [
        ...(status === 412 ? [] : [`the save answered ${status}, not 412`]),
        ...(message ? [] : ['the message is not shown']),
        ...(read ? [] : ['the issue is not read again']),
        ...(bodies.length === 1 ? [] : [`the page sent ${bodies.length} saves`]),
        ...(text === 'A summary typed here' ? [] : [`the summary typed is now ${quote(text)}`]),
        ...(await summary.notice.count() ? ['a notice is shown under the summary'] : []),
      ];
      if (!problems.length) {
        await act(page, issue, () => summary.save.click({ timeout: TIMEOUT }));
        const now = (await api('GET', `/api/issues/${issue}`)).json;
        if (now.summary !== 'A summary typed here' || now.priority !== 'high') {
          problems.push(`saved now: ${JSON.stringify({ summary: now.summary, priority: now.priority })}`);
        }
      }
      return verdict('a save refused with 412', problems,
        'the message is shown, the text stays, nothing is saved again by itself, a second ✓ saves and both changes stay');
    },
  },
  {
    name: 'conflict-notice',
    group: 'conflict',
    async run(page, issue, { api, other }) {
      const description = await openNotice(page, issue, other);
      const bodies = sent(page, 'PATCH', `/api/issues/${issue}`);
      const notice = await description.notice.innerText();
      const enabled = await description.save.isEnabled();
      await description.save.click({ force: true });
      await description.editor.press('Control+Enter');
      await page.waitForTimeout(1000);
      const now = (await api('GET', `/api/issues/${issue}`)).json;
      const text = await shown(description);
      return verdict('someone else changed the field being typed', [
        ...(notice.includes(OTHER) ? [] : [`the notice reads ${JSON.stringify(notice)}`]),
        ...(enabled ? ['the save button is enabled'] : []),
        ...(bodies.length ? [`the page sent ${JSON.stringify(bodies)}`] : []),
        ...(now.description === OTHER ? [] : [`saved now: ${JSON.stringify(now.description)}`]),
        ...(text === TYPED ? [] : [`the text typed is now ${quote(text)}`]),
      ], 'the notice shows the value saved now, and neither the button nor Ctrl+Enter saves');
    },
  },
  {
    name: 'conflict-mine',
    group: 'conflict',
    async run(page, issue, { api, other }) {
      const description = await openNotice(page, issue, other);
      await description.notice.getByRole('button', { name: NOTICE.keep }).click({ timeout: TIMEOUT });
      await description.notice.waitFor({ state: 'detached', timeout: TIMEOUT });
      const before = (await api('GET', `/api/issues/${issue}`)).json.description;
      const text = await shown(description);
      await act(page, issue, () => description.save.click({ timeout: TIMEOUT }));
      const after = (await api('GET', `/api/issues/${issue}`)).json.description;
      return verdict('«Keep mine»', [
        ...(text === TYPED ? [] : [`the text typed is now ${quote(text)}`]),
        ...(before === OTHER ? [] : [`saved before the save: ${JSON.stringify(before)}`]),
        ...(after === TYPED ? [] : [`saved after the save: ${JSON.stringify(after)}`]),
      ], 'the text stays and can then be saved, not before');
    },
  },
  {
    name: 'conflict-theirs',
    group: 'conflict',
    async run(page, issue, { api, other }) {
      const description = await openNotice(page, issue, other);
      const bodies = sent(page, 'PATCH', `/api/issues/${issue}`);
      await description.notice.getByRole('button', { name: NOTICE.use }).click({ timeout: TIMEOUT });
      await description.view.waitFor({ timeout: TIMEOUT });
      const view = await description.view.innerText();
      const now = (await api('GET', `/api/issues/${issue}`)).json.description;
      return verdict('«Use theirs»', [
        ...(view.includes(OTHER) ? [] : [`the page shows ${JSON.stringify(view)}`]),
        ...(bodies.length ? [`the page sent ${JSON.stringify(bodies)}`] : []),
        ...(now === OTHER ? [] : [`saved now: ${JSON.stringify(now)}`]),
      ], 'the editor closes on the value of the other user, nothing is sent');
    },
  },
  {
    name: 'conflict-cancel',
    group: 'conflict',
    async run(page, issue, { other }) {
      const description = await openNotice(page, issue, other);
      await description.cancel.click({ timeout: TIMEOUT });
      await description.view.waitFor({ timeout: TIMEOUT });
      const view = await description.view.innerText();
      return verdict('Cancel with the notice open', view.includes(OTHER) ? [] : [`the page shows ${JSON.stringify(view)}`],
        'the page shows the value saved by the other user');
    },
  },
  {
    name: 'conflict-points',
    group: 'conflict',
    async run(page, issue, { api, other }) {
      await open(page, issue);
      const points = field(page, 'points');
      await type(points, '5');
      const { version } = (await other('GET', `/api/issues/${issue}/plan`)).json;
      const saved = await other('PUT', `/api/issues/${issue}/plan`, { points: 9, version });
      if (saved.status !== 200) {
        throw new Error(`the points of the other user answered ${saved.status} ${saved.text}`);
      }
      const refused = exchange(page, 'PUT', `/api/issues/${issue}/plan`);
      await points.save.click({ timeout: TIMEOUT });
      const status = (await refused).status();
      const notice = await points.notice.waitFor({ timeout: 5000 }).then(() => points.notice.innerText(), () => null);
      const text = await shown(points);
      const problems = [
        ...(status === 412 ? [] : [`the save answered ${status}, not 412`]),
        ...(notice?.includes('9') ? [] : [`the notice reads ${JSON.stringify(notice)}`]),
        ...(text === '5' ? [] : [`the points typed are now ${quote(text)}`]),
      ];
      if (!problems.length) {
        await points.notice.getByRole('button', { name: NOTICE.keep }).click({ timeout: TIMEOUT });
        const put = exchange(page, 'PUT', `/api/issues/${issue}/plan`);
        await points.save.click({ timeout: TIMEOUT });
        const again = (await put).status();
        const now = (await api('GET', `/api/issues/${issue}/plan`)).json.points;
        if (again !== 200 || now !== 5) {
          problems.push(`after «Keep mine» the save answered ${again}, the points are ${now}`);
        }
      }
      return verdict('story points changed by someone else', problems,
        'refused with 412, the notice shows 9, after «Keep mine» the 5 is saved');
    },
  },
  {
    name: 'conflict-markup',
    group: 'conflict',
    async run(page, issue, { other }) {
      const markup = 'Saved <img src="x-none" onerror="window.__ran = true"> with markup';
      const description = await openNotice(page, issue, other, markup);
      const notice = await description.notice.innerText();
      const images = await page.locator('main img[src*="x-none"]').count();
      const ran = await page.evaluate(() => window.__ran === true);
      return verdict('markup in the value of someone else', [
        ...(notice.includes('with markup') ? [] : [`the notice reads ${JSON.stringify(notice)}`]),
        ...(images ? ['the page has the image of the value'] : []),
        ...(ran ? ['the handler of the image ran'] : []),
      ], 'the notice shows the value, without the image, and nothing runs');
    },
  },

  // axe.mjs sees the page at rest: here with editors and with the notice open
  {
    name: 'axe-editor',
    group: 'axe',
    async run(page, issue) {
      await open(page, issue);
      await type(field(page, 'description'), TYPED);
      await type(field(page, 'custom.customer'), 'Initech');
      return axe(page, 'two editors open');
    },
  },
  {
    name: 'axe-notice',
    group: 'axe',
    async run(page, issue, { other }) {
      await openNotice(page, issue, other);
      return axe(page, 'the notice open');
    },
  },

  // The side panel stays in view (JIRA-05): where things are for the user after a scroll, not only the styles
  panel('panel-sticky', { width: 1280, height: 800 }, async (page) => {
    await toTheEnd(page);
    const now = await layout(page);
    return verdict('scrolled to the end of Activity', [
      ...(now.title.bottom < 0 ? [] : ['the page did not scroll']),
      ...(now.panel.top >= 0 && now.panel.top <= 100 ? [] : [`the panel starts at ${px(now.panel.top)}`]),
      ...(now.panel.bottom <= now.window.height + 1 ? [] : [`the panel ends at ${px(now.panel.bottom)}, below the window`]),
      ...(await seen(statusButton(page)) ? [] : ['the status button cannot be seen']),
    ], `the panel starts at ${px(now.panel.top)} and the status button is in view`);
  }),
  panel('panel-head', { width: 1280, height: 400 }, async (page) => {
    await toTheEnd(page);
    const before = await layout(page);
    await scrollPanel(page, 100000);
    const now = await layout(page);
    const last = await node(page, 'issue-time').evaluate((element) => element.getBoundingClientRect().bottom);
    return verdict('a window shorter than the panel', [
      ...(now.scrolls && now.scrollTop > 50 ? [] : ['the panel does not scroll']),
      // It moves by the padding of the section at most, then it stays at the top of the panel
      ...(now.head.top >= now.panel.top - 1 && now.head.top <= before.head.top + 1 ? [] : [`the first row moved from ${px(before.head.top)} to ${px(now.head.top)}`]),
      ...(last <= now.window.height + 1 ? [] : [`Time tracking ends at ${px(last)}, below the window`]),
      ...(await seen(statusButton(page)) ? [] : ['the status button cannot be seen']),
    ], 'the panel scrolls to the end of Time tracking, its first row stays at the top');
  }),
  panel('panel-keyboard', { width: 1280, height: 400 }, async (page) => {
    await toTheEnd(page);
    await statusButton(page).focus();
    const problems = [];
    let steps = 0;
    // Forward to the last control of the panel, then back: upwards the fixed row could cover the focused element
    for (const key of ['Tab', 'Shift+Tab']) {
      for (let i = 0; i < 80; i += 1) {
        await page.keyboard.press(key);
        await page.waitForTimeout(60);
        const at = await page.evaluate(() => {
          const active = document.activeElement;
          const side = document.querySelector('[data-node-id="issue-side"]');
          if (!active || !side.contains(active) || active === side) {
            return null;
          }
          const head = document.querySelector('[data-node-id="issue-head"]');
          const { top, bottom } = active.getBoundingClientRect();
          return { top, bottom, inHead: head.contains(active), under: head.getBoundingClientRect().bottom, window: innerHeight,
            what: active.getAttribute('aria-label') || active.textContent.trim().slice(0, 30) || active.id };
        });
        if (!at) {
          break;
        }
        steps += 1;
        if (at.top < 0 || at.top > at.window - 8 || (!at.inHead && at.top < at.under - 1)) {
          problems.push(`${key}: «${at.what}» goes from ${px(at.top)} to ${px(at.bottom)}, the row ends at ${px(at.under)}, the window at ${at.window}`);
        }
      }
      if (key === 'Tab') {
        await page.keyboard.press('Shift+Tab');
      }
    }
    if (steps < 20) {
      problems.push(`only ${steps} elements took the focus`);
    }
    return verdict('Tab and Shift+Tab through the panel', problems.slice(0, 4),
      `${steps} steps, the focused element always in the window and not under the first row`);
  }),
  panel('panel-phone', { width: 320, height: 640 }, async (page) => {
    const start = await layout(page);
    await toTheEnd(page);
    const now = await layout(page);
    return verdict('a phone', [
      ...(start.position === 'sticky' ? ['the panel is sticky'] : []),
      ...(start.scrolls || start.tabindex !== null ? ['the panel has a scroll of its own'] : []),
      ...(Math.abs(start.panel.top - now.panel.top) > 100 ? [] : ['the panel does not move with the page']),
      ...(start.panel.left < 60 ? [] : ['the page is not one column']),
    ], 'one column, the panel moves with the page and has no scroll of its own');
  }),
  panel('panel-zoom', { width: 640, height: 400, scale: 2 }, async (page) => {
    const problems = [];
    for (const id of ['issue-status', 'issue-form', 'plan-form', 'time-form']) {
      await node(page, id).evaluate((element) => element.scrollIntoView({ block: 'center' }));
      await page.waitForTimeout(150);
      const inView = await node(page, id).evaluate((element) => {
        const { top, bottom } = element.getBoundingClientRect();
        return bottom > 0 && top < innerHeight;
      });
      if (!inView) {
        problems.push(`${id} cannot be brought into view`);
      }
    }
    const now = await layout(page);
    if (now.pageWidth > now.window.width + 1) {
      problems.push(`the page is ${now.pageWidth} wide in a window of ${now.window.width}`);
    }
    return verdict('200% of 1280 x 800', problems, 'every section can be brought into view, no horizontal scroll');
  }),
  panel('panel-print', { width: 1280, height: 400 }, async (page) => {
    await page.emulateMedia({ media: 'print' });
    await page.waitForTimeout(300);
    const paper = await node(page, 'issue-side').evaluate((element) => {
      const { position, maxHeight, overflowY } = getComputedStyle(element);
      return { position, maxHeight, overflowY };
    });
    return verdict('on paper', paper.position !== 'sticky' && paper.maxHeight === 'none' && paper.overflowY === 'visible' ? []
      : [`the panel is ${JSON.stringify(paper)}`], 'the panel is as tall as its content');
  }),
  panel('panel-reload', { width: 1280, height: 400 }, async (page, issue) => {
    await toTheEnd(page);
    await scrollPanel(page, 200);
    const before = await layout(page);
    // With the mouse, where the button is: a click of Playwright first scrolls the panel to the place of the fixed row
    const button = await page.getByRole('button', { name: new RegExp(texts['issues.votes']) }).boundingBox();
    await act(page, issue, () => page.mouse.click(button.x + button.width / 2, button.y + button.height / 2));
    const now = await layout(page);
    return verdict('a vote with the panel scrolled', [
      ...(before.scrollTop > 100 ? [] : [`the panel was scrolled by ${px(before.scrollTop)} only`]),
      ...(Math.abs(now.scrollTop - before.scrollTop) < 5 ? [] : [`its scroll went from ${px(before.scrollTop)} to ${px(now.scrollTop)}`]),
      ...(Math.abs(now.panel.top - before.panel.top) < 5 ? [] : [`it went from ${px(before.panel.top)} to ${px(now.panel.top)}`]),
    ], 'the panel stays in view, where it was scrolled');
  }),
  panel('panel-menu', { width: 1280, height: 400 }, async (page) => {
    await toTheEnd(page);
    await statusButton(page).click({ timeout: TIMEOUT });
    const item = page.getByRole('menuitem').first();
    await item.waitFor({ timeout: TIMEOUT });
    await statusMenuOpen(page);
    const menu = await seen(item);
    await page.keyboard.press('Escape');
    await menuGone(page);
    await field(page, 'priority').view.click({ timeout: TIMEOUT });
    const option = page.locator('.ant-select-item-option').first();
    await option.waitFor({ timeout: TIMEOUT });
    await still(page, LIST);
    return verdict('the status menu and the list of the priorities', [
      ...(menu ? [] : ['the status menu is covered or cut']),
      ...(await seen(option) ? [] : ['the list of the priorities is covered or cut']),
    ], 'both can be seen');
  }),
  panel('panel-axe', { width: 1280, height: 400 }, async (page) => {
    await type(field(page, 'custom.customer'), 'Initech');
    // The rules on regions that scroll say something only when the panel really scrolls
    const { scrolls, tabindex } = await layout(page);
    const named = await page.getByRole('region', { name: NOTICE.panel }).count();
    if (!scrolls || tabindex !== '0' || !named) {
      return { ok: false, text: `the panel scrolls: ${scrolls}, tabindex ${tabindex}, regions with its name: ${named}` };
    }
    return axe(page, 'an editor open in a panel that scrolls');
  }),
  panel('panel-axe-notice', { width: 1280, height: 400 }, async (page, issue, { other }) => {
    const customer = field(page, 'custom.customer');
    await type(customer, 'Initech');
    await otherSaves(other, issue, { custom: { customer: 'Umbrella' } });
    await act(page, issue, () => vote(page));
    await customer.notice.waitFor({ timeout: TIMEOUT });
    return axe(page, 'the notice open in a panel that scrolls');
  }),

  // A project of someone else: its settings and its workflow say who sees them, and show nothing that failed (#124)
  {
    name: 'members-only',
    group: 'members',
    async run(page, _, { api, other }) {
      const key = `M${Date.now().toString(36).toUpperCase().slice(-7)}`;
      await must(api, 'POST', '/api/projects', { key, name: `Members ${key}` });
      await must(api, 'POST', `/api/projects/${key}/members`, { username: 'anna.bianchi', role: 'admin' });
      await must(other, 'DELETE', `/api/projects/${key}/members/${args.user}`);
      const workflow = (await must(other, 'GET', `/api/projects/${key}/workflows`))[0].id;
      const problems = [];
      const tabs = async (expected, how) => {
        const all = await page.getByRole('tab').allInnerTexts();
        for (const tab of ['agile.boards', 'projects.workflows', 'projects.fields', 'projects.layouts', 'projects.security_levels']) {
          if (all.some((one) => one.trim() === texts[tab]) !== expected) {
            problems.push(`${how}: the tab ${texts[tab]} is ${expected ? 'missing' : 'there'}`);
          }
        }
      };
      const says = async (text) => {
        await page.getByText(text).first().waitFor({ timeout: TIMEOUT });
        const failed = await page.locator('main .ant-alert-error').allInnerTexts();
        if (failed.length) {
          problems.push(`the page shows ${JSON.stringify(failed)}`);
        }
      };
      await page.goto(`${front}/projects/project-detail?key=${key}`);
      await page.waitForLoadState('networkidle');
      await says(texts['projects.members_only']);
      await tabs(false, 'not a member');
      await page.goto(`${front}/projects/workflow-detail?key=${key}&workflow=${workflow}`);
      await page.waitForLoadState('networkidle');
      await says(texts['projects.members_only_workflow']);
      if (await node(page, 'status-table').locator('table').count()) {
        problems.push('the table of the statuses is there');
      }
      // A member sees them, without the text
      await page.goto(`${front}/projects/project-detail?key=${project}`);
      await page.waitForLoadState('networkidle');
      await page.getByRole('tab', { name: texts['agile.boards'], exact: true }).waitFor({ timeout: TIMEOUT });
      await tabs(true, 'a member');
      if (await page.getByText(texts['projects.members_only']).count()) {
        problems.push('a member reads that they are not one');
      }
      return verdict('a project seen by who is not a member', problems,
        'the settings and the workflow say that only the members see them, a member has every tab');
    },
  },

  // The names in the workflow editor (JIRA-03): what the page sends, what the tables show, what the issue shows
  {
    name: 'names-editor',
    group: 'names',
    async run(page, _, { api }) {
      const { key, workflow, path } = await reviewProject(api);
      const { version } = (await must(api, 'GET', `${path}/statuses`))[0];
      await must(api, 'PUT', `${path}/statuses/in_progress`, { name: 'Under way', version });
      await page.goto(`${front}/projects/workflow-detail?key=${key}&workflow=${workflow}`);
      await page.waitForLoadState('networkidle');
      const problems = [];
      const see = async (...row) => problems.push(...[await rowIs(page, ...row)].filter(Boolean));
      const status = (code) => texts[`values.status.${code}`];

      // A cleared name is sent as an empty text: left out or null it would change nothing (ADR-38, point 6)
      await see('status-table', 'in_progress', ['Under way', 'in_progress']);
      let dialog = await editRow(page, 'status-table', 'in_progress');
      await input(dialog, 'name').fill('');
      const cleared = await submit(page, dialog, 'common.save', 'PUT', `${path}/statuses/in_progress`, 200);
      if (cleared.name !== '') {
        return { ok: false, text: `a cleared name is not sent as an empty text: the page sent ${JSON.stringify(cleared)}` };
      }
      await see('status-table', 'in_progress', [status('in_progress'), 'in_progress']);

      // A new status and a new transition, with their names
      await page.getByRole('button', { name: texts['projects.add_status'] }).click({ timeout: TIMEOUT });
      await input(dialog, 'name').fill('In testing');
      await input(dialog, 'code').fill('in_test');
      await submit(page, dialog, 'projects.add', 'POST', `${path}/statuses`, 201);
      await see('status-table', 'in_test', ['In testing', 'in_test']);
      await page.getByRole('button', { name: texts['projects.add_transition'] }).click({ timeout: TIMEOUT });
      await input(dialog, 'name').fill('Send to testing');
      await input(dialog, 'code').fill('test');
      await dialog.locator('[data-lc-input$="-to"] nz-select').click({ timeout: TIMEOUT });
      await page.locator('.ant-select-item-option[title="In testing"]').click({ timeout: TIMEOUT });
      const added = await submit(page, dialog, 'projects.add', 'POST', `${path}/transitions`, 201);
      if (added.to !== 'in_test') {
        problems.push(`the new transition leads to ${JSON.stringify(added.to)}, not to the code`);
      }
      await see('workflow-table', 'test', ['Send to testing', 'test', '', 'In testing']);

      // The version of the workflow moved on: the statuses and the form have it too, without a reload (#110)
      dialog = await editRow(page, 'status-table', 'in_test');
      await submit(page, dialog, 'common.save', 'PUT', `${path}/statuses/in_test`, 200);
      const form = exchange(page, 'PUT', path);
      const read = exchange(page, 'GET', `${path}/transitions`);
      await page.locator('main').getByRole('button', { name: texts['common.save'], exact: true }).click({ timeout: TIMEOUT });
      const savedForm = (await form).status();
      if (savedForm !== 200) {
        problems.push(`the form of the workflow answered ${savedForm}`);
      }
      await read;
      await page.waitForLoadState('networkidle');

      // The name of a transition is cleared in the same way
      dialog = await editRow(page, 'workflow-table', 'test');
      await input(dialog, 'name').fill('');
      const unnamed = await submit(page, dialog, 'common.save', 'PUT', `${path}/transitions/test`, 200);
      if (unnamed.name !== '') {
        problems.push(`the cleared name of a transition is sent as ${JSON.stringify(unnamed.name)}`);
      }
      await see('workflow-table', 'test', ['test', 'test', '', 'In testing']);

      // A name that another status shows is refused, in words
      dialog = await editRow(page, 'status-table', 'done');
      await input(dialog, 'name').fill('in TESTING');
      await submit(page, dialog, 'common.save', 'PUT', `${path}/statuses/done`, 409);
      await page.getByText(texts['projects.status_name_taken']).first().waitFor({ timeout: TIMEOUT });
      await page.keyboard.press('Escape');
      await dialog.waitFor({ state: 'hidden', timeout: TIMEOUT });

      // Opened and saved as it is, a built-in status keeps its translation and gets no name
      dialog = await editRow(page, 'status-table', 'todo');
      const before = await input(dialog, 'name').inputValue();
      await submit(page, dialog, 'common.save', 'PUT', `${path}/statuses/todo`, 200);
      await see('status-table', 'todo', [status('todo'), 'todo']);
      const { name } = (await must(api, 'GET', `${path}/statuses`)).find((s) => s.code === 'todo');
      if (before !== '' || name !== null) {
        problems.push(`To do opened with the name ${JSON.stringify(before)} and has now ${JSON.stringify(name)}`);
      }

      // The status button of an issue shows the name given in the editor
      const issue = await must(api, 'POST', `/api/projects/${key}/issues`, { summary: 'A named status', type: 'task' });
      await must(api, 'POST', `/api/issues/${issue.key}/transitions`, { transition: 'test', version: issue.version });
      await open(page, issue.key, key);
      const button = (await statusButton(page).innerText()).trim();
      if (button !== 'In testing') {
        problems.push(`the status button reads ${JSON.stringify(button)}`);
      }
      return verdict('names in the workflow editor', problems,
        `given, refused, kept and read on the issue; the cleared name was sent as ${JSON.stringify(cleared)}`);
    },
  },

  // The names on the issue page: the menu of the status button, the workflow window and its graph
  {
    name: 'names-button',
    group: 'names',
    async run(page, _, { api }) {
      const { key, path } = await reviewProject(api);
      await changeTransition(api, path, 'review', { name: 'Ask for review', to: 'in_review' });
      const issue = await openNew(page, api, key);
      const problems = [await buttonIs(page, builtIn('status', 'todo'))];
      const bodies = sent(page, 'POST', `/api/issues/${issue}/transitions`);
      problems.push(...same('the menu', await statusMenu(page),
        [`[${builtIn('status', 'in_progress')}]`, 'Ask for review [In review]']));
      await act(page, issue, () => page.getByRole('menuitem', { name: 'Ask for review' }).click({ timeout: TIMEOUT }));
      problems.push(await buttonIs(page, 'In review'), ...same('the transition sent', bodies.map((b) => b.transition), ['review']));
      return verdict('a named status and a named transition', problems.filter(Boolean),
        'the menu and the button show the names, the page sent the code');
    },
  },
  {
    name: 'names-plain',
    group: 'names',
    async run(page, _, { api }) {
      const { key, path } = await reviewProject(api, null);
      await must(api, 'POST', `${path}/statuses`, { code: 'qa', category: 'in_progress' });
      await must(api, 'POST', `${path}/transitions`, { code: 'check', from: 'todo', to: 'qa' });
      await changeTransition(api, path, 'review', { from: 'qa', to: 'in_review' });
      const issue = await openNew(page, api, key);
      const problems = [await buttonIs(page, builtIn('status', 'todo'))];
      // The status alone, as before the names: no text of the transition beside it
      problems.push(...same('the menu', await statusMenu(page), [`[${builtIn('status', 'in_progress')}]`, '[qa]']));
      await act(page, issue, () => page.getByRole('menuitem', { name: 'qa' }).click({ timeout: TIMEOUT }));
      problems.push(await buttonIs(page, 'qa'), ...same('the menu from qa', await statusMenu(page), ['[in_review]']));
      return verdict('a project without names', problems.filter(Boolean),
        'the built-in statuses are translated, the others show their code, no item has more than its badge');
    },
  },
  {
    name: 'names-window',
    group: 'names',
    async run(page, _, { api }) {
      const { key, path } = await reviewProject(api);
      // Two transitions from To do to one status; nothing leaves In review
      await must(api, 'POST', `${path}/transitions`, { code: 'take', name: 'Take over', from: 'todo', to: 'in_progress' });
      await changeTransition(api, path, 'review', { name: 'Ask for review', from: 'todo', to: 'in_review' });
      const issue = await openNew(page, api, key);
      const [todo, inProgress, done] = ['todo', 'in_progress', 'done'].map((code) => builtIn('status', code));
      const nodes = [todo, inProgress, done, 'In review'].sort();
      const edges = [...['start', 'finish', 'reopen'].map((code) => builtIn('transition', code)), 'Take over', 'Ask for review'].sort();
      const current = (status) => texts['issues.current_status'].replace('{status}', status);
      await statusMenu(page);
      let view = await workflowWindow(page);
      const problems = [
        ...same('the current status', view.current, current(todo)),
        ...same('the reachable statuses', view.reachable, texts['issues.can_be_moved_to'].replace('{statuses}', `${inProgress}, In review`)),
        ...same('the nodes', view.nodes, nodes),
        ...same('the names on the edges before the button', view.before, 0),
        ...same('the edges', view.edges, edges),
        ...(await view.dialog.innerText()).split(/\s+/).filter((word) => /_/.test(word)).map((word) => `a code on screen: ${word}`),
      ];
      await must(api, 'POST', `/api/issues/${issue}/transitions`, { transition: 'review', version: 0 });
      await open(page, issue, key);
      problems.push(...same('the menu with nothing to reach', await statusMenu(page), []));
      view = await workflowWindow(page);
      problems.push(...same('the current status', view.current, current('In review')),
        ...same('nothing to reach', view.reachable, texts['issues.cannot_be_moved']));
      return verdict('the workflow window', problems,
        'each reachable status once, or that there is none; the graph reads the names, on its edges once asked');
    },
  },
  {
    name: 'names-markup',
    group: 'names',
    async run(page, _, { api }) {
      const status = '<img src=x onerror="window.ran=1">';
      const transition = '**Approve** [now](https://example.org) <b>it</b>';
      const { key, workflow, path } = await reviewProject(api, status);
      await changeTransition(api, path, 'review', { name: transition, from: 'todo', to: 'in_review' });
      const issue = await openNew(page, api, key);
      const problems = [];
      const harmless = async (where) => {
        await page.waitForTimeout(300);
        const drawn = await page.evaluate(() => [
          ...(window.ran === undefined ? [] : ['the script ran']),
          ...(document.querySelector('img[src="x"]') ? ['an image'] : []),
          ...(document.querySelector('a[href*="example.org"]') ? ['a link'] : []),
          ...([...document.querySelectorAll('strong, b')].some((e) => /^(Approve|it)$/.test(e.textContent.trim())) ? ['bold text'] : []),
        ]);
        problems.push(...drawn.map((what) => `${where}: ${what} made from a name`));
      };
      problems.push(...same('the menu', await statusMenu(page), [`[${builtIn('status', 'in_progress')}]`, `${transition} [${status}]`]));
      await harmless('the menu');
      let view = await workflowWindow(page);
      problems.push(...same('the reachable statuses', view.reachable,
        texts['issues.can_be_moved_to'].replace('{statuses}', `${builtIn('status', 'in_progress')}, ${status}`)),
      ...(view.nodes.includes(status) ? [] : [`the nodes are ${JSON.stringify(view.nodes)}`]),
      ...(view.edges.includes(transition) ? [] : [`the edges are ${JSON.stringify(view.edges)}`]));
      await harmless('the window');
      await must(api, 'POST', `/api/issues/${issue}/transitions`, { transition: 'review', version: 0 });
      await open(page, issue, key);
      problems.push(await buttonIs(page, status));
      await harmless('the button');
      await statusMenu(page);
      view = await workflowWindow(page);
      problems.push(...same('the current status', view.current, texts['issues.current_status'].replace('{status}', status)));
      await harmless('the window of a status with markup');
      await page.keyboard.press('Escape');
      await view.dialog.waitFor({ state: 'hidden', timeout: TIMEOUT });
      problems.push(...await statusChanges(page, 'comment-thread', [`${builtIn('status', 'todo')} → ${status}`]));
      await harmless('the history');
      await indexed(page, api, `project = ${key} AND status = in_review`, 1);
      await page.goto(`${front}/projects/issue-list?key=${key}`);
      await page.waitForLoadState('networkidle');
      await node(page, 'issue-results').locator('tbody nz-tag').first().waitFor({ timeout: TIMEOUT });
      problems.push(...same('the issue list', (await badges(page, 'issue-results'))[issue]?.text, status));
      await harmless('the issue list');
      await page.goto(`${front}/projects/workflow-detail?key=${key}&workflow=${workflow}`);
      await page.waitForLoadState('networkidle');
      problems.push(await rowIs(page, 'status-table', 'in_review', [status, 'in_review']),
        await rowIs(page, 'workflow-table', 'review', [transition, 'review', builtIn('status', 'todo'), status]));
      await harmless('the editor');
      return verdict('names with HTML and Markdown', problems.filter(Boolean), 'shown as written on the issue, in its history, in the list and in the editor, nothing ran');
    },
  },
  // The names out of the issue page: the columns of a board, and the statuses of another project in «Move»
  {
    name: 'names-board',
    group: 'names',
    async run(page, _, { api }) {
      const { key } = await reviewProject(api);
      const [board] = await must(api, 'GET', `/api/projects/${key}/boards`);
      const issue = await must(api, 'POST', `/api/projects/${key}/issues`, { summary: 'A card', type: 'task' });
      const [todo, inProgress, done] = ['todo', 'in_progress', 'done'].map((code) => builtIn('status', code));
      await page.goto(`${front}/projects/board?board=${board.id}&key=${key}`);
      await page.waitForLoadState('networkidle');
      let expected = [`${todo} [${issue.key}]`, `${inProgress} []`, `${done} []`, 'In review []'];
      const problems = same('the columns', await boardColumns(page, expected), expected);
      const path = `/api/boards/${board.id}/cards/${issue.key}/move`;
      const answer = exchange(page, 'POST', path);
      const columns = node(page, 'board-kanban').locator('section.column');
      await columns.nth(0).locator('.card').dragTo(columns.nth(3), { timeout: TIMEOUT });
      const response = await answer;
      if (response.status() !== 200) {
        throw new Error(`POST ${path} answered ${response.status()}`);
      }
      expected = [`${todo} []`, `${inProgress} []`, `${done} []`, `In review [${issue.key}]`];
      problems.push(...same('the column sent', response.request().postDataJSON().column, '3'),
        ...same('the columns after the drop', await boardColumns(page, expected), expected),
        ...same('the status of the issue', (await must(api, 'GET', `/api/issues/${issue.key}`)).status, 'in_review'));
      return verdict('a board without columns of its own', problems,
        'a column has the name of its status, and a card dropped there takes the status');
    },
  },
  {
    name: 'names-move',
    group: 'names',
    async run(page, _, { api }) {
      // The same code has a name here and another in the target: the dialog has those of the target
      const { key } = await reviewProject(api);
      const target = await reviewProject(api, 'Waiting for an answer');
      const issue = await openNew(page, api, key);
      await must(api, 'POST', `/api/issues/${issue}/transitions`, { transition: 'review', version: 0 });
      await open(page, issue, key);
      await moreActions(page, texts['issues.move_project']);
      const dialog = page.getByRole('dialog');
      const choose = async (name, search) => {
        await dialog.locator(`[data-lc-input$="-${name}"] nz-select`).click({ timeout: TIMEOUT });
        if (search) {
          await page.keyboard.type(search);
        }
      };
      const options = page.locator('.ant-select-item-option');
      await choose('project', target.key);
      await options.filter({ hasText: target.key }).click({ timeout: TIMEOUT });
      await choose('status');
      await options.filter({ hasText: 'Waiting for an answer' }).waitFor({ timeout: TIMEOUT });
      const offered = await options.evaluateAll((all) => all.map((option) => option.textContent.trim()));
      const problems = same('the statuses', offered,
        ['Waiting for an answer', ...['todo', 'in_progress', 'done'].map((code) => builtIn('status', code))]);
      await options.filter({ hasText: 'Waiting for an answer' }).click({ timeout: TIMEOUT });
      const bodies = sent(page, 'POST', `/api/issues/${issue}/move`);
      await dialog.getByRole('button', { name: texts['issues.move_project'], exact: true }).click({ timeout: TIMEOUT });
      await page.waitForURL(new RegExp(`issue=${target.key}-1`), { timeout: TIMEOUT });
      problems.push(...same('the status sent', bodies.map((body) => body.status), ['in_review', 'in_review']),
        await buttonIs(page, 'Waiting for an answer'));
      return verdict('«Move» to another project', problems.filter(Boolean),
        'the statuses have the names of that project, the same one comes first, and the page sends its code');
    },
  },
  // The search: a status by the suggestion with its name, which writes the code, and by the name in quotes
  {
    name: 'names-search',
    group: 'names',
    async run(page, _, { api }) {
      // A code that no other scenario uses: the suggestions have the statuses of every project of the user
      const { key, path } = await reviewProject(api);
      await must(api, 'POST', `${path}/statuses`, { code: 'sign_off', name: 'Waiting for approval', category: 'in_progress' });
      await must(api, 'POST', `${path}/transitions`, { code: 'approve', to: 'sign_off' });
      const create = (summary) => must(api, 'POST', `/api/projects/${key}/issues`, { summary, type: 'task' });
      const issue = await create('To approve');
      await create('Another one');
      await must(api, 'POST', `/api/issues/${issue.key}/transitions`, { transition: 'approve', version: issue.version });
      const byCode = `project = ${key} AND status = sign_off`;
      await indexed(page, api, byCode, 1);
      await page.goto(`${front}/projects/search`);
      await page.waitForLoadState('networkidle');
      const query = node(page, 'search-query').locator('input').first();
      /** Runs what sends the query and gives the keys in the results. */
      const found = async (text, send) => {
        const answer = page.waitForResponse((r) => new URL(r.url()).pathname === '/api/search'
          && r.request().postDataJSON()?.query?.trim() === text, { timeout: TIMEOUT });
        answer.catch(() => {});
        await send();
        await answer;
        let keys;
        for (let i = 0; i < 25; i += 1) {
          keys = (await node(page, 'search-results').innerText()).match(new RegExp(`${key}-\\d+`, 'g')) ?? [];
          if (JSON.stringify(keys) === JSON.stringify([issue.key])) {
            break;
          }
          await page.waitForTimeout(200);
        }
        return keys;
      };
      await query.fill(`project = ${key} AND status = `);
      const option = page.getByRole('option').filter({ hasText: 'Waiting for approval' });
      await option.waitFor({ timeout: TIMEOUT });
      const problems = same('the suggestion', (await option.innerText()).trim().split(/\s*\n\s*|\s+(?=sign_off$)/),
        ['Waiting for approval', 'sign_off']);
      problems.push(...same('found by the suggestion', await found(byCode, () => option.click({ timeout: TIMEOUT })), [issue.key]),
        ...same('the query written', (await query.inputValue()).trim(), byCode));
      const byName = `project = ${key} AND status = "waiting for APPROVAL"`;
      await page.goto(`${front}/projects/search`);
      await page.waitForLoadState('networkidle');
      problems.push(...same('found by the name', await found(byName, async () => {
        await query.fill(byName);
        await query.press('Enter');
      }), [issue.key]));
      return verdict('a search for a named status', problems,
        'the suggestion shows the name and writes the code; the name in quotes finds the same issue');
    },
  },
  // The Summary of a project: the donut of the statuses, and the status of each issue in the recent activity
  {
    name: 'names-summary',
    group: 'names',
    async run(page, _, { api }) {
      const { key } = await reviewProject(api);
      const create = (summary) => must(api, 'POST', `/api/projects/${key}/issues`, { summary, type: 'task' });
      const move = (issue, transition) =>
        must(api, 'POST', `/api/issues/${issue.key}/transitions`, { transition, version: issue.version });
      const [reviewed, waiting, started] = [await create('To review'), await create('To do'), await create('To start')];
      await move(reviewed, 'review');
      await move(started, 'start');
      // The reports and the history are written after the answers: three creations and two changes
      for (let i = 0; i < 50; i += 1) {
        const statuses = await must(api, 'GET', `/api/projects/${key}/reports/breakdown?by=status`);
        const rows = await must(api, 'GET', `/api/projects/${key}/activity`);
        if (statuses.length === 3 && rows.length === 5) {
          break;
        }
        await page.waitForTimeout(200);
      }
      const [todo, inProgress] = ['todo', 'in_progress'].map((code) => builtIn('status', code));
      await page.goto(`${front}/projects/project-summary?key=${key}`);
      await page.waitForLoadState('networkidle');
      const chart = node(page, 'chart-status');
      const items = node(page, 'activity-feed').locator('article .item');
      await chart.locator('.legend li').first().waitFor({ timeout: TIMEOUT });
      await items.first().waitFor({ timeout: TIMEOUT });
      const read = (locator) => locator.evaluateAll((all) => all.map((one) => one.textContent.trim()));
      const statuses = [todo, inProgress, 'In review'];
      const problems = [
        ...same('the legend of the donut', await read(chart.locator('.legend li')), statuses),
        ...same('its table for screen readers', await read(chart.locator('tbody th')), statuses),
        ...same('its slices', (await read(chart.locator('path title'))).map((text) => text.split(':')[0]), statuses),
        ...same('the recent activity', await items.evaluateAll((all) => all.map((item) =>
          `${item.querySelector('a').textContent.trim().split(' ')[0]} [${item.querySelector('nz-tag').textContent.trim()}]`)),
        [`${started.key} [${inProgress}]`, `${reviewed.key} [In review]`, `${started.key} [${inProgress}]`,
          `${waiting.key} [${todo}]`, `${reviewed.key} [In review]`]),
      ];
      // Quadrava 0.45.0, Q81: the colour of the category
      const colours = async (text) => [...new Set(await items.locator('nz-tag').filter({ hasText: text })
        .evaluateAll((all) => all.map((one) => getComputedStyle(one).backgroundColor)))];
      const [named, begun, still] = [await colours('In review'), await colours(inProgress), await colours(todo)];
      problems.push(...same('the colour of the named status', named, begun),
        ...(JSON.stringify(begun) === JSON.stringify(still) ? [`«In progress» has the colour of «To do», ${still}`] : []));
      return verdict('the Summary of a project', problems,
        'the donut and the status of each issue in the recent activity read the names, in the colour of the category');
    },
  },
  // The tables: the name as the text, the category as the colour, the code for the filter
  {
    name: 'names-tables',
    group: 'names',
    async run(page, _, { api }) {
      const { key } = await reviewProject(api);
      const [todo, inProgress] = ['todo', 'in_progress'].map((code) => builtIn('status', code));
      // The key in the summary finds these issues among all those of the user, on the dashboard
      const expected = {};
      const create = async (transition, text, more) => {
        const issue = await must(api, 'POST', `/api/projects/${key}/issues`,
          { summary: `Of ${key}`, type: 'task', assignee: args.user, ...more });
        if (transition) {
          await must(api, 'POST', `/api/issues/${issue.key}/transitions`, { transition, version: issue.version });
        }
        expected[issue.key] = text;
        return issue.key;
      };
      const each = async (more) => [await create('review', 'In review', more), await create('start', inProgress, more),
        await create(null, todo, more)];
      const issue = await create('review', 'In review');
      const linked = await each();
      const subtasks = await each({ type: 'subtask', parent: issue });
      for (const other of linked) {
        await must(api, 'POST', `/api/issues/${issue}/links`, { relation: 'relates', issue: other });
      }
      const part = (keys) => Object.fromEntries(keys.map((one) => [one, expected[one]]));
      await indexed(page, api, `project = ${key} AND status = in_review`, 3);
      await indexed(page, api, `project = ${key} AND status = in_progress`, 2);

      await open(page, issue, key);
      const problems = [...await badgesAre(page, 'children-table', part(subtasks)), ...await badgesAre(page, 'link-table', part(linked))];
      await page.goto(`${front}/projects/search?q=${encodeURIComponent(`project = ${key}`)}`);
      await page.waitForLoadState('networkidle');
      problems.push(...await badgesAre(page, 'search-results', expected));
      await page.goto(`${front}/projects/backlog?key=${key}`);
      await page.waitForLoadState('networkidle');
      // Its rows are in groups, by sprint, closed at first
      await node(page, 'backlog-issues').locator('button.toggle[aria-expanded="false"]').first().click({ timeout: TIMEOUT });
      problems.push(...await badgesAre(page, 'backlog-issues', part([issue, ...linked])));
      // The actions of a row are in its menu (#126)
      const row = node(page, 'backlog-issues').locator('tbody tr').filter({ hasText: issue });
      await row.locator('button').last().click({ timeout: TIMEOUT });
      await still(page, MENU);
      const actions = (await page.locator(`${MENU} li`).allInnerTexts()).map((text) => text.trim());
      problems.push(...same('the menu of a row of the backlog', actions,
        ['agile.move_to_sprint', 'agile.to_top', 'agile.to_bottom', 'agile.set_epic'].map((one) => texts[one])));
      await page.keyboard.press('Escape');
      await page.goto(`${front}/projects/dashboard`);
      await page.waitForLoadState('networkidle');
      const filter = async (table, column) => {
        await node(page, table).getByRole('button', { name: NOTICE.filter.replace('{label}', texts[column]) }).click({ timeout: TIMEOUT });
        await still(page, MENU);
        return page.locator('.filter-panel');
      };
      await (await filter('my-issues', 'issues.summary')).locator('input').fill(key);
      problems.push(...await badgesAre(page, 'my-issues', expected));

      await page.goto(`${front}/projects/issue-list?key=${key}`);
      await page.waitForLoadState('networkidle');
      problems.push(...await badgesAre(page, 'issue-results', expected));
      // The choice reads the name of a loaded row; the page sends the code
      const choices = await filter('issue-results', 'issues.status');
      const bodies = sent(page, 'POST', '/api/search');
      await choices.getByText('In review', { exact: true }).click({ timeout: TIMEOUT });
      const reviewed = part([issue, linked[0], subtasks[0]]);
      let found;
      for (let i = 0; i < 25 && JSON.stringify(found) !== JSON.stringify(reviewed); i += 1) {
        await page.waitForTimeout(200);
        found = Object.fromEntries(Object.entries(await badges(page, 'issue-results')).map(([one, { text }]) => [one, text]));
      }
      problems.push(...same('found by the filter', found, reviewed),
        ...(JSON.stringify(bodies.at(-1)?.filters)?.includes('"in_review"') ? [] : [`the filter sent ${JSON.stringify(bodies.at(-1)?.filters)}`]));
      return verdict('the tables', problems,
        'the names in six tables, in the colour of «In progress»; the filter offers the name and sends the code');
    },
  },
  // The history: the names of «from» and «to», also when the status is gone
  {
    name: 'names-history',
    group: 'names',
    async run(page, _, { api }) {
      const { key, path } = await reviewProject(api);
      const issue = await openNew(page, api, key);
      await must(api, 'POST', `/api/issues/${issue}/transitions`, { transition: 'review', version: 0 });
      const [todo, inProgress] = ['todo', 'in_progress'].map((code) => builtIn('status', code));
      const problems = [];
      const see = async (when, ...changes) => {
        for (let i = 0; i < 50; i += 1) {
          if ((await must(api, 'GET', `/api/projects/${key}/activity`)).length === changes.length + 1) {
            break;
          }
          await page.waitForTimeout(200);
        }
        await open(page, issue, key);
        problems.push(...(await statusChanges(page, 'comment-thread', changes)).map((text) => `the issue, ${when}: ${text}`));
        await page.goto(`${front}/projects/project-summary?key=${key}`);
        await page.waitForLoadState('networkidle');
        problems.push(...(await statusChanges(page, 'activity-feed', changes)).map((text) => `the Summary, ${when}: ${text}`));
      };
      await see('after the change', `${todo} → In review`);
      const { version } = (await must(api, 'GET', `${path}/statuses`))[0];
      await must(api, 'POST', `${path}/statuses/in_review/remove`, { moveTo: 'in_progress', version });
      await see('without the status', `In review → ${inProgress}`, `${todo} → In review`);
      return verdict('the history', problems,
        'the changes read the names, on the issue and in the Summary, also after the status is removed');
    },
  },
  // Quadrava 0.44.0, Q77: a long name stays inside the button and the boxes, whole in the tooltip
  {
    name: 'names-long',
    group: 'names',
    async run(page, _, { api }) {
      const status = 'Waiting for the approval of the whole steering committee now';
      const transition = 'Ask the whole steering committee for its approval in writing';
      const { key, path } = await reviewProject(api, status);
      // Two transitions between the same statuses: their names were one over the other
      await must(api, 'POST', `${path}/transitions`, { code: 'take', name: 'Take over', from: 'todo', to: 'in_progress' });
      await changeTransition(api, path, 'review', { name: transition, from: 'in_progress', to: 'in_review' });
      const issue = await openNew(page, api, key);
      await must(api, 'POST', `/api/issues/${issue}/transitions`, { transition: 'start', version: 0 });
      await must(api, 'POST', `/api/issues/${issue}/transitions`, { transition: 'review', version: 1 });
      const linked = await must(api, 'POST', `/api/projects/${key}/issues`, { summary: 'Linked', type: 'task' });
      await must(api, 'POST', `/api/issues/${linked.key}/links`, { relation: 'relates', issue });
      // Quadrava 0.45.0, Q79: a badge no longer widens the table and pushes the actions of the row out of it
      await open(page, linked.key, key);
      const badge = node(page, 'link-table').locator('tbody nz-tag').first();
      await badge.waitFor({ timeout: TIMEOUT });
      const problems = await node(page, 'link-table').evaluate((table) => {
        const [outer, tag, action] = [table, table.querySelector('tbody nz-tag'), [...table.querySelectorAll('tbody button')].at(-1)]
          .map((one) => one.getBoundingClientRect());
        return [
          ...(tag.width <= 201 ? [] : [`the badge in the table is ${Math.round(tag.width)} px wide`]),
          ...(action.right <= outer.right + 1 ? [] : ['the action of the row is out of the table']),
        ];
      });
      await badge.hover({ timeout: TIMEOUT });
      await page.locator('.ant-tooltip-inner').filter({ hasText: status }).waitFor({ timeout: TIMEOUT });
      await open(page, issue, key);
      problems.push(await buttonIs(page, status));
      const button = statusButton(page);
      problems.push(...await button.evaluate((element) => {
        const [inside, outside] = [element, element.closest('[data-node-id="issue-side"]')].map((e) => e.getBoundingClientRect());
        const label = element.querySelector('.label');
        const arrow = [...element.children].at(-1).getBoundingClientRect();
        return [
          ...(inside.right > outside.right + 1 || inside.left < outside.left - 1 ? ['the button comes out of the panel'] : []),
          ...(label.scrollWidth > label.clientWidth ? [] : ['the name is not shortened on the button']),
          ...(arrow.width > 0 && arrow.right <= inside.right ? [] : ['the arrow comes out of the button']),
        ];
      }));
      await button.hover({ timeout: TIMEOUT });
      const tooltip = page.locator('.ant-tooltip-inner').filter({ hasText: status });
      await tooltip.waitFor({ timeout: TIMEOUT });
      await statusMenu(page);
      const view = await workflowWindow(page);
      problems.push(...(view.nodes.includes(status) ? [] : [`the nodes are ${JSON.stringify(view.nodes)}`]),
        ...(view.edges.includes(transition) ? [] : [`the edges are ${JSON.stringify(view.edges)}`]),
        ...await view.dialog.locator('svg:has(.node)').evaluate((svg) => {
          const box = (e) => e.getBoundingClientRect();
          const apart = (a, b) => a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top;
          const nodes = [...svg.querySelectorAll('.node')];
          const names = [...svg.querySelectorAll('.edge-label')];
          const name = (e) => e.querySelector('title').textContent;
          return [
            ...nodes.filter((one) => {
              const [rect, text] = [box(one.querySelector('rect')), box(one.querySelector('text'))];
              return text.left < rect.left || text.right > rect.right || text.top < rect.top || text.bottom > rect.bottom;
            }).map((one) => `«${name(one)}» comes out of its box`),
            ...names.flatMap((one, i) => names.slice(i + 1).filter((other) => !apart(box(one), box(other)))
              .map((other) => `«${name(one)}» and «${name(other)}» overlap`)),
            ...names.flatMap((one) => nodes.filter((other) => !apart(box(one), box(other.querySelector('rect'))))
              .map((other) => `the connection «${name(one)}» is written on the box «${name(other)}»`)),
          ];
        }));
      return verdict('a name of 60 characters', problems.filter(Boolean),
        'shortened inside the button and its box, whole in the tooltips; the names of the connections are apart from each other and from the boxes');
    },
  },
  // Quadrava 0.45.0, Q80: a graph wider than its box opens with the current status in view
  {
    name: 'names-wide',
    group: 'names',
    async run(page, _, { api }) {
      const { key, path } = await reviewProject(api);
      const issue = await openNew(page, api, key);
      await must(api, 'POST', `/api/issues/${issue}/transitions`, { transition: 'review', version: 0 });
      let from = 'in_review';
      for (let i = 1; i <= 7; i += 1) {
        const [{ version }] = await must(api, 'GET', `${path}/statuses`);
        await must(api, 'POST', `${path}/statuses`, { code: `step_${i}`, name: `Step number ${i}`, category: 'in_progress', version });
        await must(api, 'POST', `${path}/transitions`, { code: `go_${i}`, name: `Go ${i}`, from, to: `step_${i}` });
        await must(api, 'POST', `/api/issues/${issue}/transitions`, { transition: `go_${i}`, version: i });
        from = `step_${i}`;
      }
      await open(page, issue, key);
      await statusMenu(page);
      await page.getByRole('menuitem', { name: texts['issues.view_workflow'] }).click({ timeout: TIMEOUT });
      await still(page, WINDOW);
      const current = page.getByRole('dialog').locator('svg .node').filter({ hasText: 'number 7' });
      await current.waitFor({ timeout: TIMEOUT });
      await page.waitForTimeout(300);
      const problems = await current.evaluate((element) => {
        let box = element.closest('svg').parentElement;
        while (box && !['auto', 'scroll'].includes(getComputedStyle(box).overflowX)) {
          box = box.parentElement;
        }
        const [inside, outside] = [element, box].map((one) => one.getBoundingClientRect());
        return [
          ...(box.scrollWidth > box.clientWidth ? [] : ['the graph is not wider than its box: the scenario checks nothing']),
          ...(inside.left >= outside.left - 1 && inside.right <= outside.right + 1 ? [] : ['the current status is out of view']),
        ];
      });
      return verdict('a workflow wider than its window', problems, 'the graph opens with the current status in view');
    },
  },
  // Quadrava 0.44.0 and 0.45.0, Q78 and Q82: who types while a window opens keeps the focus, also from before its first
  // frame. The window is not waited for, on purpose
  {
    name: 'names-typing',
    group: 'names',
    async run(page, _, { api }) {
      const { key, workflow } = await reviewProject(api);
      await page.goto(`${front}/projects/workflow-detail?key=${key}&workflow=${workflow}`);
      await page.waitForLoadState('networkidle');
      const problems = [];
      for (let i = 1; i <= 3 && !problems.length; i += 1) {
        const dialog = await editRow(page, 'status-table', 'in_progress');
        const name = input(dialog, 'name');
        await name.waitFor({ state: 'attached', timeout: TIMEOUT });
        await name.focus({ timeout: TIMEOUT });
        // Longer than the opening, also when the page draws one frame a second
        await page.keyboard.type('One two three four', { delay: 100 });
        await page.waitForTimeout(300);
        if (await name.count() === 0) {
          problems.push(`time ${i}: the window closed while typing`);
        } else {
          problems.push(...same(`time ${i}: the text`, await name.inputValue(), 'One two three four'),
            ...(await name.evaluate((element) => element === document.activeElement) ? [] : [`time ${i}: the focus left the field`]));
          await page.keyboard.press('Escape');
          await dialog.waitFor({ state: 'hidden', timeout: TIMEOUT });
        }
      }
      return verdict('typing while a window opens', problems, 'three times the text is whole, the focus stays and the window is open');
    },
  },
  {
    name: 'names-axe',
    group: 'names',
    async run(page, _, { api }) {
      const { key, path } = await reviewProject(api);
      await changeTransition(api, path, 'review', { name: 'Ask for review', to: 'in_review' });
      await openNew(page, api, key);
      await statusMenu(page);
      const menu = await axe(page, 'the status menu open');
      await workflowWindow(page);
      await page.waitForTimeout(400);
      const view = await axe(page, 'the workflow window open');
      return { ok: menu.ok && view.ok, text: `${menu.text}; ${view.text}` };
    },
  },
  // Archiving (ADR-39): what the confirmation says before anything happens, one sentence for each thing
  {
    name: 'archive-confirm',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const story = await add(api, key, 'A story in the sprint', { type: 'story' });
      const done = await add(api, key, 'Done and alone');
      const epic = await add(api, key, 'An epic', { type: 'epic' });
      await add(api, key, 'Of the epic', { parent: epic });
      const other = await add(api, key, 'With a subtask');
      const subtask = await add(api, key, 'A subtask in a sprint', { type: 'subtask', parent: other });
      for (const label of ['seventh', 'eighth']) {
        await add(api, key, `The ${label}`);
      }
      // Numbers 9 and 10: in the order of the texts, not of the numbers, the tenth would come first
      const subtasks = [await add(api, key, 'First step', { type: 'subtask', parent: story }),
        await add(api, key, 'Second step', { type: 'subtask', parent: story })];
      const sprint = async (name, issue) => {
        const { id } = await must(api, 'POST', `/api/projects/${key}/sprints`, { name });
        await must(api, 'POST', `/api/projects/${key}/backlog/plan`, { issues: [issue], column: id });
        return id;
      };
      await must(api, 'POST', `/api/sprints/${await sprint('Sprint one', story)}/start`, {});
      await sprint('Sprint two', subtask);
      await transit(api, story, 'start');
      await transit(api, done, 'start');
      await transit(api, done, 'finish');
      const sentences = (issue, ...middle) => [say('issues.archive_confirm', { key: issue }), ...middle,
        say('issues.archive_read_only')].join(' ');
      const notDone = say('issues.archive_not_done');
      const expected = [
        ['a story in progress', story, sentences(story, notDone, say('issues.archive_subtasks', { keys: subtasks.join(', ') }),
          say('issues.archive_sprint', { sprint: 'Sprint one' }))],
        ['a done issue alone', done, sentences(done)],
        ['an epic', epic, sentences(epic, notDone, say('issues.archive_children'))],
        ['a subtask in a planned sprint', subtask, sentences(subtask, notDone, say('issues.archive_sprint', { sprint: 'Sprint two' }))],
      ];
      const problems = [];
      for (const [what, issue, text] of expected) {
        const writes = sent(page, 'POST', `/api/issues/${issue}/archive`);
        await open(page, issue, key);
        await page.waitForLoadState('networkidle');
        const asked = await question(page, texts['issues.archive']);
        problems.push(...same(what, asked.text, text));
        await reply(asked.asking, false);
        await page.waitForTimeout(600);
        if (writes.length || (await issueNow(api, issue)).archived) {
          problems.push(`${what}: cancelled, yet ${writes.length} writes were sent`);
        }
      }
      return verdict('the confirmation of an archive', problems,
        'a story, a done issue, an epic and a subtask say what goes with them; cancelled, nothing is written');
    },
  },
  {
    name: 'archive-notice',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const issue = await add(api, key, 'To archive and restore', { description: SAVED });
      await open(page, issue, key);
      await page.waitForLoadState('networkidle');
      const problems = same('before', await writable(page),
        { 'the box for a comment': true, 'the «+» menu': true, 'fields that open': true });

      const asked = await question(page, texts['issues.archive']);
      await reply(asked.asking, true);
      await page.getByText(say('issues.archived_toast', { key: issue })).first().waitFor({ timeout: TIMEOUT });
      const notice = await noticeText(page);
      await page.waitForLoadState('networkidle');
      problems.push(...same('the notice', notice,
        await expectedNotice(page, api, issue, args.user, say('issues.archived_read_only'))),
        ...same('archived', await writable(page),
          { 'the box for a comment': false, 'the «+» menu': false, 'fields that open': false }));
      const items = await headerMenu(page);
      await closeMenu(page);
      for (const [item, there] of [['issues.clone', true], ['issues.delete', true], ['issues.move_project', false],
        ['issues.archive', false]]) {
        if (items.includes(texts[item]) !== there) {
          problems.push(`archived, «${texts[item]}» is ${there ? 'missing' : 'there'}`);
        }
      }
      problems.push(...same('Share', await node(page, 'btn-share').locator('button').count(), 1));
      const archived = await issueNow(api, issue);
      problems.push(...same('in the API', [archived.archived, archived.archivedBy], [true, args.user]));

      const restored = exchange(page, 'POST', `/api/issues/${issue}/restore`);
      await restoreButton(page).click({ timeout: TIMEOUT });
      problems.push(...same('the answer of Restore', (await restored).status(), 200));
      await drawnNotice(page).waitFor({ state: 'detached', timeout: TIMEOUT });
      await page.getByText(say('issues.restored_toast', { key: issue })).first().waitFor({ timeout: TIMEOUT });
      await node(page, 'issue-add').locator('button').waitFor({ timeout: TIMEOUT });
      await page.waitForLoadState('networkidle');
      problems.push(...same('restored', await writable(page),
        { 'the box for a comment': true, 'the «+» menu': true, 'fields that open': true }));
      const back = await headerMenu(page);
      await closeMenu(page);
      for (const item of ['issues.move_project', 'issues.archive']) {
        if (!back.includes(texts[item])) {
          problems.push(`restored, «${texts[item]}» is missing`);
        }
      }
      problems.push(...same('in the API, restored', (await issueNow(api, issue)).archived, false));
      return verdict('archived from the menu and restored from the notice', problems,
        'the notice has who and the day, the page only reads; Restore brings it back');
    },
  },
  {
    name: 'archive-subtask',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const story = await add(api, key, 'The parent', { type: 'story' });
      const subtask = await add(api, key, 'The step', { type: 'subtask', parent: story });
      await command(api, story, 'archive');
      await open(page, subtask, key);
      const problems = same('the notice of the subtask', await noticeText(page),
        await expectedNotice(page, api, subtask, args.user, say('issues.restore_parent_first', { key: story })));
      await page.waitForLoadState('networkidle');
      problems.push(...same('its buttons Restore', await restoreButton(page).count(), 0));
      await command(api, story, 'restore');
      await open(page, subtask, key);
      await page.waitForLoadState('networkidle');
      problems.push(...same('after the restore of the parent', await drawnNotice(page).count(), 0),
        ...same('in the API', (await issueNow(api, subtask)).archived, false));
      return verdict('a subtask archived with its parent', problems,
        'its notice names the parent and has no button; restoring the parent brings it back');
    },
  },
  {
    name: 'archive-named',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const epic = await add(api, key, 'An epic to archive', { type: 'epic' });
      const child = await add(api, key, 'Of the epic', { parent: epic });
      const linking = await add(api, key, 'Linked to another');
      const linked = await add(api, key, 'To be archived');
      const story = await add(api, key, 'With an archived subtask', { type: 'story' });
      const subtask = await add(api, key, 'Archived alone', { type: 'subtask', parent: story });
      await must(api, 'POST', `/api/issues/${linking}/links`, { relation: 'relates', issue: linked });
      for (const issue of [epic, linked, subtask]) {
        await command(api, issue, 'archive');
      }

      await open(page, child, key);
      await page.waitForLoadState('networkidle');
      const named = say('issues.named_archived', { name: epic });
      const problems = same('the path to the child', (await page.locator('.ant-breadcrumb a, .ant-breadcrumb [aria-current]')
        .allInnerTexts()).map((text) => text.trim()).filter((text) => text.startsWith(epic)), [named]);
      problems.push(...same('the label of its parent', (await field(page, 'parentKey').box.locator('label').innerText()).trim(),
        texts['issues.parent_archived']));

      await open(page, linking, key);
      const table = node(page, 'link-table');
      const row = table.locator('tbody tr').filter({ hasText: linked });
      await row.waitFor({ timeout: TIMEOUT });
      const column = (await table.locator('thead th').allInnerTexts()).map((text) => text.trim())
        .indexOf(texts['issues.archived_column']);
      problems.push(...same('the column of the links', column >= 0 && (await row.locator('td').nth(column).innerText()).trim(),
        texts['values.issue_archived.true']));

      const writes = sent(page, 'DELETE', `/api/issues/${story}`);
      await open(page, story, key);
      await page.waitForLoadState('networkidle');
      const asked = await question(page, texts['issues.delete']);
      problems.push(...same('the question of the delete', asked.text,
        `${say('issues.delete_confirm', { key: story })} ${say('issues.delete_confirm_archived_subtasks', { keys: subtask })}`));
      await reply(asked.asking, false);
      await page.waitForTimeout(600);
      if (writes.length) {
        problems.push('cancelled, yet the delete was sent');
      }
      await issueNow(api, story);
      await issueNow(api, subtask);
      return verdict('what an archived issue is named', problems,
        'the parent in the path and the field, the column of the links, the subtask in the question of the delete');
    },
  },
  {
    name: 'archive-backlog',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const gone = await add(api, key, 'An epic to archive', { type: 'epic' });
      const stays = await add(api, key, 'An epic that stays', { type: 'epic' });
      const child = await add(api, key, 'Of the archived epic', { parent: gone });
      const other = await add(api, key, 'Of the other epic', { parent: stays });
      const alone = await add(api, key, 'Without an epic');
      await indexed(page, api, `project = ${key}`, 5);
      /** What the column «Epic» of the backlog shows for each of the three issues. */
      const epics = async () => {
        await page.goto(`${front}/projects/backlog?key=${key}`);
        await page.waitForLoadState('networkidle');
        const table = node(page, 'backlog-issues');
        // Its rows are in groups, closed at first
        await table.locator('button.toggle[aria-expanded="false"]').first().click({ timeout: TIMEOUT });
        const shown = [];
        for (const issue of [child, other, alone]) {
          const row = table.locator('tbody tr').filter({ has: page.getByText(issue, { exact: true }) });
          await row.waitFor({ timeout: TIMEOUT });
          const cells = (await row.locator('td').allInnerTexts()).map((text) => text.trim());
          shown.push(cells.find((text) => text.startsWith(gone) || text.startsWith(stays)) ?? '');
        }
        const headers = (await table.locator('thead th').allInnerTexts()).map((text) => text.trim());
        return { header: headers.some((text) => text.startsWith(texts['agile.epic'])), shown };
      };
      const problems = same('before', await epics(), { header: true, shown: [gone, stays, ''] });
      await command(api, gone, 'archive');
      await indexed(page, api, `project = ${key}`, 4);
      problems.push(...same('archived', await epics(),
        { header: true, shown: [say('issues.named_archived', { name: gone }), stays, ''] }));
      await command(api, gone, 'restore');
      await indexed(page, api, `project = ${key}`, 5);
      problems.push(...same('restored', await epics(), { header: true, shown: [gone, stays, ''] }));
      return verdict('the epic of an issue in the backlog', problems,
        'an archived one is marked in its column, until it is restored; another one is its key alone');
    },
  },
  {
    name: 'archive-lists',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const gone = await add(api, key, 'Issue to archive');
      const stays = await add(api, key, 'Issue that stays');
      const [board] = await must(api, 'GET', `/api/projects/${key}/boards`);
      await indexed(page, api, `project = ${key}`, 2);
      const lists = async () => {
        const read = {};
        for (const [name, address, what] of [['the list', `issue-list?key=${key}`, 'issue-results'],
          ['the backlog', `backlog?key=${key}`, 'backlog-issues'],
          ['the board', `board?board=${board.id}&key=${key}`, 'board-kanban']]) {
          await page.goto(`${front}/projects/${address}`);
          await page.waitForLoadState('networkidle');
          if (name === 'the backlog') {
            // Its rows are in groups, closed at first
            await node(page, what).locator('button.toggle[aria-expanded="false"]').first().click({ timeout: TIMEOUT });
          }
          read[name] = await keysIn(page, what, key, stays);
        }
        return read;
      };
      const all = (keys) => ({ 'the list': keys, 'the backlog': keys, 'the board': keys });
      const problems = same('before', await lists(), all([gone, stays]));

      await command(api, gone, 'archive');
      await indexed(page, api, `project = ${key}`, 1);
      problems.push(...same('archived', await lists(), all([stays])));
      const opened = await archivedIssues(page, key);
      problems.push(...same('the query it opens', opened.query, `project = ${key} AND archived = true`),
        ...same('what it finds', await keysIn(page, 'search-results', key, gone), [gone]));

      const field = texts['values.issue_field.archived'];
      const archived = `${NOTICE.active} → ${NOTICE.archived}`;
      problems.push(...await archiveHistory(page, api, key, gone, 'archived', [archived]));
      await command(api, gone, 'restore');
      problems.push(...await archiveHistory(page, api, key, gone, 'restored',
        [`${NOTICE.archived} → ${NOTICE.restored}`, archived]));
      await indexed(page, api, `project = ${key}`, 2);
      problems.push(...same('restored', await lists(), all([gone, stays])));
      return verdict(`the lists and the history of «${field}»`, problems,
        'out of the list, the backlog and the board; found by «Archived issues»; the archive and the restore in the history');
    },
  },
  {
    name: 'archive-version',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const issue = await add(api, key, 'Read before it changes');
      await open(page, issue, key);
      await page.waitForLoadState('networkidle');
      const { version } = await issueNow(api, issue);
      await must(api, 'PATCH', `/api/issues/${issue}`, { summary: 'Changed while the page was open', version });
      const asked = await question(page, texts['issues.archive']);
      const answered = exchange(page, 'POST', `/api/issues/${issue}/archive`);
      const read = readAgain(page, issue);
      await reply(asked.asking, true);
      const problems = same('the answer', (await answered).status(), 412);
      await page.getByText(CHANGED).first().waitFor({ timeout: TIMEOUT });
      await page.getByText('Changed while the page was open').first().waitFor({ timeout: TIMEOUT });
      problems.push(...same('read again', await read(), READ_AGAIN));
      await page.waitForLoadState('networkidle');
      problems.push(...same('the notice', await drawnNotice(page).count(), 0),
        ...same('in the API', (await issueNow(api, issue)).archived, false));
      return verdict('an archive from a page out of date', problems,
        'the page says that someone else changed the issue, shows it and archives nothing');
    },
  },
  {
    name: 'archive-conflict',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const issue = await add(api, key, 'Archived by someone else meanwhile');
      await open(page, issue, key);
      await page.waitForLoadState('networkidle');
      const asked = await question(page, texts['issues.archive']);
      await command(api, issue, 'archive');
      let answered = exchange(page, 'POST', `/api/issues/${issue}/archive`);
      let read = readAgain(page, issue);
      await reply(asked.asking, true);
      const problems = same('the answer to Archive', (await answered).status(), 409);
      await page.getByText(texts['issues.already_archived']).first().waitFor({ timeout: TIMEOUT });
      problems.push(...same('read again after Archive', await read(), READ_AGAIN));
      await restoreButton(page).waitFor({ timeout: TIMEOUT });
      await page.waitForLoadState('networkidle');
      problems.push(...same('after Archive', await writable(page),
        { 'the box for a comment': false, 'the «+» menu': false, 'fields that open': false }));

      await command(api, issue, 'restore');
      answered = exchange(page, 'POST', `/api/issues/${issue}/restore`);
      read = readAgain(page, issue);
      await restoreButton(page).click({ timeout: TIMEOUT });
      problems.push(...same('the answer to Restore', (await answered).status(), 409));
      await page.getByText(texts['issues.restore_refused']).first().waitFor({ timeout: TIMEOUT });
      problems.push(...same('read again after Restore', await read(), READ_AGAIN));
      await drawnNotice(page).waitFor({ state: 'detached', timeout: TIMEOUT });
      return verdict('an archive and a restore that someone else did first', problems,
        'the page says so and reads everything again, as after its own');
    },
  },
  {
    name: 'archive-hidden-parent',
    group: 'archive',
    async run(page, _, { api, other }) {
      const key = await archiveProject(api);
      await must(api, 'POST', `/api/projects/${key}/members`, { username: 'anna.bianchi', role: 'admin' });
      const story = await add(api, key, 'The parent that few see', { type: 'story' });
      const subtask = await add(api, key, 'The step of the user',
        { type: 'subtask', parent: story, assignee: args.user });
      // The assignee sees the subtask, not the story above it, which has no assignee
      await must(api, 'POST', `/api/projects/${key}/security-levels`,
        { name: 'Few', members: 'user:anna.bianchi\nassignee' });
      const { version } = await issueNow(other, story);
      await must(other, 'PATCH', `/api/issues/${story}`, { securityLevel: 'Few', version });
      await command(other, story, 'archive');
      await open(page, subtask, key);
      const text = await noticeText(page);
      const problems = same('the notice of the subtask', text,
        await expectedNotice(page, api, subtask, 'anna.bianchi', texts['issues.restore_above_first']));
      await page.waitForLoadState('networkidle');
      problems.push(...same('the key of the parent in the notice', text.includes(story), false),
        ...same('the parent for this user', (await api('GET', `/api/issues/${story}`)).status, 404),
        ...same('its buttons Restore', await restoreButton(page).count(), 0));
      return verdict('a subtask whose archived parent the user does not see', problems,
        'its notice says that the issue above comes first, without its key, and has no button');
    },
  },
  {
    name: 'archive-developer',
    group: 'archive',
    async run(page, _, { api, other }) {
      const key = await archiveProject(api);
      await must(api, 'POST', `/api/projects/${key}/members`, { username: 'anna.bianchi', role: 'admin' });
      await must(other, 'PUT', `/api/projects/${key}/members/${args.user}`, { role: 'developer' });
      const issue = await add(api, key, 'Of a developer');
      await open(page, issue, key);
      await page.waitForLoadState('networkidle');
      const items = await headerMenu(page);
      await closeMenu(page);
      const problems = [
        ...same('«Clone» for a developer', items.includes(texts['issues.clone']), true),
        ...same('«Archive» for a developer', items.includes(texts['issues.archive']), false),
      ];
      const { version, _perm } = await issueNow(api, issue);
      problems.push(...same('_perm', [_perm.archive, _perm.restore], [false, false]),
        ...same('the archive of a developer', (await api('POST', `/api/issues/${issue}/archive`, { version })).status, 403));

      await command(other, issue, 'archive');
      await open(page, issue, key);
      problems.push(...same('the notice', await noticeText(page),
        await expectedNotice(page, api, issue, 'anna.bianchi', say('issues.archived_read_only'))));
      await page.waitForLoadState('networkidle');
      problems.push(...same('its buttons Restore', await restoreButton(page).count(), 0),
        ...same('the restore of a developer',
          (await api('POST', `/api/issues/${issue}/restore`, { version: (await issueNow(api, issue)).version })).status, 403),
        ...same('in the API', (await issueNow(api, issue)).archived, true));

      // Without the permission, the archived issues are still found from the project
      await indexed(page, api, `project = ${key} AND archived = true`, 1);
      const opened = await archivedIssues(page, key);
      problems.push(...same('the «…» of the project', opened.items, [texts['project.archived']]),
        ...same('what «Archived issues» finds', await keysIn(page, 'search-results', key, issue), [issue]));
      return verdict('a developer', problems,
        'no Archive and no Restore, 403 from the API; «Archived issues» lists what someone else archived');
    },
  },
  {
    name: 'archive-axe',
    group: 'archive',
    async run(page, _, { api }) {
      const key = await archiveProject(api);
      const issue = await add(api, key, 'Archived, for the rules of accessibility', { description: SAVED });
      await command(api, issue, 'archive');
      await open(page, issue, key);
      await noticeText(page);
      await restoreButton(page).waitFor({ timeout: TIMEOUT });
      await page.waitForLoadState('networkidle');
      return axe(page, 'the page of an archived issue');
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

/** Signs a user in, in a browser context of their own, and gives the calls of the API in their session. */
async function signIn(user) {
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 }, locale });
  const home = await context.newPage();
  // Sign in through the runtime and Keycloak, as a person does
  await home.goto(`${front}/`);
  await home.fill('#username', user);
  await home.fill('#password', args.password);
  await Promise.all([home.waitForURL(`${front}/**`), home.click('#kc-login')]);
  const api = (method, path, body) => home.evaluate(async (call) => {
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
  return { context, api };
}

try {
  const { context, api } = await signIn(args.user);
  // Someone else, only for the scenarios that need them, in the tenant of the project: run.sh check moves her to another
  let other;
  if (wanted.some((s) => ['conflict', 'axe', 'panel', 'members', 'archive'].includes(s.group))) {
    ({ api: other } = await signIn('anna.bianchi'));
    const tenantOf = async (call) => (await call('GET', '/bff/user')).json?.currentTenant;
    const tenant = await tenantOf(api);
    if (await tenantOf(other) !== tenant) {
      await other('POST', '/bff/tenant', { tenant });
    }
    if (!tenant || await tenantOf(other) !== tenant) {
      throw new Error('anna.bianchi is not in the tenant of the project');
    }
  }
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

  const runOne = async (scenario) => {
    let page;
    let zoomed;
    try {
      // The scenarios of names and of archive make their own projects and issues
      const issue = ['names', 'archive'].includes(scenario.group) ? null : await issueFor(scenario.name);
      const { scale, ...viewport } = scenario.viewport ?? { width: 1280, height: 800 };
      if (scale) {
        // The zoom of the browser: fewer pixels for the page, each drawn larger, in the same session
        zoomed = await browser.newContext({ viewport, deviceScaleFactor: scale, locale, storageState: await context.storageState() });
      }
      page = await (zoomed ?? context).newPage();
      await page.setViewportSize(viewport);
      const result = await scenario.run(page, issue, { api, other });
      line(result.ok ? 'ok' : 'FAIL', scenario.name, result.text);
    } catch (error) {
      line('ERROR', scenario.name, String(error.message ?? error).split('\n')[0]);
    } finally {
      await page?.close();
      await zoomed?.close();
    }
  };
  // A few at a time, each with its own issue and page
  const queue = [...wanted];
  await Promise.all(Array.from({ length: 3 }, async () => {
    while (queue.length) {
      await runOne(queue.shift());
    }
  }));
} catch (error) {
  if (!counts.ERROR) {
    line('ERROR', 'setup', error.message);
  }
} finally {
  await browser.close();
}
console.log(`result: ${counts.ok} ok, ${counts.FAIL} FAIL, ${counts.ERROR} ERROR`);
process.exit(counts.ERROR ? 2 : strict && counts.FAIL ? 1 : 0);
