const $ = id => document.getElementById(id);
// Each country is its own set of data, in its own currency. Chosen at the top; remembered in this browser.
const COUNTRIES = { uk: { locale: 'en-GB', currency: 'GBP', symbol: '£', accounts: ['Current account', 'Credit card', 'Savings account'] },
  in: { locale: 'en-IN', currency: 'INR', symbol: '₹', accounts: ['Savings account', 'Credit card'] } };
let country = 'uk';
try { if (COUNTRIES[localStorage.getItem('country')]) country = localStorage.getItem('country'); } catch { }
const sym = () => COUNTRIES[country].symbol;
// While amounts are hidden, every figure is written as dots.
let amountsHidden = false;
try { amountsHidden = localStorage.getItem('hidden') === '1'; } catch { }
const money = p => amountsHidden ? sym() + '••••••' : (p / 100).toLocaleString(COUNTRIES[country].locale, { style: 'currency', currency: COUNTRIES[country].currency });
// A share of a whole (0 to 100) as a percentage; small but real amounts show as <1% rather than 0%.
const percent = share => share <= 0 ? '0%' : share < 0.5 ? '<1%' : Math.round(share) + '%';

// All text goes in as text, never as HTML: merchant names come from outside.
function el(tag, text, cls) {
  const e = document.createElement(tag);
  if (text !== undefined) e.textContent = text;
  if (cls) e.className = cls;
  return e;
}
function row(table, cells) {
  const tr = el('tr');
  for (const c of cells) {
    const td = el('td');
    if (c instanceof Node) td.append(c);
    else if (typeof c === 'object') { td.textContent = c.text; td.className = c.cls; }
    else td.textContent = c;
    tr.append(td);
  }
  // A lone message ("No cards yet") spans the whole table instead of squeezing into the first column.
  if (cells.length === 1) {
    tr.firstChild.colSpan = 99;
    if (typeof cells[0] === 'string') tr.firstChild.classList.add('muted');
  }
  table.append(tr);
}
const num = (text, cls = '') => ({ text, cls: 'num ' + cls });

async function call(url, options = {}) {
  if (url.startsWith('/api/') && !/[?&]country=/.test(url)) url += (url.includes('?') ? '&' : '?') + 'country=' + country;
  const r = await fetch(url, { ...options, headers: { ...(options.headers || {}), 'X-Spend': '1' } });
  const data = await r.json().catch(() => ({ error: 'Request failed.' }));
  if (!r.ok) throw Object.assign(new Error(data.error), { data });
  return data;
}
/** Asks for a statement's password. Resolves to the password, or null to skip the file. */
function askPassword(file, again) {
  const d = $('passwordDialog');
  $('passwordFile').textContent = file.name + (again ? ': that password did not open it. Try again.' : ' is password-protected.');
  $('pdfPassword').value = '';
  d.returnValue = '';
  return new Promise(done => {
    d.onclose = () => {
      const typed = $('pdfPassword').value;
      $('pdfPassword').value = '';
      done(d.returnValue === 'ok' && typed ? typed : null);
    };
    d.showModal();
  });
}
/** A statement from a bank not seen before: shows what was read, or asks for its balances. Resolves to the answer, or null. */
function askLayout(file, found, wrong) {
  const d = $('layoutDialog'), balances = !found;
  $('layoutTitle').textContent = balances ? 'Check this statement' : 'New kind of statement';
  $('layoutAbout').textContent = balances ? file.name + ': ' + wrong
    : `${file.name}: ${found.read} payments, ${found.from} to ${found.to}. ${found.in} in, ${found.out} out. They agree with the balances printed on it.`;
  $('layoutBalances').hidden = !balances;
  $('layoutNames').hidden = balances;
  $('layoutOk').textContent = balances ? 'Check' : 'Import';
  $('layoutSample').replaceChildren();
  if (found) {
    for (const s of found.sample) row($('layoutSample'), [s.date, s.description, num(amountsHidden ? '••••' : s.amount)]);
    $('layoutAccount').value = found.account;
    $('layoutCountry').value = found.country;
    $('layoutAutoRow').hidden = !found.remember;
    $('layoutAutoHint').textContent = found.remember ? 'Turn this off if you have two accounts with this bank, so you are asked which one each time.'
      : 'This statement does not print the name of its bank, so you will be asked each time.';
  } else $('layoutOpening').value = $('layoutClosing').value = '';
  $('layoutAccount').required = !balances;
  $('layoutOpening').required = $('layoutClosing').required = balances;
  d.returnValue = '';
  return new Promise(done => {
    d.onclose = () => done(d.returnValue !== 'ok' ? null : balances
      ? { opening: $('layoutOpening').value.trim(), closing: $('layoutClosing').value.trim() }
      : { account: $('layoutAccount').value.trim(), country: $('layoutCountry').value, auto: $('layoutAuto').checked });
    d.showModal();
  });
}
/** Kinds of statement the app has learned, each with a way to forget it. */
async function showLayouts() {
  const { layouts } = await call('/api/layouts');
  $('layoutsSection').hidden = !layouts.length;
  $('layouts').replaceChildren();
  for (const l of layouts) {
    const what = el('div', l.account), forget = el('button', 'Forget');
    what.append(el('div', l.key.split('|')[0] + (l.auto ? ' · imported without asking' : ' · asks each time'), 'muted'));
    forget.onclick = () => post('/api/layout/delete', { key: l.key }).then(showLayouts).catch(fail);
    row($('layouts'), [what, forget]);
  }
}
/** Placeholders and suggestions follow the country showing. */
function showCountry() {
  $('country').value = country;
  document.querySelectorAll('input[placeholder]').forEach(i => i.placeholder = i.placeholder.replace(/^[£₹]/, sym()));
  const own = latest?.accountNames || [];
  $('accountNames').replaceChildren(...new Set([...own, ...COUNTRIES[country].accounts].map(a => a)).values().map(a => { const o = el('option'); o.value = a; return o; }));
}
const post = (url, body) => call(url, { method: 'POST', body: JSON.stringify(body) });
// Messages appear at the bottom of the screen, wherever you are on the page.
let toastTimer;
function hideToast() {
  clearTimeout(toastTimer);
  $('toast').classList.remove('show');
}
function toast(text, error = false, undo = null) {
  const t = $('toast');
  t.textContent = text;
  if (undo) {
    const button = el('button', 'Undo');
    button.onclick = () => { hideToast(); undo(); };
    t.append(button);
  }
  const close = el('button', undefined, 'close');
  close.setAttribute('aria-label', 'Close message');
  close.onclick = hideToast;
  t.append(close);
  t.className = 'show' + (error ? ' error' : '');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(hideToast, error || undo ? 7000 : 3500);
}
const fail = e => toast(e.message || 'Something went wrong.', true);

// Saved in this browser only, for convenience; the page works without it.
const remember = (key, value) => { try { localStorage.setItem(key, value); } catch { } };
const recall = key => { try { return localStorage.getItem(key); } catch { return null; } };

const TITLES = { overview: 'Overview', spending: 'Spending', transactions: 'Transactions', groceries: 'Groceries',
  gifts: 'Gift cards', trips: 'Trips', goals: 'Goals & net worth', insights: 'Insights', import: 'Import' };
function showTab(name) {
  if (!TITLES[name]) name = 'overview';
  if (document.querySelector('.panel:not([hidden])')?.dataset.panel !== name) hideToast(); // it was about the page being left
  document.querySelectorAll('.panel').forEach(p => p.hidden = p.dataset.panel !== name);
  document.querySelectorAll('.tab').forEach(t => t.setAttribute('aria-selected', String(t.dataset.tab === name)));
  const tab = document.querySelector('.tab[data-tab="' + name + '"]'), strip = $('tabs');
  strip.scrollLeft = tab.offsetLeft - strip.offsetLeft - (strip.clientWidth - tab.offsetWidth) / 2; // the chosen page in view
  $('pageTitle').textContent = TITLES[name];
  if (location.hash !== '#/' + name) history.replaceState(null, '', '#/' + name);
  remember('tab', name);
}
document.querySelectorAll('.tab').forEach(t => t.onclick = () => { showTab(t.dataset.tab); scrollTo(0, 0); });
// "#/name", so the address never matches an element id (the browser would jump to it and open it).
const hashTab = () => location.hash.replace(/^#\/?/, '');
addEventListener('hashchange', () => showTab(hashTab()));
showTab(hashTab() || recall('tab') || 'overview');

function badge(tab, count) {
  const b = document.querySelector(`.tab[data-tab="${tab}"] .badge`);
  b.textContent = count;
  b.hidden = !count;
}

const savedTheme = recall('theme');
if (savedTheme) document.documentElement.dataset.theme = savedTheme;
$('theme').onclick = () => {
  const dark = document.documentElement.dataset.theme
    ? document.documentElement.dataset.theme === 'dark' : matchMedia('(prefers-color-scheme: dark)').matches;
  document.documentElement.dataset.theme = dark ? 'light' : 'dark';
  remember('theme', document.documentElement.dataset.theme);
};

// The month list runs newest first, so "previous" is the next option down.
function stepMonth(by) {
  const select = $('month'), i = select.selectedIndex + by;
  if (i < 0 || i >= select.options.length) return;
  select.selectedIndex = i;
  select.onchange();
}
$('prevMonth').onclick = () => stepMonth(1);
$('nextMonth').onclick = () => stepMonth(-1);

document.querySelectorAll('#examples button').forEach(b => b.onclick = () => {
  $('question').value = b.textContent;
  $('ask').requestSubmit();
});

function options(select, values, chosen) {
  select.replaceChildren(...values.map(v => new Option(v, v, false, v === chosen)));
}

// Subscriptions with their yearly cost, and the bills expected before the month ends.
function regularPayments(r) {
  const shortDate = s => new Date(s + 'T12:00:00').toLocaleDateString(COUNTRIES[country].locale, { day: 'numeric', month: 'short' });
  $('subs').replaceChildren();
  $('subsTotals').replaceChildren(
    kpi('↻', 'Regular payments', money(r.monthly), money(r.yearly) + ' a year', 'var(--blue)'),
    kpi('▶', 'Subscriptions', money(r.subscriptionsMonthly), money(r.subscriptionsYearly) + ' a year', 'var(--amber)'));
  header($('subs'), ['Payment', 'A month', 'A year', 'Status']);
  for (const p of r.payments) {
    const name = el('div', p.name);
    if (p.category) name.append(el('div', p.category, 'muted'));
    const status = p.stopped ? { text: 'seems stopped', cls: 'muted' }
      : p.rose ? { text: 'up from ' + money(p.previous), cls: 'over' }
      : { text: 'next ' + shortDate(p.next), cls: 'muted' };
    row($('subs'), [name, num(money(p.pence)), num(money(p.yearly)), status]);
  }
  if (!r.payments.length) row($('subs'), ['Needs at least three months of history.']);

  $('due').replaceChildren();
  $('dueNote').textContent = r.importedTo ? 'statements imported to ' + shortDate(r.importedTo) : '';
  const tiles = [kpi('⏳', 'Still to pay', money(r.dueTotal), r.due.length + (r.due.length === 1 ? ' payment' : ' payments'), 'var(--red)')];
  if (r.leftAfterBills !== null) tiles.push(kpi('=', 'Left over after them', money(r.leftAfterBills),
    'money left over less these bills', r.leftAfterBills < 0 ? 'var(--red)' : 'var(--green)'));
  $('dueTotals').replaceChildren(...tiles);
  header($('due'), ['Payment', 'Amount', 'Expected']);
  for (const p of r.due)
    row($('due'), [p.name, num(money(p.pence)), p.late ? num('late, was ' + shortDate(p.next), 'over') : num(shortDate(p.next))]);
  if (!r.due.length) row($('due'), ['Nothing else expected this month.']);
}

// Possible double charges and payments far above usual, for the owner to check.
function unusualPayments(u) {
  const t = $('unusual');
  t.replaceChildren();
  $('unusualSection').hidden = !u.repeats.length && !u.large.length;
  $('unusualNote').textContent = u.from ? u.from + ' to ' + u.to : '';
  header(t, ['Payment', 'Amount', 'Why']);
  for (const r of u.repeats) {
    const what = el('div', r.description);
    what.append(el('div', r.account + ' · ' + r.date + ' and ' + r.again, 'muted'));
    row(t, [what, num(money(r.pence)), { text: 'same amount twice', cls: 'over' }]);
  }
  for (const r of u.large) {
    const what = el('div', r.description);
    what.append(el('div', r.account + ' · ' + r.date, 'muted'));
    row(t, [what, num(money(r.pence)), { text: 'usually ' + money(r.usual), cls: 'over' }]);
  }
}

// Income and spending for each tax year (UK 6 April, India 1 April).
function taxYears(years) {
  const t = $('taxYears');
  t.replaceChildren();
  const sent = years.some(y => y.india);
  header(t, ['Tax year', 'Income', 'Spending', 'Into savings', ...(sent ? ['Sent to India'] : []), 'Imported']);
  for (const y of years)
    row(t, [y.year, num(money(y.income)), num(money(y.spent)), num(money(y.saved)), ...(sent ? [num(money(y.india))] : []),
      num(y.first + ' to ' + y.last)]);
  if (!years.length) row(t, ['Nothing imported yet.']);
}

function header(table, names) {
  const tr = el('tr');
  names.forEach((n, i) => tr.append(el('th', n, i ? 'num' : '')));
  table.append(tr);
}
function progress(fraction, cls) {
  const bar = el('div', undefined, 'bar'), fill = el('i', undefined, cls);
  fill.style.width = Math.max(0, Math.min(100, 100 * fraction)) + '%';
  bar.append(fill);
  return bar;
}
function kpi(icon, label, value, change, colour) {
  const card = el('div', undefined, 'kpi');
  card.style.setProperty('--c', colour);
  card.append(el('div', icon, 'icon'), el('div', label, 'label'), el('div', value, colour === 'var(--savings)' ? 'value saving' : 'value'), el('div', change, 'change'));
  return card;
}
// Percentage change, only where there is a positive earlier figure to compare with.
const change = (now, before) => before > 0
  ? (now >= before ? '▲ ' : '▼ ') + Math.abs(100 * (now - before) / before).toFixed(1) + '% on last month'
  : 'nothing to compare with';

// Fixed order, checked for dark backgrounds; anything past the seventh is folded into "Other".
const SLICES = ['#3987e5', '#d95926', '#199e70', '#c98500', '#d55181', '#0ca30c', '#9085e9'];

function donut(categories) {
  let parts = categories.filter(c => !c.child && c.pence > 0).sort((a, b) => b.pence - a.pence);
  const total = parts.reduce((sum, c) => sum + c.pence, 0);
  if (!total) return $('donut').replaceChildren(el('p', 'No spending this month.', 'muted'));
  const rest = parts.slice(7).reduce((sum, c) => sum + c.pence, 0);
  parts = parts.slice(0, 7).map((c, i) => ({ name: c.name, pence: c.pence, colour: SLICES[i] }));
  if (rest) parts.push({ name: 'Other', pence: rest, colour: '#7d8aa5' });

  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 42 42');
  svg.setAttribute('class', 'donut');
  svg.setAttribute('role', 'img');
  svg.setAttribute('aria-label', 'Share of spending by category, listed below');
  let start = 0;
  const legend = el('div', undefined, 'legend');
  for (const p of parts) {
    const share = 100 * p.pence / total;
    const arc = document.createElementNS(ns, 'circle');
    // A radius of 15.915 gives a circumference of 100, so shares can be used directly.
    for (const [k, v] of Object.entries({ cx: 21, cy: 21, r: 15.915, fill: 'none', stroke: p.colour, 'stroke-width': 6,
      'stroke-dasharray': `${Math.max(0, share - .5)} ${100 - Math.max(0, share - .5)}`, 'stroke-dashoffset': 25 - start }))
      arc.setAttribute(k, v);
    const tip = document.createElementNS(ns, 'title');
    tip.textContent = `${p.name}: ${money(p.pence)} (${share.toFixed(1)}%)`;
    arc.append(tip);
    svg.append(arc);
    start += share;
    const item = el('span'), dot = el('i', undefined, 'dot');
    dot.style.background = p.colour;
    item.append(dot, el('span', p.name), el('b', percent(share) + ' · ' + money(p.pence)));
    legend.append(item);
  }
  $('donut').replaceChildren(svg, legend);
}

// How a budget stands against an even pace through its month: a past month counts in full.
function pace(spent, budget, month) {
  const now = iso(new Date()), days = new Date(Number(month.slice(0, 4)), Number(month.slice(5)), 0).getDate();
  const gone = month < now.slice(0, 7) ? days : month > now.slice(0, 7) ? 0 : Number(now.slice(8));
  const expected = Math.floor(budget * gone / days), by = spent - expected;
  return { share: expected / budget, ...(spent > budget ? { cls: 'over', text: 'Over budget by ' + money(spent - budget) }
    : by <= 0 ? { cls: 'ok', text: 'On pace' + (by < 0 ? ' · ' + money(-by) + ' under' : '') }
    : spent <= expected * 1.15 ? { cls: 'steel', text: 'Ahead of pace by ' + money(by) }
    : { cls: 'over', text: 'Over pace by ' + money(by) }) };
}

function renderTop(d) {
  const sentIn = key => (d.overview.find(m => m.month === key) || { india: 0 }).india;
  const earlier = new Date(d.month + '-15T12:00');
  earlier.setMonth(earlier.getMonth() - 1);
  const india = sentIn(d.month), net = d.income - d.total - india;
  const before = d.previousIncome - d.previousTotal - sentIn(earlier.toISOString().slice(0, 7));
  const rate = d.income > 0 ? 100 * net / d.income : null;
  // Money is not lost at the end of a month: what was left carries on until spent, saved or sent.
  const carried = d.carriedForward, gifts = d.giftCardsBought ? ' − ' + money(d.giftCardsBought) + ' of gift cards bought' : '',
    // A refund in another month than its payment is taken off that payment, but reached the account when it did.
    timing = d.refundTiming ? (d.refundTiming < 0 ? ' − ' : ' + ') + money(Math.abs(d.refundTiming)) + ' refunded in another month' : '';
  // Money sent to India is a UK idea: the India data has no such line.
  const uk = country === 'uk';
  // Most people send nothing there, so it only takes a place once somebody has.
  const abroad = uk && d.overview.some(m => m.india);
  $('firstStep').hidden = d.months.length > 0;
  $('kpis').hidden = !d.months.length;
  const unpaired = d.unpairedTransfers ? (d.unpairedTransfers < 0 ? ' − ' : ' + ') + money(Math.abs(d.unpairedTransfers))
    + (d.unpairedTransfers < 0 ? ' moved to an account or card with no statement here' : ' from an account with no statement here') : '';
  $('kpis').replaceChildren(...[
    kpi('↪', 'Brought forward', money(d.broughtForward), uk ? 'left from earlier months'
      : 'opening balances + what was left from earlier months', 'var(--blue)'),
    kpi('💰', 'Total income', money(d.income), change(d.income, d.previousIncome), 'var(--green)'),
    kpi('🧾', abroad ? 'UK expenses' : 'Expenses', money(d.total), change(d.total, d.previousTotal), 'var(--red)'),
    abroad && kpi('✈', 'Sent to India', money(india), 'not part of UK expenses', 'var(--amber)'),
    kpi('🐷', d.saved < 0 ? 'Taken from savings' : 'Moved to savings', money(Math.abs(d.saved)), money(d.savingsPot.held) + ' in savings now', 'var(--savings)'),
    kpi('↩', 'Carried forward', money(carried), (abroad ? 'brought forward + income − expenses − India − savings'
      : 'brought forward + income − expenses − savings') + gifts + timing + unpaired, carried < 0 ? 'var(--red)' : 'var(--green)'),
    kpi('🏦', 'Left this month', money(net), 'last month ' + money(before), 'var(--blue)'),
    kpi('％', 'Savings rate', rate === null ? '–' : rate.toFixed(1) + '%', abroad ? 'after expenses and India' : 'after expenses', 'var(--amber)')
  ].filter(Boolean));

  const income = $('income');
  income.replaceChildren();
  header(income, ['Source', 'Last month', 'This month', 'Change']);
  const largest = Math.max(1, ...d.incomeSources.map(s => s.pence));
  for (const s of d.incomeSources) {
    const actual = el('div', money(s.pence), 'num');
    actual.append(progress(s.pence / largest, 'ok'));
    const diff = s.pence - s.previous;
    row(income, [s.name, num(money(s.previous), 'muted'), actual,
      num((diff > 0 ? '▲ ' : diff < 0 ? '▼ ' : '') + money(Math.abs(diff)), diff > 0 ? 'good' : diff < 0 ? 'over' : 'muted')]);
  }
  if (!d.incomeSources.length) row(income, ['No money in for these months.']);

  donut(d.categories);

  const budgeted = d.categories.filter(c => c.budget);
  const plans = Object.fromEntries((d.budgetPlans || []).map(p => [p.category, p]));
  const until = to => /^\d{4}-\d{2}$/.test(to || '')
    ? ' · until ' + new Date(to + '-01T00:00').toLocaleDateString('en-GB', { month: 'short', year: 'numeric' }) : '';
  $('goals').replaceChildren(...(d.budgetNotices || []).map(n => el('p', '⚠ ' + n.replace(' Ask the owner whether to extend it.', ''),
    / over budget /.test(n) ? 'over' : 'muted')), ...budgeted.map(c => {
    const used = c.pence / c.budget, goal = el('div');
    goal.style.marginBottom = '12px';
    const p = pace(c.pence, c.budget, d.month), bar = progress(used, p.cls);
    if (p.share > 0 && p.share < 1) { // where an even pace would be today
      const mark = el('span', undefined, 'mark');
      mark.style.left = 100 * p.share + '%';
      bar.append(mark);
    }
    goal.append(el('div', c.name + ' · ' + (100 * used).toFixed(0) + '% used' + until(plans[c.name]?.to)), bar,
      el('div', p.text, 'pace ' + (p.cls === 'over' ? 'over' : p.cls === 'ok' ? 'good' : 'muted')),
      el('div', money(c.pence) + ' of ' + money(c.budget), 'muted'));
    return goal;
  }));
  if (!budgeted.length) $('goals').append(el('p', 'No budgets yet. Set one on the Spending page, or ask your personal agent.', 'muted'));

  const month = d.overview.find(m => m.month === d.month) || { moved: 0, accounts: {} };
  $('flow').replaceChildren(
    kpi('⬇', 'Credits', money(d.income), 'money in, all accounts', 'var(--green)'),
    kpi('⬆', 'Debits', money(d.total), 'money out, transfers left out', 'var(--red)'),
    kpi('⇄', 'Moved between accounts', money(month.moved), 'not counted', 'var(--blue)'),
    kpi('🎁', 'Gift cards bought', money(month.gifts || 0), 'counted when used', 'var(--amber)'),
    ...Object.entries(month.accounts).map(([name, pence]) => kpi('💳', name, money(pence), 'spent', 'var(--amber)')));
}

function removeButton(url, name) {
  const button = el('button', 'Remove');
  button.onclick = async () => {
    if (!confirm('Remove ' + name + '?')) return;
    try { await post(url, { name }); await load(); } catch (e) { fail(e); }
  };
  return button;
}

function renderWorth(d) {
  const sum = kind => d.balances.filter(b => b.kind === kind).reduce((total, b) => total + b.pence, 0);
  const assets = sum('asset'), debts = sum('liability');
  $('worth').replaceChildren(
    kpi('🏦', 'In your accounts', money(d.worth.accounts), d.worth.accountsTyped ? 'counted below, as you typed them in' : 'from your statements, less what you owe on cards', 'var(--blue)'),
    kpi('🐷', 'Savings', money(d.worth.savings), d.worth.savingsTyped ? 'counted with your assets, as you typed it in' : 'moved there, from your statements', 'var(--savings)'),
    kpi('▲', 'Assets', money(assets), 'typed in below', 'var(--green)'),
    kpi('▼', 'Debts', money(debts), 'typed in below', 'var(--red)'),
    kpi('＝', 'Net worth', money(d.worth.accounts + d.worth.savings + assets - debts), 'accounts, savings and assets, less debts', 'var(--blue)'));
  $('balances').replaceChildren();
  for (const b of d.balances) {
    const what = el('div', b.name);
    what.append(el('div', (b.kind === 'asset' ? 'Asset' : 'Debt') + ' · updated ' + b.updated, 'muted'));
    row($('balances'), [what, num(money(b.pence)), removeButton('/api/balance/delete', b.name)]);
  }

  $('savings').replaceChildren(...d.goals.map(g => {
    const done = g.saved / g.target, left = g.target - g.saved, goal = el('div');
    goal.style.marginBottom = '14px';
    let note = left <= 0 ? 'Reached' : money(left) + ' to go';
    if (left > 0 && g.due) {
      const due = new Date(g.due + 'T12:00'), now = new Date();
      // Whole calendar months left, counting at least the current one.
      const months = Math.max(1, (due.getFullYear() - now.getFullYear()) * 12 + due.getMonth() - now.getMonth());
      note += due < now ? ' · date ' + g.due + ' has passed' : ' · about ' + money(Math.ceil(left / months)) + ' a month until ' + g.due;
    }
    const title = el('div', undefined, 'row');
    title.append(el('span', g.name + ' · ' + (100 * done).toFixed(0) + '%'), removeButton('/api/goal/delete', g.name));
    title.style.justifyContent = 'space-between';
    goal.append(title, progress(done, 'ok'), el('div', money(g.saved) + ' of ' + money(g.target) + ' · ' + note, 'muted'));
    return goal;
  }));
  if (!d.goals.length) $('savings').append(el('p', 'No goals yet.', 'muted'));
  const pot = d.savingsPot;
  $('potNow').textContent = money(pot.held) + ' now';
  $('potStart').textContent = pot.start ? 'Starting amount: ' + money(pot.start) + '. It is included in every figure above.'
    : 'Leave this out if your statements cover all your savings.';
  $('potRemove').hidden = !pot.start;
  $('pot').replaceChildren();
  header($('pot'), ['Month', 'Put in', 'Taken out', 'In savings']);
  for (const m of pot.months)
    row($('pot'), [new Date(m.month + '-15T12:00').toLocaleDateString('en-GB', { month: 'long', year: 'numeric' }), num(money(m.putIn)), num(money(m.takenOut)), num(money(m.held), 'saving')]);
  if (!pot.months.length) row($('pot'), ['Nothing yet. On the Transactions page, give a payment to your savings account the Savings category.']);
  taxYears(d.taxYears);
}

const pence = id => Math.round(Number($(id).value) * 100);
/** Says what is missing or wrong in a form, beside it, and goes to that field. */
function complete(form, status, needs) {
  for (const input of form.querySelectorAll('input')) {
    if (input.validity.valid && !(input.required && !input.value.trim())) continue;
    $(status).textContent = needs[input.id] || 'Check the amount for ' + (input.getAttribute('aria-label') || 'this field').toLowerCase() + '.';
    if (input.closest('details')) input.closest('details').open = true;
    input.setAttribute('aria-invalid', 'true');
    form.addEventListener('input', () => { input.removeAttribute('aria-invalid'); $(status).textContent = ''; }, { once: true });
    input.focus();
    return false;
  }
  return true;
}
async function save(event, url, body, status, needs) {
  event.preventDefault();
  if (!complete(event.target, status, needs)) return;
  try {
    await post(url, body);
    event.target.reset();
    $(status).textContent = '';
    await load();
  } catch (e) { $(status).textContent = e.message; }
}
$('balanceForm').onsubmit = e => save(e, '/api/balance',
  { name: $('balanceName').value, kind: $('balanceKind').value, pence: pence('balanceAmount') }, 'balanceStatus',
  { balanceName: 'Enter a name for the balance.', balanceAmount: 'Enter the amount now, such as 1250.00.' });
$('potForm').onsubmit = e => save(e, '/api/savings/start', { pence: pence('potAmount') }, 'potStatus', { potAmount: 'Enter the amount you had already saved.' });
$('potRemove').onclick = async () => {
  try { await post('/api/savings/start', { pence: 0 }); $('potStatus').textContent = ''; await load(); }
  catch (e) { $('potStatus').textContent = e.message; }
};
// ---- trips
let trips = { trips: [], kinds: [] };
const abroad = f => f && !amountsHidden ? f.currency + ' ' + (f.amount / 100).toLocaleString('en-GB', { minimumFractionDigits: 2 }) : '';
const setTrip = (ids, trip, kind = '') => post('/api/trip/payments', { ids, trip, kind }).then(loadTrips).then(renderTransactions);
async function loadTrips() {
  trips = await call('/api/trips');
  $('trips').replaceChildren(...trips.trips.map(tripCard));
  if (!trips.trips.length) {
    const none = el('section');
    none.append(el('h2', 'No trips yet'), el('p', 'Add one below to see what a holiday cost, and what is left of its budget.', 'muted'));
    $('trips').append(none);
  }
  badge('trips', trips.trips.reduce((n, t) => n + t.maybe.length, 0));
  if (!$('tripKinds').children.length) for (const k of trips.kinds) {
    const label = el('label', k.name + ' '), box = el('input');
    Object.assign(box, { type: 'number', min: 0, step: 0.01, id: 'limit-' + k.key });
    box.style.width = '100px';
    label.append(box);
    $('tripKinds').append(label);
  }
}
/** Green, then amber from nine tenths of the budget, then red. */
const near = (spent, budget) => spent > budget ? 'over' : spent >= 0.9 * budget ? 'warn' : 'ok';
function tripCard(t) {
  const card = el('section'), head = el('div', undefined, 'card-head'), edit = el('button', 'Edit'), drop = el('button', 'Remove'), buttons = el('div', undefined, 'row');
  edit.onclick = () => editTrip(t);
  drop.onclick = () => { if (confirm('Remove ' + t.name + '? Its payments stay.')) post('/api/trip/delete', { id: t.id }).then(loadTrips).then(renderTransactions).catch(fail); };
  buttons.append(edit, drop);
  head.append(el('h2', t.name), buttons);
  card.append(head, el('div', shortDay(t.first) + ' to ' + shortDay(t.last), 'muted'), el('div', money(t.spent), 'big'));
  if (t.budget) {
    const left = t.budget - t.spent;
    card.append(progress(t.spent / t.budget, near(t.spent, t.budget)), el('p', left < 0 ? '⚠ ' + money(-left) + ' over the ' + money(t.budget) + ' budget'
      : (near(t.spent, t.budget) === 'warn' ? '⚠ Nearly used up: ' : '') + money(left) + ' left of ' + money(t.budget), left < 0 ? 'over' : 'muted'));
  }
  if (t.cashTwice) card.append(el('p', 'Cash you took out and cash payments you typed in are both counted. Take one of them off the trip.', 'hint'));
  const kinds = el('table');
  for (const k of t.kinds) if (k.payments || k.limit) {
    const name = el('div', k.name);
    if (k.limit) name.append(progress(k.pence / k.limit, near(k.pence, k.limit)));
    const of = k.limit ? (k.pence > k.limit ? money(k.pence - k.limit) + ' over ' : money(k.limit - k.pence) + ' left of ') + money(k.limit) : '';
    row(kinds, [name, num(of, k.limit && k.pence > k.limit ? 'over' : 'muted'), num(money(k.pence))]);
  }
  card.append(kinds);
  if (t.maybe.length) {
    card.append(el('h3', 'Is this part of the trip?'), el('p', 'Paid at home in these dates, so not counted.', 'hint'));
    const box = el('div', undefined, 'scroll'), list = el('table');
    for (const p of t.maybe) {
      const yes = el('button', 'Add'), no = el('button', 'Not this'), both = el('div', undefined, 'row');
      yes.setAttribute('aria-label', 'Add ' + p.description);
      no.setAttribute('aria-label', 'Leave out ' + p.description);
      yes.onclick = () => setTrip([p.id], t.id).catch(fail);
      no.onclick = () => setTrip([p.id], '').catch(fail);
      both.append(yes, no);
      row(list, [tripLine(p), num(money(p.refunded - p.pence)), both]);
    }
    box.append(list);
    card.append(box);
    if (t.maybe.length > 1) {
      const none = el('button', 'None of these');
      none.onclick = () => setTrip(t.maybe.map(p => p.id), '').catch(fail);
      card.append(none);
    }
  }
  const more = el('details'), scroll = el('div', undefined, 'scroll'), list = el('table');
  more.append(el('summary', t.payments.length === 1 ? '1 payment' : t.payments.length + ' payments'), scroll);
  scroll.append(list);
  for (const p of t.payments) {
    const off = el('button', 'Take off');
    off.setAttribute('aria-label', 'Take off ' + p.description);
    off.onclick = () => setTrip([p.id], '').then(() => toast('Taken off ' + t.name + '.', false, () => setTrip([p.id], t.id, p.guessed ? '' : p.kind).catch(fail))).catch(fail);
    row(list, [tripLine(p), kindBox(t, p), num(money(-p.pence)), off]);
  }
  more.open = opened.has(t.id);
  more.ontoggle = () => more.open ? opened.add(t.id) : opened.delete(t.id);
  card.append(more);
  return card;
}
const opened = new Set(); // trips whose payments are showing, kept open while they are changed
function tripLine(p) {
  const what = el('div', p.description);
  what.append(el('div', [shortDay(p.date), p.account, abroad(p.foreign)].filter(Boolean).join(' · '), 'muted'));
  return what;
}
/** What a payment was for, or a booking split between two things. */
function kindBox(t, p) {
  const cell = el('div'), pick = el('select'), split = p.kind.includes(':');
  pick.setAttribute('aria-label', 'What ' + p.description + ' was for');
  const name = k => trips.kinds.find(x => x.key === k).name;
  if (split) pick.append(new Option(p.kind.split(',').map(x => name(x.split(':')[0])).join(' and '), p.kind, true, true));
  for (const k of trips.kinds) pick.append(new Option(k.name, k.key, false, k.key === p.kind));
  if (p.pence < 0) pick.append(new Option('Split between two…', 'split'));
  pick.onchange = () => {
    if (pick.value !== 'split') return setTrip([p.id], t.id, pick.value).catch(fail);
    const form = el('form', undefined, 'row'), first = el('select'), second = el('select'), part = el('input'), ok = el('button', 'Save');
    for (const s of [first, second]) for (const k of trips.kinds) s.append(new Option(k.name, k.key));
    first.value = 'hotel'; second.value = 'flights';
    first.setAttribute('aria-label', 'First part'); second.setAttribute('aria-label', 'The rest');
    Object.assign(part, { type: 'number', min: 0.01, max: (-p.pence - 1) / 100, step: 0.01, required: true, placeholder: sym() + ' of it' });
    part.setAttribute('aria-label', 'Amount for the first part');
    part.style.width = '100px';
    form.append(first, part, el('span', 'the rest:', 'muted'), second, ok);
    form.onsubmit = e => {
      e.preventDefault();
      const a = Math.round(Number(part.value) * 100);
      if (first.value === second.value) return fail(new Error('Choose two different things.'));
      setTrip([p.id], t.id, `${first.value}:${a},${second.value}:${-p.pence - a}`).catch(fail);
    };
    cell.replaceChildren(form);
    part.focus();
  };
  cell.append(pick);
  return cell;
}
let editing = '';
function editTrip(t) {
  editing = t ? t.id : '';
  $('tripForm').reset();
  $('tripStatus').textContent = '';
  $('tripFormTitle').textContent = t ? 'Change ' + t.name : 'Add a trip';
  $('tripCancel').hidden = !t;
  if (!t) return;
  $('tripName').value = t.name; $('tripFirst').value = t.first; $('tripLast').value = t.last;
  $('tripBudget').value = t.budget ? t.budget / 100 : '';
  for (const k of t.kinds) $('limit-' + k.key).value = k.limit ? k.limit / 100 : '';
  $('tripLimits').open = t.kinds.some(k => k.limit);
  $('tripName').focus();
}
$('tripCancel').onclick = () => editTrip(null);
$('tripForm').onsubmit = async e => {
  e.preventDefault();
  if (!complete($('tripForm'), 'tripStatus', { tripName: 'Enter a name for the trip.', tripFirst: 'Choose the first day.', tripLast: 'Choose the last day.',
    tripBudget: 'Enter the budget as an amount, or leave it empty.' })) return;
  const limits = trips.kinds.filter(k => pence('limit-' + k.key) > 0).map(k => k.key + ':' + pence('limit-' + k.key)).join(',');
  try {
    await post('/api/trip', { id: editing, name: $('tripName').value, first: $('tripFirst').value, last: $('tripLast').value, budget: pence('tripBudget'), limits });
    editTrip(null);
    await loadTrips();
    renderTransactions();
    scrollTo(0, 0);
    toast('Trip saved.');
  } catch (x) { $('tripStatus').textContent = x.message; }
};
/** On a payment: the trip it is part of, whatever its date. */
function tripPick(t) {
  const on = trips.trips.find(x => x.payments.some(p => p.id === t.id)), pick = el('select');
  pick.className = 'link';
  pick.setAttribute('aria-label', 'Trip for ' + t.description);
  pick.append(new Option(on ? 'Not part of a trip' : 'Add to a trip', '', false, !on), ...trips.trips.map(x => new Option('Trip: ' + x.name, x.id, false, x === on)));
  // The part of the bill a gift card paid goes with it.
  pick.onchange = () => setTrip([t.id, ...(t.gift?.id ? [t.gift.id] : [])], pick.value).then(() => toast(pick.value ? 'Added to the trip.' : 'Taken off the trip.')).catch(fail);
  return pick;
}

$('goalForm').onsubmit = e => save(e, '/api/goal',
  { name: $('goalName').value, target: pence('goalTarget'), saved: pence('goalSaved'), due: $('goalDue').value }, 'goalStatus',
  { goalName: 'Enter a name for the goal.', goalTarget: 'Enter the target amount.', goalSaved: 'Enter what you have saved so far. It can be 0.', goalDue: 'Choose a full date, or clear it.' });

function field(type, placeholder, value = '') {
  const input = el('input');
  input.type = type;
  input.placeholder = placeholder;
  input.setAttribute('aria-label', placeholder);
  input.value = value;
  if (type === 'number') { input.min = '0.01'; input.step = '0.01'; }
  return input;
}
async function gift(url, body) {
  try {
    await post(url, body);
    $('giftStatus').textContent = '';
    await load();
  } catch (e) { $('giftStatus').textContent = e.message; }
}

let cards = []; // as last shown

// Combines the cards from several screenshots. Overlapping screenshots show the same card twice:
// order numbers settle that, and without one a card counts as often as it appears on any single image.
function combine(lists) {
  const byRef = new Map(), plain = new Map();
  for (const list of lists) {
    const here = new Map();
    for (const e of list) {
      if (e.ref) { byRef.set(e.ref, e); continue; }
      const key = [e.date, e.pence, e.shop].join('|');
      if (!here.has(key)) here.set(key, []);
      here.get(key).push(e);
    }
    for (const [key, same] of here)
      if (!plain.has(key) || plain.get(key).length < same.length) plain.set(key, same);
  }
  // The same card read with its number on one image and without on another.
  for (const e of byRef.values()) plain.get([e.date, e.pence, e.shop].join('|'))?.shift();
  const all = [...byRef.values(), ...[...plain.values()].flat()];
  // A card cut off on one image (no value) is dropped if another image shows it in full.
  return all.filter(e => e.pence || !all.some(o => o.pence && o.date === e.date && o.shop === e.shop))
    .sort((a, b) => b.date.localeCompare(a.date));
}

// Shows what was read, for you to correct before it is saved.
$('readShot').onclick = async () => {
  const out = $('shotResult'), files = [...$('shot').files];
  if (!files.length) return out.replaceChildren(el('p', 'Choose one or more screenshots first.', 'over'));
  $('readShot').disabled = true;
  const lists = [], singles = [], problems = [];
  for (const [i, file] of files.entries()) {
    out.replaceChildren(el('p', `Reading ${i + 1} of ${files.length}…`, 'muted'));
    try {
      const r = await call('/api/giftcard/screenshot', { method: 'POST', body: file });
      if (r.entries.length) lists.push(r.entries);
      else singles.push(r);
    } catch (e) { problems.push(file.name + ': ' + e.message); }
  }
  try {
    const parts = [];
    if (lists.length) {
      const matched = await post('/api/giftcard/match', { entries: combine(lists) });
      parts.push(showHistory(matched.entries));
    }
    for (const r of singles) parts.push(showSingle(r));
    if (problems.length) parts.push(el('p', problems.join(' '), 'over'));
    out.replaceChildren(...parts);
  } catch (e) { out.replaceChildren(el('p', e.message, 'over')); }
  $('readShot').disabled = false;
};

// A screenshot of one card, with no date list.
function showSingle(r) {
  const box = el('div');
  const free = cards.filter(c => !c.uses.length);
  if (!free.length) {
    box.append(el('p', 'There is no unused gift card purchase to attach this to. Import the statement showing the purchase first.', 'over'));
    return box;
  }
  const value = r.amounts[0] || 0;
  // Most likely purchase: not yet named, and a price at or below the card's value.
  const fits = c => !c.label && value && (c.perks ? c.paid === value : c.paid <= value && c.paid >= value * 0.5);
  const pick = el('select'), amount = field('number', 'Value on card ' + sym(), value ? (value / 100).toFixed(2) : '');
  const name = field('text', 'Name', r.shop ? r.shop + ' gift card' : '');
  pick.setAttribute('aria-label', 'Which purchase');
  for (const c of free) pick.append(new Option(`${c.date} · paid ${money(c.paid)} · ${c.label || c.description}`, c.id));
  const likely = free.find(fits);
  if (likely) pick.value = likely.id;
  const keep = el('button', 'Save to this card');
  keep.onclick = async () => {
    try {
      await post('/api/giftcard', { id: pick.value, face: Math.round(amount.value * 100), label: name.value });
      box.replaceChildren(el('p', 'Saved.', 'good'));
      await load();
    } catch (e) { $('giftStatus').textContent = e.message; }
  };
  const form = el('div', undefined, 'row');
  form.append(name, amount, pick, keep);
  box.append(el('p', `Read: ${r.shop || 'shop not recognised'}${value ? ', ' + money(value) : ', no amount found'}. Check before saving.`
    + (likely ? '' : ' Choose the matching purchase yourself.'), 'muted'), form);
  return box;
}

// Saved cards grouped by the shop in their name.
function renderStores(list) {
  const stores = new Map();
  const named = c => c.label || (!c.perks && !c.assumed);
  for (const c of list.filter(named)) {
    const name = (c.label || 'Unnamed').replace(/ gift card$/i, '');
    const s = stores.get(name) || { cards: 0, face: 0, paid: 0, used: 0, left: 0, saved: 0 };
    s.cards++;
    for (const key of ['face', 'paid', 'used', 'left', 'saved']) s[key] += c[key];
    stores.set(name, s);
  }
  const table = $('giftStores');
  table.replaceChildren();
  header(table, ['Store', 'Cards', 'Card value', 'You paid', 'Used', 'Left', 'Saved so far']);
  for (const [name, s] of [...stores].sort((a, b) => b[1].face - a[1].face))
    row(table, [name, num(String(s.cards)), num(money(s.face)), num(money(s.paid)), num(money(s.used)),
      num(money(s.left)), num(money(s.saved), 'good')]);
  const waiting = list.filter(c => !named(c)).length;
  if (!stores.size) row(table, ['No cards saved yet. Upload your screenshots above.']);
  if (waiting) row(table, [{ text: (waiting === 1 ? '1 payment' : waiting + ' payments') + ' not yet matched to a card.', cls: 'muted' }]);
}

// A purchase history lists several cards; each is shown with the payment it was matched to.
function showHistory(entries) {
  const table = el('table'), rows = [];
  for (const e of entries) {
    const name = field('text', 'Name', (e.shop || 'Unknown shop') + ' gift card');
    const amount = field('number', 'Value on card ' + sym(), e.pence ? (e.pence / 100).toFixed(2) : '');
    const tick = el('input');
    tick.type = 'checkbox';
    tick.setAttribute('aria-label', 'Save this card');
    tick.checked = tick.disabled = false;
    // Estimated values stay unticked until you have looked at them.
    tick.checked = Boolean(e.card) && !e.estimated;
    tick.disabled = Boolean(e.saved);
    if (e.pending) tick.disabled = true;
    const note = e.pending ? { text: 'waiting for the next statement · stored', cls: 'muted' }
      : e.saved ? { text: 'already saved', cls: 'muted' }
      : e.partPoints ? { text: 'paid ' + money(e.paid) + ', rest with points · check and tick', cls: 'over' }
      : e.estimated ? { text: 'paid ' + money(e.paid) + ' · value not read clearly, check and tick', cls: 'over' }
      : e.card ? { text: 'matched to a payment of ' + money(e.paid), cls: 'good' }
      : { text: 'no bank payment · tick if bought with WOW points', cls: 'over' };
    row(table, [tick, e.date, name, amount, note]);
    if (!e.saved && !e.pending) rows.push({ e, name, amount, tick });
  }
  const keep = el('button', 'Save ticked cards');
  keep.disabled = !rows.length;
  keep.onclick = async () => {
    keep.disabled = true;
    let saved = 0;
    const problems = [];
    for (const r of rows.filter(r => r.tick.checked)) {
      try {
        const card = { face: Math.round(r.amount.value * 100), label: r.name.value, ref: r.e.ref };
        if (r.e.card) await post('/api/giftcard', { id: r.e.card, ...card });
        else await post('/api/giftcard/points', { date: r.e.date, ...card });
        saved++;
      } catch (e) { problems.push(r.e.date + ': ' + e.message); }
    }
    box.replaceChildren(el('p', `Saved ${saved} cards.`, 'good'), el('p', problems.join(' '), 'over'));
    $('shot').value = '';
    await load();
  };
  const box = el('div');
  box.append(
    el('p', `Read ${entries.length} cards. Check the names and values before saving.`, 'muted'), table, keep);
  return box;
}

// The category offered when recording a purchase, judged from the card's name.
function usualCategory(card) {
  const text = card.label || card.description;
  if (/argos|currys|ikea|b&q|john lewis/i.test(text)) return 'Electronics & home';
  if (/tesco|iceland|asda|sainsbury|morrisons|waitrose|lidl|aldi|perks ?at ?wor/i.test(text)) return 'Groceries';
  if (/costa|deliveroo/i.test(text)) return 'Eating out';
  return 'Shopping';
}

// Records the whole remaining balance as spent at the card's shop, on the day it was bought.
// A bill uploaded later can be checked against it, or the entry undone.
const useAll = card => post('/api/giftcard/use', {
  id: card.id, date: card.date, value: card.left, category: usualCategory(card),
  shop: (card.label || 'Gift card').replace(/ gift card$/i, '').slice(0, 40) });

const perksToUse = () => cards.filter(c => c.perks && c.left > 0 && c.label);

$('usePerks').onclick = async () => {
  const list = perksToUse();
  if (!list.length) return $('giftStatus').textContent = 'No named PerksAtWork cards with money left. Upload your screenshots first.';
  const total = list.reduce((sum, c) => sum + c.left, 0);
  if (!confirm(`Mark ${list.length} cards, ${money(total)} of card value, as spent?`)) return;
  $('usePerks').disabled = true;
  let done = 0;
  try {
    for (const c of list) { await useAll(c); done++; }
    $('giftStatus').textContent = `Marked ${done} cards as used.`;
  } catch (e) { $('giftStatus').textContent = `Marked ${done} cards, then: ${e.message}`; }
  $('usePerks').disabled = false;
  await load().catch(fail);
};

const CARD_GROUPS = [['groceries', 'Groceries'], ['shopping', 'Shopping & electronics']];

// Worth, spent and left. What went on cards marked as used up is not known, except the bills of those days
// whose card is not known: those must have come off them. The phone has the same rule (GiftCards.tally).
function tally(cards, unlinked) {
  const sum = (list, key) => list.reduce((s, c) => s + c[key], 0);
  const closed = cards.filter(c => c.closed), until = closed.map(c => c.closed).sort().pop() || '';
  const spent = sum(cards, 'used') + sum(unlinked, 'value'), back = sum(cards.filter(c => c.back), 'face');
  const gone = Math.max(0, sum(closed, 'rest') - sum(unlinked.filter(p => p.date <= until), 'value'));
  return { worth: sum(cards, 'face'), spent, gone, back, left: sum(cards, 'face') - spent - gone - back };
}

const setUsed = async (ids, until, said) => {
  try {
    await post('/api/giftcard/used', { ids, until });
    await load();
    toast(said, false, until ? () => setUsed(ids, '', 'Put back.') : null);
  } catch (e) { fail(e); }
};
// Cards passed on to a friend who paid you back. One payment may cover several cards, or be partly for something else.
const setBack = async (ids, payment, said) => {
  try {
    await post('/api/giftcard/back', { cards: ids, payment });
    await load();
    toast(said, false, payment ? () => setBack(ids, '', 'Taken off again.') : null);
  } catch (e) { fail(e); }
};
function renderBack(d) {
  const { likely, payments } = d.giftBack, by = new Map(payments.map(p => [p.id, p])), groups = new Map();
  for (const [card, payment] of Object.entries(likely)) groups.set(payment, [...(groups.get(payment) || []), d.giftCards.find(c => c.id === card)]);
  const table = el('table');
  for (const [id, own] of groups) {
    const p = by.get(id), yes = el('button', 'Yes, paid back'), no = el('button', 'No'), box = el('div', undefined, 'row');
    yes.onclick = () => setBack(own.map(c => c.id), id, own.length === 1 ? 'Card marked as paid back.' : own.length + ' cards marked as paid back.');
    no.onclick = async () => { try { await post('/api/giftcard/notback', { payment: id }); await load(); } catch (e) { fail(e); } };
    box.append(yes, no);
    row(table, [p.date, p.description, num(money(p.free), 'good'),
      (own.length === 1 ? 'the price of the card bought ' : `the price of ${own.length} cards bought `) + own.map(c => c.date).join(' and '), box]);
  }
  $('giftBack').replaceChildren(...(groups.size ? [el('h3', 'Did a friend pay you back for these?'),
    el('p', 'Money you received that is exactly what one or more cards cost you. Say yes and those cards no longer count as yours to spend.', 'hint'), table] : []));
}
const dayBefore = day => { const d = new Date(day + 'T12:00'); d.setDate(d.getDate() - 1); return iso(d); };
const oldCards = () => cards.filter(c => c.left > 0 && c.date < $('usedBefore').value);
function countOld() {
  const list = oldCards();
  $('markUsed').disabled = !list.length;
  $('usedNote').textContent = list.length ? `${list.length} card${list.length === 1 ? '' : 's'} with ${money(list.reduce((s, c) => s + c.left, 0))} left on ${list.length === 1 ? 'it' : 'them'}.`
    : 'No cards from before then have anything left.';
}
$('usedBefore').oninput = countOld;
$('markUsed').onclick = () => {
  const list = oldCards();
  if (list.length) setUsed(list.map(c => c.id), dayBefore($('usedBefore').value), `${list.length} card${list.length === 1 ? '' : 's'} marked as used up.`);
};

function renderGifts(d) {
  cards = d.giftCards;
  renderStores(d.giftCards);
  renderBack(d);
  const received = new Map(d.giftBack.payments.map(p => [p.id, p]));
  const total = key => d.giftCards.reduce((sum, c) => sum + c[key], 0);
  // All cards against everything paid with them, whether or not it is known which card paid it.
  const groups = CARD_GROUPS.map(([group]) => tally(d.giftCards.filter(c => c.group === group), d.giftUnlinked.filter(p => p.group === group)));
  const add = key => groups.reduce((sum, g) => sum + g[key], 0), spent = add('spent'), left = add('left'), gone = add('gone'), back = add('back');
  if (!$('usedBefore').value) $('usedBefore').value = iso(new Date()).slice(0, 8) + '01';
  countOld();
  $('giftTotals').replaceChildren(
    kpi('🎁', 'Gift cards bought', money(total('face')), d.giftCards.length + (d.giftCards.length === 1 ? ' card, which cost you ' : ' cards, which cost you ') + money(total('paid')), 'var(--amber)'),
    kpi('🛍', 'Paid by gift card', money(spent), [gone && money(gone) + ' marked as used up', back && money(back) + ' passed on to friends'].filter(Boolean).join(', ') || 'every bill paid with one', 'var(--blue)'),
    kpi('💳', left < 0 ? 'Spent beyond the cards here' : 'Left on your cards', money(Math.abs(left)), left < 0 ? 'a card is missing, or a value is wrong' : 'bought less paid', 'var(--blue)'),
    kpi('％', 'Saved', money(total('saved')), 'discount on what you have used', 'var(--green)'));

  const categories = d.spendCategories.map(c => c.name);
  const one = c => {
    const box = el('details');
    box.style.marginTop = '10px';
    box.open = c.left > 0 && d.giftCards.length <= 3;
    box.append(el('summary', `${c.label || c.description} · bought ${c.date} · ${c.back ? 'a friend paid you back ' + money(c.paid) : c.closed ? 'used up, ' + money(c.face) : money(c.left) + ' left of ' + money(c.face)}`
      + (c.assumed ? c.face === c.paid ? ' (say what it is worth if you paid less than its value)' : ' (value is a guess)' : '')));

    const details = el('div', undefined, 'row');
    const face = field('number', 'Value on card ' + sym(), (c.face / 100).toFixed(2)), label = field('text', 'Name, e.g. Argos card', c.label),
      group = el('select');
    group.setAttribute('aria-label', 'What the card is for');
    for (const [value, name] of CARD_GROUPS) { const o = el('option', name); o.value = value; group.append(o); }
    group.value = c.group;
    const keep = el('button', 'Save card');
    keep.onclick = () => gift('/api/giftcard', { id: c.id, face: Math.round(face.value * 100), label: label.value,
      ...(group.value !== c.group ? { kind: group.value } : {}) });
    details.append(el('span', (c.points ? 'WOW points' : 'You paid ' + money(c.paid)) + ' · it is worth'), face, label, group, keep);
    if (c.points && !c.uses.length) {
      const remove = el('button', 'Remove card');
      remove.onclick = () => gift('/api/giftcard/points/delete', { id: c.id });
      details.append(remove);
    }

    // Points cards are not payments; the others can go back to being an ordinary one.
    if (!c.points) {
      const normal = el('button', 'Not a gift card');
      normal.disabled = c.uses.length > 0;
      normal.title = c.uses.length ? 'Undo its purchases first' : 'Make it a normal payment';
      normal.onclick = () => gift('/api/giftcard/mark', { id: c.id, gift: false });
      details.append(normal);
    }

    if (c.back) {
      const undo = el('button', 'Not paid back');
      undo.onclick = () => setBack([c.id], '', 'Taken off again.');
      details.append(el('span', `${c.back.description}, ${c.back.date}, ${money(c.back.pence)}`), undo);
    } else if (d.giftBack.options[c.id]) {
      // The closest amount first; more than the card's price means some of it was for something else.
      const pick = el('select');
      pick.setAttribute('aria-label', 'A friend paid me back with');
      pick.append(new Option('A friend paid me back with…', ''), ...d.giftBack.options[c.id].map(id => received.get(id)).map(p =>
        new Option(`${p.date} · ${p.description} · ${money(p.free)}` + (p.free > c.paid ? ` (${money(p.free - c.paid)} more than the card)` : ''), p.id)));
      pick.onchange = () => pick.value && setBack([c.id], pick.value, 'Card marked as paid back.');
      details.append(pick);
    }

    if (!c.back && (c.closed || c.left > 0)) {
      const used = el('button', c.closed ? 'Not used up' : 'Mark as used up');
      used.onclick = () => c.closed ? setUsed([c.id], '', 'Put back.') : setUsed([c.id], iso(new Date()), 'Marked as used up.');
      details.append(used);
    }

    const uses = el('table');
    for (const u of c.uses) {
      const undo = el('button', 'Undo');
      undo.onclick = () => gift('/api/giftcard/undo', { id: u.id });
      row(uses, [u.date, u.shop + ' · ' + u.category, num(money(u.value)), num('cost you ' + money(u.cost)),
        num('saved ' + money(u.value - u.cost), 'good'), undo]);
    }
    box.append(details, uses);

    if (c.left > 0) {
      const use = el('div', undefined, 'row');
      const date = field('date', 'Date of purchase'), shop = field('text', 'What and where, e.g. Kettle, Argos'),
        value = field('number', sym() + ' paid with this card'), category = el('select'), add = el('button', 'Record purchase');
      category.setAttribute('aria-label', 'Category');
      const usual = usualCategory(c);
      options(category, categories, categories.includes(usual) ? usual : categories[0]);
      add.onclick = () => gift('/api/giftcard/use', { id: c.id, date: date.value, shop: shop.value,
        value: Math.round(value.value * 100), category: category.value });
      const whole = el('button', 'Record the rest as spent');
      whole.onclick = async () => {
        try { await useAll(c); $('giftStatus').textContent = ''; await load(); }
        catch (e) { $('giftStatus').textContent = e.message; }
      };
      use.append(date, shop, value, category, add, whole);
      box.append(use);
    }
    return box;
  };
  // Grocery cards and shopping cards apart, each with what is left of it.
  $('giftCards').replaceChildren(...CARD_GROUPS.flatMap(([group, name]) => {
    const mine = d.giftCards.filter(c => c.group === group), paid = d.giftUnlinked.filter(p => p.group === group);
    if (!mine.length && !paid.length) return [];
    const t = tally(mine, paid), open = mine.filter(c => !c.closed && !c.back), closed = mine.filter(c => c.closed || c.back), old = el('details');
    old.style.marginTop = '10px';
    old.append(el('summary', `${closed.length} used up or paid back`), ...closed.map(one));
    const head = el('h3', name);
    head.style.margin = '18px 0 2px';
    return [head, el('p', `${mine.length} card${mine.length === 1 ? '' : 's'} worth ${money(t.worth)} · ${money(t.spent)} spent · `
      + (t.gone ? money(t.gone) + ' used up · ' : '') + (t.back ? money(t.back) + ' passed on · ' : '')
      + (t.left < 0 ? money(-t.left) + ' beyond the cards here' : money(t.left) + ' left'), 'muted'), ...open.map(one), ...(closed.length ? [old] : [])];
  }));
  if (!d.giftCards.length) $('giftCards').append(el('p', 'No gift cards yet. Mark a payment as "Gift card" to add one.', 'muted'));
  renderUnlinked(d);
}

// Bills paid by gift card, waiting for you to say which card paid them.
function renderUnlinked(d) {
  $('giftUnlinkedBox').hidden = !d.giftUnlinked.length;
  const table = $('giftUnlinked');
  table.replaceChildren();
  for (const p of d.giftUnlinked) {
    const word = p.shop.toLowerCase().split(/[ '&-]/)[0];
    // Cards bought by then with enough left, oldest first; the shop's own card is suggested.
    const fit = d.giftCards.filter(c => c.date <= p.date && c.left >= p.value).sort((a, b) => a.date.localeCompare(b.date));
    const own = fit.find(c => word.length > 2 && (c.label || c.description).toLowerCase().includes(word));
    const pick = el('select');
    pick.setAttribute('aria-label', 'Gift card for ' + p.shop);
    for (const c of fit) {
      const o = el('option', `${c.label || c.description} · bought ${c.date} · ${money(c.left)} left`);
      o.value = c.id;
      pick.append(o);
    }
    if (own) pick.value = own.id;
    const link = el('button', 'Link to card');
    link.disabled = !fit.length;
    link.onclick = () => gift('/api/giftcard/link', { payment: p.id, card: pick.value });
    const other = el('div', undefined, 'row');
    for (const [name, how] of [['Paid by bank card', 'card'], ['Paid in cash', 'cash']]) {
      const b = el('button', name);
      b.onclick = () => gift('/api/giftcard/paid', { id: p.id, how });
      other.append(b);
    }
    row(table, [p.date, p.shop + ' · ' + p.category, num(money(p.value)),
      fit.length ? pick : el('span', 'No card with ' + money(p.value) + ' left yet', 'muted'), link, other]);
  }
}

function renderHistory(d) {
  const months = [...d.overview].reverse(); // oldest first
  const name = (m, form) => new Date(m + '-01T12:00').toLocaleDateString('en-GB', form);
  const total = months.reduce((sum, m) => sum + m.spent, 0);
  // The month still running would pull the average down, so it is left out of it.
  const today = new Date(), current = today.getFullYear() + '-' + String(today.getMonth() + 1).padStart(2, '0');
  const full = months.filter(m => m.month !== current);
  const basis = full.length ? full : months;
  const average = basis.length ? Math.round(basis.reduce((sum, m) => sum + m.spent, 0) / basis.length) : 0;
  const highest = basis.reduce((top, m) => !top || m.spent > top.spent ? m : top, null);
  const sum = key => months.reduce((all, m) => all + m[key], 0);
  const income = sum('income'), india = sum('india');
  // Worked out by the app, only up to the day every account in use is imported to.
  const s = d.savings;
  const upTo = s.to ? new Date(s.to + 'T12:00').toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : '';
  const savingsNote = s.to
    ? 'up to ' + upTo + ', the latest day all accounts are imported to'
      + (s.ahead ? ' (' + money(s.ahead) + ' income after it waits for ' + s.behind.join(', ') + ')' : '')
    : 'import statements to see this';
  const uk = country === 'uk', expense = uk ? 'UK expense' : 'expense';
  $('historyTotals').replaceChildren(...[
    kpi('💰', 'Total income', money(income), months.length + ' months', 'var(--green)'),
    kpi('🧾', 'Total ' + expense, money(total), uk && india ? 'without money sent to India' : 'all accounts', 'var(--red)'),
    uk && india !== 0 && kpi('✈', 'Total sent to India', money(india), 'category "Sent to India"', 'var(--amber)'),
    kpi('🐷', 'Current savings', money(d.savingsPot.held), (d.savingsPot.start ? 'already had ' + money(d.savingsPot.start) + ', ' : '') + 'put in ' + money(d.savingsPot.putIn) + ', taken out ' + money(d.savingsPot.takenOut), 'var(--savings)'),
    kpi('🏦', 'Left over so far', money(s.total), savingsNote, 'var(--blue)')].filter(Boolean));
  $('historyTotals').lastChild.title = `Income ${money(s.income)} − ${expense} ${money(s.spent)}` + (uk ? ` − sent to India ${money(s.india)}` : '')
    + (s.onCards ? ` − gift card money not recorded as spent ${money(s.onCards)}` : '')
    + (s.back ? ` − paid back for gift cards ${money(s.back)}` : '')
    + (s.discount ? ` + saved by buying gift cards for less ${money(s.discount)}` : '') + ` = ${money(s.total)}`;
  $('historyNote').textContent = 'Monthly average ' + expense + ' ' + money(average) + ' (this month not counted)'
    + (highest ? ' · highest ' + money(highest.spent) + ' in ' + name(highest.month, { month: 'long', year: 'numeric' }) : '');

  const largest = Math.max(1, ...months.map(m => m.spent));
  const chart = el('div', undefined, 'bars');
  for (const m of months) {
    const bar = el('button'), column = el('i');
    column.style.height = Math.max(0, 130 * m.spent / largest) + 'px';
    bar.title = name(m.month, { month: 'long', year: 'numeric' }) + ': ' + money(m.spent);
    bar.setAttribute('aria-label', bar.title);
    bar.setAttribute('aria-pressed', String(m.month === d.month));
    bar.append(column, el('span', name(m.month, { month: 'short', year: '2-digit' })));
    bar.onclick = async () => {
      try { await load(m.month); scrollTo({ top: 0, behavior: 'smooth' }); } catch (e) { fail(e); }
    };
    chart.append(bar);
  }
  $('chart').replaceChildren(chart);
}

const send = async (url, body, status) => {
  try {
    await post(url, body);
    if (status) $(status).textContent = '';
    await load();
  } catch (e) { $(status || 'giftStatus').textContent = e.message; }
};

// Phone photos are large and sometimes stored sideways; redrawing them fixes both.
async function shrink(file) {
  const picture = await createImageBitmap(file);
  const scale = Math.min(1, 2600 / Math.max(picture.width, picture.height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.round(picture.width * scale);
  canvas.height = Math.round(picture.height * scale);
  canvas.getContext('2d').drawImage(picture, 0, 0, canvas.width, canvas.height);
  return new Promise(done => canvas.toBlob(done, 'image/jpeg', 0.92));
}

function showBill(bill, out) {
  const lines = [], list = el('div'), sum = el('p', '', 'muted');
  const shop = field('text', 'Shop name', bill.shop || ''), day = field('date', 'Date on the bill', bill.date || ''),
    paid = field('number', 'Total paid, ' + sym(), bill.total ? (bill.total / 100).toFixed(2) : '');
  shop.maxLength = 60;
  day.max = iso(new Date());
  const paidPence = () => Math.round(Number(paid.value) * 100);
  const items = () => lines.filter(l => l.name.value.trim()).map(l => ({
    name: l.name.value, quantity: Math.round(Number(l.quantity.value) || 1), pence: Math.round(Number(l.price.value) * 100), saved: l.saved }));
  const total = () => {
    const listed = lines.reduce((all, l) => all + Math.round(Number(l.price.value) * 100), 0);
    sum.textContent = 'Items add up to ' + money(listed) + (paidPence() ? ' · total ' + money(paidPence()) : ' · no total read');
  };
  const addLine = (item = { name: '', quantity: 1, pence: 0 }) => {
    const line = el('div', undefined, 'row');
    const name = field('text', 'Item', item.name), quantity = field('number', 'How many', item.quantity),
      price = field('number', sym() + ' total', item.pence ? (item.pence / 100).toFixed(2) : ''), drop = el('button', '✕');
    quantity.step = '1';
    quantity.min = '1';
    const entry = { name, quantity, price, saved: item.saved || 0 };
    price.oninput = () => { suggest(); total(); };
    drop.setAttribute('aria-label', 'Remove item');
    drop.onclick = () => { lines.splice(lines.indexOf(entry), 1); line.remove(); suggest(); total(); };
    line.append(name, quantity, price, drop);
    list.append(line);
    lines.push(entry);
  };
  // With no total read, what the items come to is the likeliest, until something is typed.
  let guessed = !bill.total;
  const suggest = () => {
    if (!guessed) return;
    const listed = lines.reduce((all, l) => all + Math.round(Number(l.price.value) * 100), 0);
    paid.value = listed > 0 ? (listed / 100).toFixed(2) : '';
  };
  paid.oninput = () => { guessed = false; total(); };
  bill.items.forEach(addLine);
  suggest();
  if (!bill.items.length) addLine();
  total();

  const pick = el('select');
  pick.setAttribute('aria-label', 'Which payment');
  for (const p of bill.payments) pick.append(new Option(
    `${p.date} · ${money(p.pence)} · ${p.description} (${p.account})${p.has_items ? ' · has items already' : ''}`, p.id));
  const more = el('button', 'Add a line'), keep = el('button', 'Save to this payment'), problem = el('p', '', 'over');
  more.onclick = () => { addLine(); total(); };
  keep.disabled = !bill.payments.length;
  keep.onclick = async () => {
    const chosen = bill.payments.find(p => p.id === pick.value);
    if (chosen.has_items && !confirm('That payment already has items. Replace them?')) return;
    try {
      await post('/api/items', { id: pick.value, bill: bill.id, items: items() });
      out.replaceChildren(el('p', 'Saved.', 'good'));
      await load();
    } catch (e) { problem.textContent = e.message; }
  };
  // Its bank payment need not be here yet: it is added now, and matched when the statement is imported.
  const add = el('button', 'Add to payments', 'pop');
  add.onclick = async () => {
    for (const [box, ok, what] of [[shop, shop.value.trim(), 'Type the shop name first.'], [day, day.value, 'Choose the date on the bill first.'], [paid, paidPence() > 0, 'Enter the total that was paid first.']])
      if (!ok) { problem.textContent = what; box.focus(); return; }
    add.disabled = true;
    try {
      const total = paidPence();
      const r = await post('/api/bill/add', { id: bill.id || '', shop: shop.value.trim(), date: day.value, total, tender: bill.tender || '',
        gift: total === bill.total ? bill.gift || 0 : 0, items: items() });
      if (r.status === 'review') { bill.id = r.id; add.disabled = false; problem.textContent = r.note; }
      else out.replaceChildren(el('p', r.note, 'good'));
      await load();
    } catch (e) { add.disabled = false; problem.textContent = e.message; }
  };
  const about = el('div', undefined, 'row'), buttons = el('div', undefined, 'row');
  about.append(shop, day, paid);
  buttons.append(more, add);
  if (bill.payments.length) buttons.append(pick, keep);
  out.replaceChildren(
    el('p', `Read ${bill.items.length === 1 ? '1 item' : bill.items.length + ' items'}${bill.shop ? ' from ' + bill.shop : ''}${bill.date ? ', dated ' + bill.date : ', no date found'}. Check every line before saving.`, 'muted'),
    about, list, sum, buttons, problem);
  out.append(el('p', bill.payments.length ? 'Already in your payments? Choose it and save to it. Otherwise add the bill.'
    : 'The bank\'s payment is not here yet. Add the bill now; it is matched when the statement is imported.', 'muted'));
}

/** A PDF bill; a locked one asks for its password. */
async function readPdfBill(file) {
  for (let password = null;;) {
    try {
      return await call('/api/bill/text', { method: 'POST', body: file, headers: password === null ? {} : { 'X-Pdf-Password': encodeURIComponent(password) } });
    } catch (e) {
      if (!e.data || !e.data.password) throw e;
      password = await askPassword(file, password !== null);
      if (password === null) throw new Error('skipped, no password given.');
    }
  }
}
// Bills that match without doubt are saved by the app; the rest are shown to be checked.
$('readBill').onclick = async () => {
  const out = $('billResult'), files = [...$('bill').files];
  if (!files.length) return out.replaceChildren(el('p', 'Choose one or more photos or PDFs first.', 'over'));
  $('readBill').disabled = true;
  out.replaceChildren();
  const progress = el('p', '', 'muted'), done = el('ul'), check = el('div');
  out.append(progress, done, check);
  let read = 0;
  for (const [i, file] of files.entries()) {
    progress.textContent = `Reading ${i + 1} of ${files.length}…`;
    try {
      const first = file.type === 'application/pdf'
        ? await readPdfBill(file)
        : await call('/api/bill/photo', { method: 'POST', body: await shrink(file) });
      for (const bill of [first, ...(first.more || [])]) { // one PDF can hold several bills
      read++;
      const title = [file.name, bill.shop, bill.date, bill.total ? money(bill.total) : ''].filter(Boolean).join(' · ');
      if (bill.status === 'review') {
        const box = el('details'), editor = el('div');
        box.append(el('summary', 'Check: ' + title + ' — ' + bill.note), editor);
        check.append(box);
        checking.add(bill.id);
        box.open = files.length === 1;
        showBill(bill, editor);
      } else done.append(el('li', title + ' — ' + bill.note + (bill.readBy ? ' Read by ' + bill.readBy + '.' : ''), bill.status === 'saved' ? 'good' : 'muted'));
      }
    } catch (e) { done.append(el('li', file.name + ': ' + (e.message || 'could not be opened'), 'over')); }
  }
  if (!check.children.length) checking.clear();
  progress.textContent = `Read ${read} ${read === 1 ? 'bill' : 'bills'}. ${check.children.length} to check.`;
  $('bill').value = '';
  $('readBill').disabled = false;
  await load().catch(fail);
};

$('readText').onclick = async () => {
  const out = $('billResult'), text = $('receiptText').value;
  if (!text.trim()) return out.replaceChildren(el('p', 'Paste a receipt first.', 'over'));
  $('readText').disabled = true;
  try {
    const bill = await call('/api/bill/text', { method: 'POST', body: text });
    const title = [bill.shop, bill.date, bill.total ? money(bill.total) : ''].filter(Boolean).join(' · ');
    if (bill.status === 'review') {
      const editor = el('div');
      checking.add(bill.id);
      out.replaceChildren(el('p', 'Check: ' + title + ' — ' + bill.note, 'over'), editor);
      showBill(bill, editor);
    } else out.replaceChildren(el('p', title + ' — ' + bill.note, bill.status === 'saved' ? 'good' : 'muted'));
    $('receiptText').value = '';
    await load();
  } catch (e) { out.replaceChildren(el('p', e.message, 'over')); }
  $('readText').disabled = false;
};

/** A name a bill was misread into: hardly any letters in it. */
const garbled = name => (name.match(/\p{L}/gu) || []).length < Math.max(2, name.replace(/\s/g, '').length * .4);

function renderExtras(d) {
  $('reminderSection').hidden = !d.reminders.length;
  $('reminders').replaceChildren(...d.reminders.map(r => {
    const line = el('div', undefined, 'row');
    line.append(el('span', '🔔 ' + r.text));
    if (r.kind === 'weekly') {
      const done = el('button', 'Done for this week');
      done.onclick = () => send('/api/reminder/weekly', {});
      line.append(done);
    }
    return line;
  }));

  const waiting = $('pending');
  waiting.replaceChildren();
  for (const p of d.pendingCards) {
    const actions = el('div', undefined, 'row');
    if (p.covered) {
      const points = el('button', 'Bought with WOW points');
      points.onclick = async () => {
        try {
          await post('/api/giftcard/points', { date: p.date, face: p.pence, label: (p.shop || 'Unknown shop') + ' gift card', ref: p.ref });
          await send('/api/giftcard/pending/delete', { key: p.key });
        } catch (e) { $('giftStatus').textContent = e.message; }
      };
      actions.append(points);
    }
    const forget = el('button', 'Forget');
    forget.onclick = () => send('/api/giftcard/pending/delete', { key: p.key });
    actions.append(forget);
    row(waiting, [p.date, p.shop || 'Unknown shop', num(money(p.pence)),
      p.covered ? { text: 'statement is in, but no payment matched', cls: 'over' } : { text: 'waiting', cls: 'muted' }, actions]);
  }
  if (!d.pendingCards.length) row(waiting, ['No cards waiting.']);

  const table = $('groceries');
  table.replaceChildren();
  for (const t of d.groceries) {
    const what = el('div', t.description);
    what.append(el('div', t.date + ' · ' + t.account, 'muted'));
    const listed = t.items.reduce((sum, i) => sum + i.pence, 0);
    const state = t.items.length
      ? t.items.map(i => i.quantity + ' × ' + i.name + (i.pence ? ' ' + money(i.pence) : '')).join(', ')
        + (t.pence > listed ? ' · ' + money(t.pence - listed) + ' not listed' : '')
      : t.unknown ? 'items unknown' : 'no items yet';
    what.append(el('div', state, t.items.length || t.unknown ? 'muted' : 'over'));
    // What a misread bill looks like: too much in total, lines without a price, names that are not words.
    const free = t.items.filter(i => !i.pence).length, odd = t.items.filter(i => garbled(i.name)).length;
    const doubts = [listed > t.pence && t.pence && 'Items come to ' + money(listed - t.pence) + ' more than the payment',
      free && free + (free === 1 ? ' item has' : ' items have') + ' no price', odd && odd + (odd === 1 ? ' name looks' : ' names look') + ' misread'].filter(Boolean);
    if (doubts.length) {
      const check = el('div', undefined, 'check'), review = el('button', 'Review items', 'link');
      review.onclick = () => open.onclick();
      check.append(el('span', '⚠ ' + doubts.join(' · '), 'warn'), review);
      what.append(check);
    }

    const editor = el('div');
    const open = el('button', t.items.length ? 'Edit items' : 'Add items');
    open.onclick = () => {
      const lines = [], list = el('div'), sum = el('p', '', 'muted');
      const total = () => {
        const now = lines.reduce((all, l) => all + Math.round(Number(l.price.value) * 100), 0), more = t.pence && now > t.pence;
        sum.textContent = 'Items come to ' + money(now) + ' of the ' + money(t.pence) + ' paid' + (more ? ', ' + money(now - t.pence) + ' too much.' : '.');
        sum.className = more ? 'warn' : 'muted';
      };
      const addLine = (item = { name: '', quantity: 1, pence: 0 }) => {
        const line = el('div', undefined, 'row line' + (item.name && (!item.pence || garbled(item.name)) ? ' flag' : ''));
        const name = field('text', 'Item', item.name), quantity = field('number', 'How many', item.quantity),
          price = field('number', sym() + ' total, if known', item.pence ? (item.pence / 100).toFixed(2) : ''), drop = el('button', '✕');
        quantity.step = '1';
        quantity.min = '1';
        const entry = { name, quantity, price, saved: item.saved || 0 };
        price.oninput = total;
        drop.setAttribute('aria-label', 'Remove item');
        drop.onclick = () => { lines.splice(lines.indexOf(entry), 1); line.remove(); total(); };
        line.append(name, quantity, price, drop);
        list.append(line);
        lines.push(entry);
      };
      (t.items.length ? t.items : [undefined]).forEach(i => addLine(i));
      total();
      const more = el('button', 'Another item'), keep = el('button', 'Save items'), cancel = el('button', 'Cancel'), forget = el('button', 'Do not remember');
      more.onclick = () => addLine();
      cancel.onclick = () => { editor.replaceChildren(); $('itemStatus').textContent = ''; open.focus(); };
      forget.onclick = () => {
        if (t.items.length && !confirm('Remove the ' + t.items.length + (t.items.length === 1 ? ' item' : ' items') + ' listed for this payment?')) return;
        send('/api/items', { id: t.id, items: [], unknown: true }, 'itemStatus');
      };
      keep.onclick = () => send('/api/items', { id: t.id, items: lines.filter(l => l.name.value.trim()).map(l => ({
        name: l.name.value, quantity: Math.round(Number(l.quantity.value) || 1), pence: Math.round(Number(l.price.value) * 100), saved: l.saved })) }, 'itemStatus');
      const buttons = el('div', undefined, 'row');
      buttons.append(more, keep, forget, cancel);
      editor.replaceChildren(list, sum, buttons);
      list.querySelector('input').focus();
    };
    what.append(editor);

    const actions = el('div', undefined, 'row');
    actions.append(open);
    if (!t.items.length && !t.unknown) {
      const skip = el('button', 'Do not remember');
      skip.onclick = () => send('/api/items', { id: t.id, items: [], unknown: true }, 'itemStatus');
      actions.append(skip);
    }
    row(table, [what, num(money(t.pence)), actions]);
  }
  if (!d.groceries.length) row(table, ['No grocery payments this month.']);
}

const iso = d => d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
const chosenShops = new Set();
// Rough kinds of food, from the item names (an item can be more than one); you can change any item's types
const FOOD_TYPES = { protein: 'Protein', greens: 'Greens', vegetables: 'Vegetables', fruit: 'Fruit', dairy: 'Dairy',
  drinks: 'Drinks', grains: 'Grains', bakery: 'Bakery', snacks: 'Snacks and sweets', household: 'Household', other: 'Other' };
const typeNames = types => types.map(t => FOOD_TYPES[t] || t).join(', ');
let chosenType = '';

// The first and last day of the week (Monday to Sunday), month or year holding the chosen date.
function range() {
  const day = new Date(($('periodDate').value || iso(new Date())) + 'T12:00'), kind = $('period').value;
  const from = new Date(day), to = new Date(day);
  if (kind === 'week') {
    from.setDate(day.getDate() - (day.getDay() + 6) % 7);
    to.setTime(from.getTime());
    to.setDate(from.getDate() + 6);
  } else if (kind === 'month') {
    from.setDate(1);
    to.setMonth(day.getMonth() + 1, 0);
  } else if (kind === 'all') {
    from.setFullYear(2000, 0, 1);
    to.setFullYear(2099, 11, 31);
  } else {
    from.setMonth(0, 1);
    to.setMonth(11, 31);
  }
  return { from: iso(from), to: iso(to), year: day.getFullYear() };
}

async function loadBought() {
  if (!$('periodDate').value) $('periodDate').value = iso(new Date());
  const r = range();
  const d = await call('/api/purchases?' + new URLSearchParams(
    { from: r.from, to: r.to, q: $('itemSearch').value, shops: [...chosenShops].join('|'), type: chosenType }));
  const chip = (type, text) => {
    const b = el('button', text);
    b.setAttribute('aria-pressed', String(chosenType === type));
    b.onclick = () => { chosenType = chosenType === type ? '' : type; loadBought().catch(fail); };
    return b;
  };
  $('typeChoice').replaceChildren(chip('', 'All types'),
    ...d.types.map(t => chip(t.type, `${FOOD_TYPES[t.type] || t.type} ${money(t.pence)}`)));
  $('shopChoice').replaceChildren(...d.allShops.map(shop => {
    const label = el('label'), box = el('input');
    box.type = 'checkbox';
    box.checked = chosenShops.has(shop);
    box.onchange = () => { box.checked ? chosenShops.add(shop) : chosenShops.delete(shop); loadBought().catch(fail); };
    label.append(box, ' ' + shop);
    return label;
  }));
  $('boughtTotal').textContent = `${d.from} to ${d.to} · ${d.bills} bills · ${money(d.pence)} of listed items`
    + (d.shops.length > 1 ? ' · ' + d.shops.map(s => s.name + ' ' + money(s.pence)).join(', ') : '')
    + (chosenShops.size ? '' : ' · tick shops to narrow');
  $('savedTotal').textContent = d.saved
    ? 'Saved with discounts: ' + d.shops.filter(s => s.saved)
      .map(s => `${s.name} ${money(s.saved)} (full price ${money(s.pence + s.saved)}, paid ${money(s.pence)})`).join(' · ')
    : 'No discounts recorded on bills in this period.';
  $('alikeSection').hidden = !d.alike.length;
  $('alike').replaceChildren();
  for (const pair of d.alike) {
    const choices = el('div', undefined, 'row');
    for (const [keep, other] of [[pair.a, pair.b], [pair.b, pair.a]]) {
      const use = el('button', 'Use "' + keep + '"');
      use.onclick = async () => {
        try { await post('/api/product/rename', { from: other, to: keep }); await load(); } catch (e) { fail(e); }
      };
      choices.append(use);
    }
    row($('alike'), [pair.a + '  /  ' + pair.b, choices]);
  }

  const table = $('bought');
  table.replaceChildren();
  header(table, ['Product', 'Type', 'Bought', 'Spent', 'Saved', 'Bills', 'Shops']);
  for (const i of d.items) {
    const name = el('button', i.name);
    name.onclick = () => showProduct(i.name, r.year).catch(fail);
    row(table, [name, { text: typeNames(i.types), cls: 'types' }, num(String(i.quantity)), num(money(i.pence)),
      num(i.saved ? money(i.saved) : ''), num(String(i.bills)), num(i.shops.join(', '))]);
  }
  if (!d.items.length) row(table, [chosenType ? 'Nothing of this type in this period.' : 'Nothing from bills in this period.']);
}

async function showProduct(name, year) {
  const d = await call('/api/product?' + new URLSearchParams({ name, year }));
  const view = $('productView'), table = el('table');
  header(table, ['Month', 'Bought', 'Spent', 'Saved', 'Shops']);
  for (const m of d.months.filter(m => m.quantity))
    row(table, [new Date(m.month + '-01T12:00').toLocaleDateString('en-GB', { month: 'long' }),
      num(String(m.quantity)), num(money(m.pence)), num(money(m.saved)), num(m.shops.join(', '))]);
  row(table, [`Total ${d.year}`, num(String(d.total.quantity)), num(money(d.total.pence)), num(money(d.total.saved)), num(d.total.shops.join(', '))]);

  const years = el('div', undefined, 'row');
  for (const y of d.years) {
    const pick = el('button', `${y.year}: ${y.quantity} for ${money(y.pence)}`);
    pick.onclick = () => showProduct(name, Number(y.year)).catch(fail);
    years.append(pick);
  }
  const rename = el('div', undefined, 'row'), to = field('text', 'Correct name', name), keep = el('button', 'Rename or merge');
  keep.onclick = async () => {
    try {
      await post('/api/product/rename', { from: name, to: to.value });
      view.replaceChildren();
      await load();
    } catch (e) { fail(e); }
  };
  rename.append(to, keep, el('span', 'Use the same name as another product to count them together.', 'muted'));

  // Food types: tick any that fit; "Other" is none of them
  const types = el('fieldset'), boxes = el('div', undefined, 'row');
  types.append(el('legend', 'Food type'));
  for (const [key, label] of Object.entries(FOOD_TYPES).filter(([k]) => k !== 'other')) {
    const tick = el('label'), box = el('input');
    box.type = 'checkbox';
    box.value = key;
    box.checked = d.types.includes(key);
    tick.append(box, ' ' + label);
    boxes.append(tick);
  }
  const saveTypes = el('button', 'Save food type'), suggested = el('button', 'Use the suggested type');
  saveTypes.onclick = async () => {
    try {
      await post('/api/product/types', { name, types: [...boxes.querySelectorAll('input:checked')].map(b => b.value) });
      await loadBought();
      await showProduct(name, year);
    } catch (e) { fail(e); }
  };
  suggested.onclick = async () => {
    try { await post('/api/product/types', { name, types: null }); await loadBought(); await showProduct(name, year); } catch (e) { fail(e); }
  };
  const note = el('span', d.typesSetByYou
    ? 'Set by you. Suggested from the name: ' + (typeNames(d.typesSuggested) || 'Other') + '.'
    : 'Suggested from the name. Change it if it is wrong.', 'muted');
  const actions = el('div', undefined, 'row');
  actions.append(saveTypes, ...(d.typesSetByYou ? [suggested] : []), note);
  types.append(boxes, actions);
  view.replaceChildren(el('h2', name + ' in ' + d.year), table, years, rename, types);
}

for (const id of ['period', 'periodDate']) $(id).onchange = () => { $('productView').replaceChildren(); loadBought().catch(fail); };
$('itemSearch').oninput = () => loadBought().catch(fail);

function renderProducts(d) {
  $('confirmSection').hidden = !d.toConfirm.length;
  // Left alone while you are typing in it.
  if (!$('confirm').contains(document.activeElement))
    $('confirm').replaceChildren(...d.toConfirm.map(p => {
      const box = el('div'), choices = el('div', undefined, 'row'), own = el('div', undefined, 'row');
      const save = exact => send('/api/product/rename', { from: p.name, to: exact }, 'itemStatus');
      for (const suggestion of p.suggestions.slice(0, 5)) {
        const pick = el('button', suggestion);
        pick.onclick = () => save(suggestion);
        choices.append(pick);
      }
      const exact = field('text', 'Exact product: brand, name and size'), keep = el('button', 'Save'), as = el('button', 'Keep as it is');
      exact.maxLength = 60;
      exact.size = 40;
      keep.onclick = () => exact.value.trim() && save(exact.value.trim());
      as.onclick = () => save(p.name);
      own.append(exact, keep, as);
      box.style.marginBottom = '12px';
      box.append(el('div', '“' + p.name + '”'), choices, own);
      return box;
    }));

  $('autoSection').hidden = !d.autoNamed.length;
  $('autoNamed').replaceChildren();
  for (const a of d.autoNamed) {
    const undo = el('button', 'Undo');
    undo.onclick = () => send('/api/product/undo', { name: a.name }, 'itemStatus');
    row($('autoNamed'), [a.name + ' → ' + a.chosen, undo]);
  }
}

/** Bills open to be checked just above, which need no second place in the list. */
const checking = new Set();
function renderUnmatched(bills) {
  if (!$('billResult').hasChildNodes()) checking.clear();
  bills = bills.filter(b => !checking.has(b.id));
  $('unmatchedSection').hidden = !bills.length;
  $('unmatched').replaceChildren(...bills.map(bill => {
    const box = el('details'), editor = el('div');
    box.append(el('summary', `${bill.shop || 'Unknown shop'} · ${bill.date || 'no date'} · ${money(bill.total)} · ${bill.note}`), editor);
    box.ontoggle = async () => {
      if (!box.open || editor.hasChildNodes()) return;
      try {
        const p = await call('/api/bill/payments?' + new URLSearchParams({ date: bill.date, total: bill.total - (bill.gift || 0) }));
        showBill({ ...bill, payments: p.payments }, editor);
        const drop = el('button', 'Delete this bill');
        drop.onclick = () => confirm('Delete this bill and its items?') && send('/api/bill/delete', { id: bill.id }, 'itemStatus');
        editor.append(drop);
      } catch (e) { fail(e); }
    };
    return box;
  }));
}

// A small form opened inside a payment's row. Only one is open: Esc, or a click elsewhere, closes it.
let inline = null;
function openInline(box, line, close) {
  inline?.close();
  box.replaceChildren(line);
  inline = { box, close: () => { inline = null; close(); } };
}
document.addEventListener('click', e => {
  if (inline && e.target.isConnected && !inline.box.contains(e.target)) inline.close();
});

/** Puts a payment back as it was before "Paid by gift card", first off any card it was put on by itself. */
async function notGift(id, how) {
  try {
    const use = latest.giftCards.flatMap(c => c.uses).find(u => u.id === id);
    if (use && !use.unlink) throw new Error('It is on a gift card now. Undo it on the Gift cards page first.');
    if (use) await post('/api/giftcard/undo', { id });
    await post('/api/giftcard/paid', { id, how });
    await load();
    toast('Put back.');
  } catch (e) { fail(e); }
}

/** The links again in place of the form that was open, and the keyboard back on them. */
function closeLinks(box, t) {
  const again = billLinks(t), had = box.contains(document.activeElement);
  box.replaceWith(again);
  if (had) ([...again.querySelectorAll('button')].find(b => b.textContent === box.dataset.opened) || again.querySelector('button')).focus();
}

// Under a payment from a bill: correct its date, or say that its card was a gift card.
function billLinks(t) {
  const box = el('div'), rest = money(t.gift ? -t.gift.rest : -t.pence);
  const change = async (path, body, said) => {
    try {
      const r = await post(path, body);
      await load();
      $('changed').textContent = r.note || said;
    } catch (e) { $('changed').textContent = e.message; }
  };
  const link = (text, action) => {
    const b = el('button', text);
    b.type = 'button';
    b.className = 'link';
    b.style.marginRight = '14px';
    b.onclick = () => { box.dataset.opened = text; action(); };
    box.append(b);
  };
  if (t.dated) link('Change shop', () => {
    const line = el('div', undefined, 'row'), save = el('button', 'Save shop'), cancel = el('button', 'Cancel');
    const shop = field('text', 'Shop name', t.description);
    shop.maxLength = 60;
    save.onclick = () => {
      if (!shop.value.trim()) { shop.focus(); return fail(new Error('Type the shop name first.')); }
      change('/api/shop', { id: t.id, shop: shop.value });
    };
    line.append(shop, save, cancel);
    openInline(box, line, () => closeLinks(box, t));
    cancel.onclick = () => inline?.close();
    shop.focus();
  });
  link(t.dated ? 'Change date' : 'Change order date', () => {
    const line = el('div', undefined, 'row'), save = el('button', 'Save date'), cancel = el('button', 'Cancel');
    const day = field('date', t.dated ? 'Date' : 'Order date', t.dated ? t.date : t.ordered[0] || t.date);
    day.max = iso(new Date());
    save.onclick = () => {
      if (!day.value) { day.focus(); return fail(new Error('Choose a date first.')); }
      change('/api/date', { id: t.id, date: day.value });
    };
    line.append(day, save, cancel);
    openInline(box, line, () => closeLinks(box, t));
    cancel.onclick = () => inline?.close();
    day.focus();
  });
  if (t.pence < 0 && (t.account === 'Awaiting statement' || t.account === 'Cash' && t.listed))
    link(t.gift ? 'The ' + rest + ' was a gift card too' : 'Paid by gift card', () => {
      const line = el('div', undefined, 'row'), yes = el('button', 'Yes, gift card'), no = el('button', 'Cancel');
      yes.onclick = async () => {
        yes.disabled = true;
        try {
          await post('/api/giftcard/paid', { id: t.id, how: 'gift' });
          await load();
          $('changed').textContent = '';
          toast(rest + ' is now counted as paid by gift card.', false, () => notGift(t.id, t.account === 'Cash' ? 'cash' : 'card'));
        } catch (e) { yes.disabled = false; fail(e); }
      };
      no.onclick = () => inline?.close();
      line.append(el('span', 'Was ' + rest + ' paid by gift card?' + (t.account === 'Cash' ? '' : ' It will stop waiting for a bank statement.')), yes, no);
      openInline(box, line, () => closeLinks(box, t));
      yes.focus();
    });
  // Only a bill made this payment, so it can be taken away again, such as one read twice.
  if (t.pence < 0 && (t.account === 'Awaiting statement' || t.account === 'Cash' && t.listed))
    link('Remove', () => {
      const line = el('div', undefined, 'row'), yes = el('button', 'Yes, remove'), no = el('button', 'Cancel');
      yes.onclick = async () => {
        yes.disabled = true;
        try { await post('/api/payment/remove', { id: t.id }); await load(); toast('Removed, with its items.'); } catch (e) { yes.disabled = false; fail(e); }
      };
      no.onclick = () => inline?.close();
      line.append(el('span', 'Remove this payment of ' + rest + ' and its items?'), yes, no);
      openInline(box, line, () => closeLinks(box, t));
      yes.focus();
    });
  // Stays on the row, so it can be put back long after the message has gone.
  if (t.account === 'Gift card') link(t.gift ? 'The ' + rest + ' was not a gift card' : 'Not paid by gift card', () => notGift(t.id, 'card'));
  return box;
}

// A bill paid part by gift card is one row, at its full value; its gift card part goes into it.
function joinParts(d) {
  const byId = new Map(d.transactions.map(t => [t.id, t])), gone = new Set();
  for (const [id, part] of Object.entries(d.giftParts || {})) {
    const main = byId.get(id);
    if (!main || !byId.has(part.id)) continue;
    main.gift = { ...part, rest: main.pence };
    main.pence -= part.value;
    main.counted -= part.value;
    gone.add(part.id);
  }
  // Both halves of a refund are marked; "counted" already leaves out what was given back.
  for (const r of d.refunds || []) {
    const paid = byId.get(r.payment), back = byId.get(r.refund);
    if (paid) (paid.refunds ||= []).push(r);
    if (back) back.refundOf = r;
  }
  d.transactions = d.transactions.filter(t => !gone.has(t.id));
}

// Under a payment: what was given back of it, and a way to say so, or that it was not.
const NO_REFUND = ['Gift cards', 'Savings', 'Sent to India', 'Transfer'];
function refundLinks(t) {
  const box = el('div'), save = async (refund, payment, said) => {
    try { await post('/api/refund', { refund, payment }); await load(); toast(said); } catch (e) { fail(e); }
  };
  const link = (text, action) => {
    const b = el('button', text);
    b.type = 'button';
    b.className = 'link quiet';
    b.onclick = action;
    return b;
  };
  const line = (text, r) => {
    const p = el('div', text + ' ', 'muted');
    p.append(link('Not a refund', () => save(r.refund, '', 'Not a refund. Both count again.')));
    box.append(p);
  };
  for (const r of t.refunds || []) line(money(r.pence) + ' refunded ' + shortDay(r.received) + (r.from === t.description ? '' : ' by ' + r.from) + (t.counted ? ', ' + money(-t.counted) + ' counts' : ', not counted'), r);
  if (t.refundOf) line('Refund of ' + (t.refundOf.for === t.description ? 'the payment' : t.refundOf.for) + ' on ' + shortDay(t.refundOf.paid)
    + (t.counted ? ', ' + money(t.counted) + ' counts' : ', not counted'), t.refundOf);
  else if (t.counted && !t.matched && !NO_REFUND.includes(t.category)) box.append(link(t.pence < 0 ? 'Refunded?' : 'Is this a refund?', async () => {
    try {
      const { options } = await call('/api/refund/options?id=' + encodeURIComponent(t.id));
      if (!options.length) return box.replaceChildren(el('div', t.pence < 0 ? 'No money came in after this that could be its refund. Import that statement first.' : 'No earlier payment fits.', 'muted'));
      const pick = el('select'), yes = el('button', 'Save'), no = el('button', 'Cancel'), row = el('div', undefined, 'row');
      pick.setAttribute('aria-label', t.pence < 0 ? 'The money that came back' : 'The payment it gave back');
      pick.append(...options.map(o => new Option(shortDay(o.date) + ' · ' + money(Math.abs(o.pence)) + ' · ' + o.description, o.id)));
      yes.onclick = () => t.pence < 0 ? save(pick.value, t.id, 'Marked as refunded.') : save(t.id, pick.value, 'Marked as a refund.');
      row.append(pick, yes, no);
      openInline(box, row, () => box.replaceChildren(...refundLinks(t).children));
      no.onclick = () => inline?.close();
    } catch (e) { fail(e); }
  }));
  return box;
}

async function load(month = $('month').value) {
  const [d] = await Promise.all([call('/api/summary?month=' + encodeURIComponent(month || '')), loadTrips()]);
  joinParts(d);
  for (const t of d.transactions) t.ordered = d.orders?.[t.id] || [];
  const monthName = m => new Date(m + '-01T12:00').toLocaleDateString('en-GB', { month: 'long', year: 'numeric' });
  $('month').replaceChildren(...(d.months.length ? d.months : [d.month])
    .map(m => new Option(monthName(m), m, false, m === d.month)));
  $('prevMonth').disabled = $('month').selectedIndex >= $('month').options.length - 1;
  $('nextMonth').disabled = $('month').selectedIndex <= 0;

  // The accounts this country's data has, in the order they first appear.
  const accounts = [...new Set(d.overview.flatMap(m => Object.keys(m.accounts)))];
  const overview = $('overview'), sentAny = d.overview.some(m => m.india);
  overview.replaceChildren();
  const head = el('tr');
  for (const h of ['Month', country === 'uk' ? 'UK expense' : 'Expense', ...accounts, 'Credits', ...(sentAny ? ['Sent to India'] : []), 'Transfers left out'])
    head.append(el('th', h, h === 'Month' ? '' : 'num'));
  overview.append(head);
  for (const m of d.overview) {
    const pick = el('button', m.month);
    pick.onclick = async () => {
      try { await load(m.month); scrollTo({ top: 0, behavior: 'smooth' }); } catch (e) { fail(e); }
    };
    row(overview, [pick, num(money(m.spent)),
      ...accounts.map(a => num(a in m.accounts ? money(m.accounts[a]) : '–', 'muted')),
      num(money(m.income)), ...(sentAny ? [num(money(m.india))] : []), num(money(m.moved), 'muted')]);
  }
  $('monthTitle').textContent = new Date(d.month + '-01T12:00').toLocaleDateString('en-GB', { month: 'long', year: 'numeric' });
  renderHistory(d);

  $('suspects').replaceChildren();
  // Stays visible while it still has a result to report or undo.
  $('suspectSection').hidden = !d.suspects.length && !$('marked').hasChildNodes();
  for (const t of d.suspects) {
    const what = el('div', t.description);
    what.append(el('div', t.date + ' · ' + t.account + ' · counted as ' + t.category, 'muted'));
    const match = el('input');
    match.value = t.match;
    match.setAttribute('aria-label', 'Also mark payments containing');
    what.append(match);

    const choices = el('div', undefined, 'row');
    const mark = async category => {
      const keyword = match.value.trim();
      choices.querySelectorAll('button').forEach(b => b.disabled = true);
      try {
        const r = await post('/api/category', { id: t.id, category, keyword });
        if (!r.keyword) $('marked').replaceChildren(`Saved this payment only, as ${r.category}.`);
        else {
          const undo = el('button', 'Undo for the others');
          undo.onclick = async () => {
            try {
              await post('/api/rule/delete', { keyword: r.keyword });
              $('marked').replaceChildren(`Undone. Only the payment you clicked is still ${r.category}.`);
              await load();
            } catch (e) { fail(e); }
          };
          $('marked').replaceChildren(`Saved as ${r.category}, with ${r.others} other payments matching "${r.keyword}". `, undo);
        }
        await load();
      } catch (e) {
        $('marked').replaceChildren(e.message);
        choices.querySelectorAll('button').forEach(b => b.disabled = false);
      }
    };
    const choice = (label, category) => {
      const button = el('button', label);
      button.onclick = () => mark(category());
      choices.append(button);
    };
    choice('Transfer', () => 'Transfer');
    if (t.pence < 0) choice('Gift card', () => 'Gift cards');
    if (t.pence < 0 && country === 'uk') choice('India', () => 'Sent to India');
    // Money in can be income; money out can be an expense under a category of your choosing.
    if (t.pence > 0) choice('Income', () => 'Income');
    else {
      const kind = el('select');
      kind.setAttribute('aria-label', 'Expense category');
      options(kind, d.spendCategories.map(c => c.name),
        d.spendCategories.some(c => c.name === t.category) ? t.category : 'Uncategorised');
      choices.append(kind);
      choice('Expense', () => kind.value);
    }
    row($('suspects'), [what, num(money(t.pence)), choices]);
  }

  renderTop(d);
  renderWorth(d);
  renderGifts(d);
  renderExtras(d);
  renderUnmatched(d.unmatchedBills);
  renderProducts(d);
  await loadBought();

  const cats = $('categories');
  cats.replaceChildren();
  const largest = Math.max(1, ...d.categories.map(c => c.pence));
  // Biggest first, each subcategory straight after its parent.
  const parentOf = Object.fromEntries(d.spendCategories.map(c => [c.name, c.parent]));
  const biggest = (a, b) => b.pence - a.pence;
  const ordered = [];
  for (const top of d.categories.filter(c => !c.child).sort(biggest))
    ordered.push(top, ...d.categories.filter(c => c.child && parentOf[c.name] === top.name).sort(biggest));
  ordered.push(...d.categories.filter(c => !ordered.includes(c)));
  header(cats, ['Category', 'This month', 'Last month', 'Budget']);
  for (const c of ordered) {
    const name = el('div', c.name);
    if (c.child) name.style.paddingLeft = '20px';
    const bar = el('div', undefined, 'bar'), fill = el('i');
    const over = c.budget && c.pence > c.budget;
    fill.style.width = Math.max(0, Math.min(100, 100 * c.pence / (c.budget || largest))) + '%';
    if (over) fill.className = 'over';
    bar.append(fill);
    name.append(bar);
    row(cats, [name, num(money(c.pence)), num(money(c.previous), 'muted'),
      num(c.budget ? (over ? 'over by ' + money(c.pence - c.budget) : money(c.budget - c.pence) + ' left') : '', over ? 'over' : '')]);
  }
  if (!ordered.length) row(cats, ['No spending this month.']);
  options($('budgetCategory'),
    d.allCategories.filter(c => !['Income', 'Transfer', 'Gift cards', 'Sent to India'].includes(c)), $('budgetCategory').value);

  $('merchants').replaceChildren();
  if (d.merchants.length) header($('merchants'), ['Payee', 'Spent']);
  for (const m of d.merchants) row($('merchants'), [m.name, num(money(m.pence))]);
  if (!d.merchants.length) row($('merchants'), ['No spending this month.']);

  $('recurring').replaceChildren();
  header($('recurring'), ['Bill', 'Amount', 'Day', 'Last paid']);
  for (const r of d.recurring) {
    const name = el('div', r.name);
    if (r.pence > r.previous) name.append(el('div', 'up from ' + money(r.previous), 'over'));
    row($('recurring'), [name, num(money(r.pence)), num(String(Number(r.last.slice(8)))),
      r.last.startsWith(d.month) ? { text: '✓ this month', cls: 'good' } : { text: r.last, cls: 'muted' }]);
  }
  if (!d.recurring.length) row($('recurring'), ['Needs at least three months of history.']);
  regularPayments(d.regular);
  unusualPayments(d.unusual);

  $('items').replaceChildren();
  $('otherItems').replaceChildren();
  const others = d.items.filter(i => !i.grocery);
  $('otherItemsBox').hidden = !others.length;
  $('otherItemsTitle').textContent = 'From other shops, not groceries (' + others.length + ')';
  for (const i of d.items) {
    const what = el('div', i.name);
    what.append(el('div', i.store + ' · ' + i.quantity + ' bought', 'muted'));
    const change = i.previousUnit === null || i.previousUnit === i.unit ? ''
      : { text: (i.unit > i.previousUnit ? 'up from ' : 'down from ') + money(i.previousUnit), cls: i.unit > i.previousUnit ? 'over' : 'muted' };
    row($(i.grocery ? 'items' : 'otherItems'), [what, num(money(i.pence)), num(money(i.unit) + ' each'), change]);
  }
  if (others.length === d.items.length) row($('items'), ['No grocery receipts for this month.']);

  $('transfers').replaceChildren();
  for (const t of d.transfers) {
    const what = el('div', t.from + ' → ' + t.to);
    what.append(el('div', t.date + ' · ' + t.out + ' / ' + t.in, 'muted'));
    row($('transfers'), [what, num(money(t.pence))]);
  }
  if (!d.transfers.length) row($('transfers'), ['None matched this month.']);

  const chosen = $('child').value;
  $('child').replaceChildren(...d.spendCategories.map(c =>
    new Option(c.parent ? c.name + ' (under ' + c.parent + ')' : c.name, c.name, false, c.name === chosen)));

  $('imports').replaceChildren();
  for (const i of d.imports) {
    const what = el('div', i.file || i.kind);
    what.append(el('div', [i.account, i.rows + ' added', i.at.replace('T', ' ')].filter(Boolean).join(' · '), 'muted'));
    row($('imports'), [what]);
  }
  if (!d.imports.length) row($('imports'), ['Files imported from now on are listed here.']);

  $('rules').replaceChildren();
  for (const r of d.rules) {
    const text = el('input'), category = el('select');
    text.value = r.keyword;
    text.setAttribute('aria-label', 'Matching text');
    options(category, d.allCategories, r.category);
    category.setAttribute('aria-label', 'Category for ' + r.keyword);
    const change = async (url, body, done) => {
      try {
        await post(url, body);
        await load();
        $('ruleStatus').textContent = done;
      } catch (e) { $('ruleStatus').textContent = e.message; }
    };
    const keep = el('button', 'Save'), remove = el('button', 'Remove');
    keep.onclick = () => change('/api/rule', { old: r.keyword, keyword: text.value, category: category.value }, 'Rule saved.');
    remove.onclick = () => change('/api/rule/delete', { keyword: r.keyword }, 'Rule removed.');
    row($('rules'), [text, category, keep, remove]);
  }
  if (!d.rules.length) row($('rules'), ['None yet.']);

  $('categoryList').replaceChildren(...d.allCategories.map(c => new Option(c)));
  const keepChoice = (select, first, values) => {
    const chosen = select.value;
    select.replaceChildren(new Option(first, ''), ...values.map(v => new Option(v, v, false, v === chosen)));
  };
  keepChoice($('txnCategory'), 'All categories', [...new Set(d.transactions.map(t => t.category))].sort());
  keepChoice($('txnAccount'), 'All accounts', [...new Set(d.transactions.map(t => t.account))].sort());
  latest = d;
  showCountry();
  everything = fetching = null;
  renderTransactions();

  // Things waiting for you, shown as counts on the tabs.
  badge('transactions', d.suspects.length);
  badge('groceries', d.groceries.filter(t => !t.items.length && !t.unknown).length + d.unmatchedBills.length);
  badge('gifts', d.pendingCards.length + d.giftUnlinked.length);
  afterLoad(d);
}

let latest; // the summary as last loaded
let everything = null, fetching = null; // all payments, for searching; read again after a change
function readEverything() {
  const mine = fetching ||= call('/api/payments').then(d => {
    joinParts(d);
    for (const t of d.transactions) t.ordered = d.orders?.[t.id] || [];
    if (fetching !== mine) return; // changed since
    everything = d.transactions;
    fetching = null;
    renderTransactions();
  }).catch(e => { if (fetching === mine) fetching = null; fail(e); });
}
const MOST = 300; // rows drawn for one search
const listed = () => $('txnSearch').value.trim() && everything || latest?.transactions || [];
const longDay = d => new Date(d + 'T12:00').toLocaleDateString('en-GB', { day: 'numeric', month: 'long', year: 'numeric' });
const shortDay = d => new Date(d + 'T12:00').toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
function renderTransactions() {
  const d = latest;
  if (!d) return;
  const words = $('txnSearch').value.trim().toLowerCase(), category = $('txnCategory').value, account = $('txnAccount').value;
  if (words && !everything) readEverything(); // this month's meanwhile
  const everywhere = Boolean(words && everything), sum = words.replace(/^[-+]?[£₹]?/, '').replaceAll(',', '');
  const costs = t => /^\d+(\.\d{0,2})?$/.test(sum) && (Math.abs(t.pence) / 100).toFixed(2).startsWith(sum);
  // Payments that bought a gift card are listed with the cards, or by choosing that category.
  const list = listed().filter(t => (category === 'Gift cards' || t.category !== 'Gift cards' || t.pence > 0) && (!category || t.category === category) && (!account || t.account === account || (t.gift && account === 'Gift card'))
    && ofKind(t)
    && (!words || costs(t) || (t.description + ' ' + t.account + ' ' + t.category + (t.gift ? ' gift card' : '') + (t.refunds || t.refundOf ? ' refunded' : '')
      + t.ordered.map(o => ' ' + o + ' ' + longDay(o) + ' ' + shortDay(o)).join('')).toLowerCase().includes(words)));
  const out = list.filter(t => t.pence < 0 && !isSaving(t)).reduce((s, t) => s - t.counted, 0), into = list.filter(t => t.pence > 0 && !isSaving(t)).reduce((s, t) => s + t.counted, 0);
  const saves = list.filter(isSaving), saved = saves.reduce((s, t) => s - t.pence, 0);
  const cards = d.transactions.filter(t => t.category === 'Gift cards' && t.pence < 0).length;
  $('txnSummary').textContent = (everywhere ? `${list.length} payment${list.length === 1 ? '' : 's'} found, in all dates`
    : `${list.length} of ${d.transactions.length - (category === 'Gift cards' ? 0 : cards)} payments`) + ` · ${money(out)} out · ${money(into)} in`
    + (saves.length ? ` · ${money(Math.abs(saved))} ${saved < 0 ? 'from' : 'to'} savings` : '')
    + (cards && !everywhere && category !== 'Gift cards' ? ` · ${cards} gift card${cards === 1 ? '' : 's'} bought, under Gift cards` : '');
  $('transactions').replaceChildren();
  if (list.length) {
    header($('transactions'), ['', 'Payment', 'Category', 'Amount']);
    $('transactions').querySelectorAll('th:nth-child(2), th:nth-child(3)').forEach(h => h.className = '');
  }
  let day = null;
  for (const t of list.slice(0, MOST)) {
    if (t.date !== day) {
      day = t.date;
      row($('transactions'), [dayLabel(day) + (everywhere && day.slice(0, 4) !== iso(new Date()).slice(0, 4) ? ' ' + day.slice(0, 4) : '')]);
      $('transactions').rows[$('transactions').rows.length - 1].className = 'day';
    }
    const box = el('input');
    box.value = t.category;
    box.maxLength = 40;
    box.setAttribute('list', 'categoryList');
    box.setAttribute('aria-label', 'Category for ' + t.description);
    // The list only offers names matching the box, so empty it while choosing.
    box.onfocus = () => { box.placeholder = box.value; box.value = ''; };
    box.onblur = () => { if (!box.value.trim()) box.value = t.category; };
    box.onchange = async () => {
      const category = box.value.trim();
      if (!category || category === t.category) return;
      try {
        const r = await post('/api/category', { id: t.id, category, similar: $('similar').checked });
        await load();
        $('changed').textContent = 'Saved as ' + r.category + '.' + (r.keyword
          ? ` ${r.others} other payments moved. New payments containing "${r.keyword}" will join them.`
          : ' Only this payment was changed.');
        // Moving similar payments can replace your earlier rules, which cannot be put back exactly, so no Undo then.
        toast('Moved to ' + r.category + '.', false, r.keyword ? null : async () => {
          $('changed').textContent = '';
          await undoTo([{ id: t.id, category: t.category }])();
        });
      } catch (e) { $('changed').textContent = e.message; box.value = t.category; }
    };
    const what = el('div', t.description);
    const how = t.manual ? 'set by you' : t.matched ? 'matched transfer' : 'predicted';
    const small = el('div', t.date + ' · ' + t.account + ' · ' + how, 'muted'), back = refundLinks(t);
    what.append(small);
    if (t.ordered.length) what.append(el('div', 'Ordered ' + t.ordered.map(longDay).join(' and '), 'muted'));
    if (t.gift) what.append(el('div', money(t.gift.value) + ' by gift card' + (t.gift.card ? ' (' + t.gift.card + ')' : '')
      + ' + ' + money(-t.gift.rest) + (t.account === 'Awaiting statement' ? ' awaiting its statement'
        : t.account === 'Gift card' ? ' by another gift card' : ' by ' + t.account), 'muted'));
    if (t.dated || t.listed) what.append(billLinks(t));
    if (t.refunds || t.refundOf) what.append(back);
    else if (back.children.length) {
      back.style.display = 'inline';
      small.append(' · ', back);
    }
    if (trips.trips.length && t.pence < 0 && !t.matched) what.append(tripPick(t));
    const tick = el('input');
    tick.type = 'checkbox';
    tick.setAttribute('aria-label', 'Pick ' + t.description + ', ' + t.date);
    row($('transactions'), [tick, what, box, num(money(t.pence), isSaving(t) ? 'saving' : !t.counted && t.pence ? 'muted' : t.pence > 0 ? 'good' : '')]);
    const line = $('transactions').rows[$('transactions').rows.length - 1];
    line.dataset.id = t.id;
    line.onmousedown = e => { if (e.shiftKey) e.preventDefault(); }; // no text selection while picking
    line.onclick = e => { if (e.target === tick || (e.shiftKey && e.target !== box)) pick(t.id, e.shiftKey); };
    // By finger: right picks the payment, left opens its category.
    swipes(line, () => pick(t.id, false), () => box.focus());
  }
  if (list.length > MOST) row($('transactions'), [`The newest ${MOST} are shown. Type more to narrow them down.`]);
  if (!d.transactions.length && !words) row($('transactions'), ['Nothing imported for this month. Use the Import page to add a statement.']);
  else if (!list.length) row($('transactions'), ['No payments match the search.']);
  // Ordered this month and paid in another: listed there, on the bank's date.
  if (d.orderedIn?.length && !category && !account && !words) {
    const note = el('div', 'Ordered this month, listed on the day the bank took the money:', 'muted');
    for (const o of d.orderedIn) {
      const b = el('button', o.description + ' ' + money(-o.pence) + ', ordered ' + o.dates.split(',').map(shortDay).join(' and ') + ', paid ' + shortDay(o.date));
      b.type = 'button';
      b.className = 'link';
      b.onclick = () => { $('month').value = o.month; $('month').onchange(); };
      note.append(el('div'));
      note.lastChild.append(b);
    }
    row($('transactions'), [note]);
  }
  showPicked();
}
$('txnSearch').oninput = renderTransactions;
$('txnCategory').onchange = renderTransactions;
$('txnAccount').onchange = renderTransactions;

$('review').onclick = async () => {
  const month = $('month').value, advice = $('advice');
  advice.replaceChildren(el('p', 'Reviewing ' + month + '…', 'muted'));
  $('review').disabled = true;
  try {
    const a = await post('/api/advice', { month });
    const table = el('table');
    for (const f of a.facts) {
      const what = el('div', f.text);
      if (f.tip) what.append(el('div', '💡 ' + f.tip, 'good'));
      row(table, [what, num(f.extra ? money(f.extra) + ' extra' : '', 'over')]);
    }
    advice.replaceChildren(el('h2', 'Review of ' + a.month), el('p', a.overview), table, el('p', a.note, 'muted'));
  } catch (e) { advice.replaceChildren(el('p', e.message, 'over')); }
  $('review').disabled = false;
};
$('month').onchange = () => { $('advice').replaceChildren(); load().catch(fail); };
$('account').onchange = () => { $('flip').checked = false; };
$('import').onclick = async () => {
  const file = $('file').files[0];
  $('status').textContent = file ? '' : 'Choose a CSV file first.';
  if (!file) return fail(new Error('Choose a CSV file first.'));
  $('import').disabled = true;
  try {
    const q = new URLSearchParams({ account: $('account').value, flip: $('flip').checked, file: file.name });
    const r = await call('/api/import?' + q, { method: 'POST', body: await file.text() });
    $('status').textContent = `${file.name}: read ${r.read} rows, added ${r.added} new.`;
    toast(`Imported ${r.added} new transactions.`);
    $('file').value = '';
    await load('');
  } catch (e) { $('status').textContent = e.message; fail(e); }
  $('import').disabled = false;
};
$('ask').onsubmit = async event => {
  event.preventDefault();
  const answer = $('answer'), button = $('ask').querySelector('button');
  if (!$('question').value.trim()) {
    answer.replaceChildren(el('p', 'Type a question first.', 'over'));
    return $('question').focus();
  }
  answer.replaceChildren(el('p', 'Thinking…', 'muted'));
  button.disabled = true;
  try {
    const a = await post('/api/ask', { question: $('question').value });
    if (a.text) { // a cloud model's answer, in words
      answer.replaceChildren(el('p', a.text), el('p', 'By ' + a.by + '. It can only look things up, so nothing was changed.', 'muted'));
      button.disabled = false;
      return;
    }
    const q = a.query;
    // Show how the question was read, so a wrong reading is easy to spot.
    const read = [
      q.received ? 'money in' : 'spending',
      (q.from || 'start') + ' to ' + (q.to || 'today'),
      ...q.categories, ...q.words.map(w => 'containing "' + w + '"'), ...q.accounts];
    const table = el('table');
    for (const g of a.groups) row(table, [g.name, num(money(g.pence))]);
    const list = el('table');
    for (const t of a.transactions) row(list, [t.date, t.description, t.account, num(money(-t.pence * (q.received ? -1 : 1)))]);
    for (const i of a.items) row(list, [i.date, i.name + ' × ' + i.quantity, i.store + ' receipt', num(money(i.pence))]);
    const details = el('details');
    details.append(el('summary', 'Show matching entries'), list);
    answer.replaceChildren(el('div', money(a.total), 'big'),
      el('div', a.count + ' payments · ' + read.join(' · '), 'muted'), table, details);
  } catch (e) { answer.replaceChildren(el('p', e.message, 'over')); }
  button.disabled = false;
};
$('importStatements').onclick =async () => {
  const results = $('statementResults');
  results.replaceChildren();
  if (!$('statements').files.length) {
    results.append(el('li', 'Choose one or more PDFs first.', 'over'));
    return fail(new Error('Choose one or more PDFs first.'));
  }
  $('importStatements').disabled = true;
  let added = 0, failed = 0;
  const files = [...$('statements').files], lines = files.map(f => el('li'));
  const mark = (line, status, text, cls = 'muted') => { line.className = cls; line.replaceChildren(el('span', status, 'pill'), text); };
  files.forEach((f, i) => mark(lines[i], 'WAITING', f.name));
  results.append(...lines);
  for (const [i, file] of files.entries()) {
    const line = lines[i];
    mark(line, 'READING', file.name);
    let password = null, answer = {};
    for (;;) {
      try {
        const headers = password === null ? {} : { 'X-Pdf-Password': encodeURIComponent(password) };
        if (Object.keys(answer).length) headers['X-Layout'] = encodeURIComponent(JSON.stringify(answer));
        const r = await call('/api/statement?file=' + encodeURIComponent(file.name), { method: 'POST', body: file, headers });
        if (r.learn) {
          mark(line, 'NEW KIND', file.name);
          const said = await askLayout(file, r);
          if (said) { answer = { ...answer, ...said, shape: r.shape }; mark(line, 'READING', file.name); continue; }
          mark(line, 'SKIPPED', `${file.name}: skipped.`);
          break;
        }
        added += r.added;
        const where = r.country !== country ? ` (${r.country === 'in' ? 'India' : 'UK'})` : '';
        mark(line, 'DONE', `${file.name} (${r.account}${where}): read ${r.read} rows, added ${r.added} new.`, 'good');
        if (r.learned && r.added) {
          const undo = el('button', 'Undo');
          undo.onclick = async () => {
            if (!confirm(`Remove the ${r.added} payments this file added?`)) return;
            try { await call('/api/import/undo?country=' + r.country, { method: 'POST', body: JSON.stringify({ id: r.import }) });
              mark(line, 'UNDONE', file.name); await load(''); } catch (e) { fail(e); }
          };
          line.append(' ', undo);
        }
      } catch (e) {
        if (e.data && e.data.balances) {
          const said = await askLayout(file, null, e.message);
          if (said) { answer = { ...answer, ...said }; continue; }
          mark(line, 'SKIPPED', `${file.name}: skipped.`);
        } else if (e.data && e.data.password) {
          mark(line, 'NEEDS PASSWORD', file.name);
          password = await askPassword(file, password !== null);
          mark(line, 'READING', file.name);
          if (password !== null) continue;
          mark(line, 'SKIPPED', `${file.name}: skipped, no password given.`);
        } else { failed++; mark(line, 'FAILED', `${file.name}: ${e.message}`, 'over'); }
      }
      break;
    }
    password = null;
  }
  toast(`Added ${added} new transactions` + (failed ? `; ${failed} files could not be imported.` : '.'), failed > 0);
  $('statements').value = '';
  $('importStatements').disabled = false;
  await load('').catch(fail);
};
$('importReceipt').onclick =async () => {
  const file = $('receiptFile').files[0];
  $('receiptStatus').textContent = file ? '' : 'Choose a receipt file first.';
  if (!file) return fail(new Error('Choose a receipt file first.'));
  try {
    const r = await call('/api/receipts?' + new URLSearchParams({ type: $('receiptType').value, file: file.name }), { method: 'POST', body: await file.text() });
    $('receiptStatus').textContent = `${file.name}: read ${r.read} items, added ${r.added} new.`;
    toast(`Imported ${r.added} new receipt items.`);
    $('receiptFile').value = '';
    await load('');
  } catch (e) { $('receiptStatus').textContent = e.message; fail(e); }
};
$('group').onclick = async () => {
  try {
    await post('/api/category/parent', { category: $('child').value, parent: $('parent').value });
    $('grouped').textContent = 'Saved.';
    $('parent').value = '';
    await load();
  } catch (e) { $('grouped').textContent = e.message; }
};
$('budget').onclick =async () => {
  const pounds = Number($('budgetAmount').value);
  if ($('budgetAmount').value === '') return fail(new Error('Enter a budget amount.'));
  try {
    await post('/api/budget', { category: $('budgetCategory').value, pence: Math.round(pounds * 100) });
    toast(pounds ? `Budget for ${$('budgetCategory').value} set to ${money(Math.round(pounds * 100))} a month.` : 'Budget removed.');
    $('budgetAmount').value = '';
    await load();
  } catch (e) { fail(e); }
};
$('country').onchange = () => {
  clearPicked();
  country = COUNTRIES[$('country').value] ? $('country').value : 'uk';
  remember('country', country);
  showCountry();
  load('').catch(fail);
};
// ---- hiding amounts: money() gives dots while it is on, so nothing shown or copied has the figure in it
function showEye() {
  document.body.classList.toggle('private', amountsHidden);
  $('eye').setAttribute('aria-pressed', String(amountsHidden));
  $('eye').setAttribute('aria-label', amountsHidden ? 'Show amounts' : 'Hide amounts');
  $('eye').title = amountsHidden ? 'Show amounts' : 'Hide amounts';
  $('eyeSlash').style.display = amountsHidden ? '' : 'none';
  $('hideAmounts').checked = amountsHidden;
}
async function setHidden(hide) {
  amountsHidden = hide;
  remember('hidden', hide ? '1' : '');
  showEye();
  // The page stays blurred until every figure on it has been drawn again as dots.
  document.body.classList.toggle('hiding', hide);
  clearTimeout(toastTimer);
  $('toast').className = '';
  try { await load(); document.body.classList.remove('hiding'); } catch (e) { fail(e); }
}
$('eye').onclick = () => setHidden(!amountsHidden);
$('hideAmounts').onchange = () => setHidden($('hideAmounts').checked);

// ---- the bell: what is waiting for you, worked out afresh on every load. Nothing about it is saved.
const seen = new Set(), dropped = new Set();
let notices = [];
function collectNotices(d) {
  const list = [], add = (key, text, detail, tab) => list.push({ key: country + '|' + key, text, detail, tab });
  const many = (n, one, more) => n + ' ' + (n === 1 ? one : more);
  for (const r of d.reminders) add('reminder|' + r.text, r.text, 'Reminder', 'groceries');
  for (const c of d.categories.filter(c => c.budget && c.pence > c.budget))
    add('over|' + d.month + '|' + c.name, c.name + ' is over budget', 'by ' + money(c.pence - c.budget) + ' in ' + $('monthTitle').textContent, 'spending');
  for (const t of trips.trips.filter(t => t.budget && t.spent >= 0.9 * t.budget))
    add('trip|' + t.id + '|' + (t.spent > t.budget), t.name + (t.spent > t.budget ? ' is over its budget' : ' has nearly used its budget'),
      t.spent > t.budget ? 'by ' + money(t.spent - t.budget) : money(t.budget - t.spent) + ' left', 'trips');
  if (d.suspects.length) add('suspects|' + d.suspects.map(s => s.id), many(d.suspects.length, 'possible transfer', 'possible transfers') + ' to check', 'Transactions', 'transactions');
  const odd = d.unusual.repeats.length + d.unusual.large.length;
  if (odd) add('unusual|' + d.unusual.to + '|' + odd, many(odd, 'payment', 'payments') + ' worth a second look', 'Possible double charges or unusually large', 'transactions');
  const late = d.regular.due.filter(p => p.late);
  if (late.length) add('late|' + late.map(p => p.name), many(late.length, 'regular payment', 'regular payments') + ' later than usual', late.map(p => p.name).join(', '), 'spending');
  if (d.unmatchedBills.length) add('bills|' + d.unmatchedBills.map(b => b.id), many(d.unmatchedBills.length, 'bill', 'bills') + ' not matched to a payment', 'Groceries', 'groceries');
  if (d.giftUnlinked.length) add('gifts|' + d.giftUnlinked.map(g => g.id), many(d.giftUnlinked.length, 'gift card payment', 'gift card payments') + ' to link to a card', 'Gift cards', 'gifts');
  notices = list;
  showNotices();
}
function showNotices() {
  const list = notices.filter(n => !dropped.has(n.key)), unread = list.filter(n => !seen.has(n.key)).length;
  $('bellCount').hidden = !unread;
  $('bellCount').textContent = unread;
  $('bell').setAttribute('aria-label', 'Notifications' + (unread ? ', ' + unread + ' unread' : ''));
  $('notices').replaceChildren(...list.map(n => {
    const card = el('div', undefined, 'notice' + (seen.has(n.key) ? '' : ' unread'));
    const open = el('button', n.text, 'open'), drop = el('button', '✕', 'drop');
    open.append(el('div', n.detail, 'muted'));
    open.onclick = () => { seen.add(n.key); showNotices(); drawer(false); showTab(n.tab); scrollTo(0, 0); };
    drop.setAttribute('aria-label', 'Dismiss: ' + n.text);
    const dismiss = () => { dropped.add(n.key); showNotices(); };
    drop.onclick = dismiss;
    card.append(open, drop);
    swipes(card, dismiss, dismiss);
    return card;
  }));
  if (!list.length) $('notices').append(el('p', 'All clear. Nothing needs you.', 'muted'));
}
function drawer(open) {
  $('drawer').classList.toggle('open', open);
  $('bell').setAttribute('aria-expanded', String(open));
  (open ? $('drawerClose') : $('bell')).focus();
}
$('bell').onclick = () => drawer(!$('drawer').classList.contains('open'));
$('drawerClose').onclick = () => drawer(false);
$('readAll').onclick = () => { notices.forEach(n => seen.add(n.key)); showNotices(); };
document.addEventListener('pointerdown', e => {
  if ($('drawer').classList.contains('open') && !e.target.closest('#drawer, #bell')) drawer(false);
});

// ---- sideways swipes by finger or pen; a mouse still selects text as usual
function swipes(row, right, left) {
  let x = null, y = 0, moved = 0;
  const end = act => {
    if (x === null) return;
    const by = moved;
    x = null;
    moved = 0;
    row.style.transform = '';
    if (act && Math.abs(by) > 80) (by > 0 ? right : left)();
  };
  row.addEventListener('pointerdown', e => {
    if (e.pointerType === 'mouse' || e.target.closest('input, select')) return;
    [x, y, moved] = [e.clientX, e.clientY, 0];
  });
  row.addEventListener('pointermove', e => {
    if (x === null) return;
    const across = e.clientX - x;
    if (Math.abs(across) < 12 || Math.abs(across) < Math.abs(e.clientY - y)) return;
    moved = across;
    row.style.transform = `translateX(${Math.max(-120, Math.min(120, across))}px)`;
  });
  row.addEventListener('pointerup', () => end(true));
  row.addEventListener('pointercancel', () => end(false));
}

// ---- picking several payments, to file them together
const picked = new Set();
let lastPicked = null;
function pick(id, range) {
  const ids = [...$('transactions').querySelectorAll('tr[data-id]')].map(r => r.dataset.id);
  const from = ids.indexOf(lastPicked), to = ids.indexOf(id);
  if (range && from >= 0) for (const i of ids.slice(Math.min(from, to), Math.max(from, to) + 1)) picked.add(i);
  else if (!picked.delete(id)) picked.add(id);
  lastPicked = id;
  showPicked();
}
function showPicked() {
  const list = listed().filter(t => picked.has(t.id));
  picked.clear();
  list.forEach(t => picked.add(t.id));
  for (const r of $('transactions').querySelectorAll('tr[data-id]')) {
    r.classList.toggle('picked', picked.has(r.dataset.id));
    r.querySelector('input[type=checkbox]').checked = picked.has(r.dataset.id);
  }
  $('bulk').hidden = !list.length;
  $('bulkText').textContent = list.length + ' selected · ' + money(list.reduce((sum, t) => sum + t.pence, 0));
}
const clearPicked = () => { picked.clear(); lastPicked = null; showPicked(); };
$('bulkClear').onclick = clearPicked;

// Files each payment on its own, without making rules. Gives back how many were saved.
async function fileAll(list) {
  let done = 0, problem = null;
  for (const t of list)
    try { await post('/api/category', { id: t.id, category: t.category }); done++; }
    catch (e) { problem = e; break; }
  await load().catch(fail);
  if (problem) fail(new Error(`Changed ${done} of ${list.length}, then: ${problem.message}`));
  return problem ? null : done;
}
const undoTo = before => () => fileAll(before).then(n => n !== null && toast('Put back.'));
$('bulkApply').onclick = async () => {
  const category = $('bulkCategory').value.trim();
  if (!category) return fail(new Error('Choose a category first.'));
  const before = listed().filter(t => picked.has(t.id) && t.category !== category).map(t => ({ id: t.id, category: t.category }));
  $('bulkApply').disabled = true;
  const n = await fileAll(before.map(t => ({ id: t.id, category })));
  $('bulkApply').disabled = false;
  if (n === null) return;
  $('bulkCategory').value = '';
  clearPicked();
  toast(n + (n === 1 ? ' payment' : ' payments') + ' moved to ' + category + '.', false, n ? undoTo(before) : null);
};

// ---- All, debits, credits, savings (neither of those) or recurring
let kind = 'all';
document.querySelectorAll('#txnKind button').forEach(b => b.onclick = () => {
  kind = b.dataset.kind;
  document.querySelectorAll('#txnKind button').forEach(o => o.setAttribute('aria-pressed', String(o === b)));
  renderTransactions();
});
const isSaving = t => t.category === 'Savings';
const ofKind = t => kind === 'debits' ? t.pence < 0 && !isSaving(t) : kind === 'credits' ? t.pence > 0 && !isSaving(t) : kind === 'savings' ? isSaving(t)
  : kind === 'recurring' ? latest.recurring.some(r => r.name === t.description) : true;
function dayLabel(date) {
  const now = new Date(), before = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1);
  return date === iso(now) ? 'TODAY' : date === iso(before) ? 'YESTERDAY'
    : new Date(date + 'T12:00').toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short' }).replace(',', '').toUpperCase();
}

// ---- Ctrl+K: go anywhere, or search and ask from one box
function commands(typed) {
  const go = Object.entries(TITLES).map(([tab, name]) => ({ text: 'Go to ' + name, hint: 'Page', run: () => { showTab(tab); scrollTo(0, 0); } }));
  const list = [...go,
    { text: amountsHidden ? 'Show amounts' : 'Hide amounts', hint: 'Privacy', run: () => setHidden(!amountsHidden) },
    { text: 'Switch light or dark', hint: 'Look', run: () => $('theme').click() },
    { text: 'Notifications', hint: 'Bell', run: () => drawer(true) },
    { text: 'Settings', hint: 'Gear', run: () => $('gear').click() },
    { text: 'Choose statements to import', hint: 'Import', run: () => { showTab('import'); $('statements').focus(); } },
    { text: country === 'uk' ? 'Switch to India' : 'Switch to UK', hint: 'Country',
      run: () => { $('country').value = country === 'uk' ? 'in' : 'uk'; $('country').onchange(); } },
    ...[...$('month').options].map(o => ({ text: 'Show ' + o.text, hint: 'Month', run: () => { $('month').value = o.value; $('month').onchange(); } }))];
  const words = typed.toLowerCase().split(/\s+/).filter(Boolean);
  const hits = list.filter(c => words.every(w => (c.text + ' ' + c.hint).toLowerCase().includes(w))).slice(0, 9);
  if (typed) hits.push(
    { text: 'Search payments for “' + typed + '”', hint: 'Transactions', run: () => { showTab('transactions'); $('txnSearch').value = typed; renderTransactions(); } },
    { text: 'Ask: ' + typed, hint: 'Model on this laptop', run: () => { showTab('insights'); $('question').value = typed; $('ask').requestSubmit(); } });
  return hits;
}
let hits = [], at = 0;
function showFound() {
  $('found').replaceChildren(...hits.map((c, i) => {
    const b = el('button', c.text);
    b.type = 'button';
    b.setAttribute('role', 'option');
    b.setAttribute('aria-selected', String(i === at));
    b.append(el('small', c.hint));
    b.onclick = () => run(i);
    return b;
  }));
  $('found').children[at]?.scrollIntoView({ block: 'nearest' });
}
function run(i) { const c = hits[i]; $('finder').close(); c?.run(); }
function openFinder() {
  if (document.querySelector('dialog[open]')) return;
  $('findText').value = '';
  $('findText').oninput();
  $('finder').showModal();
}
$('findText').oninput = () => { hits = commands($('findText').value.trim()); at = 0; showFound(); };
$('findText').onkeydown = e => {
  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
    e.preventDefault();
    at = (at + (e.key === 'ArrowDown' ? 1 : hits.length - 1)) % Math.max(1, hits.length);
    showFound();
  } else if (e.key === 'Enter') { e.preventDefault(); run(at); }
};
$('findOpen').onclick = openFinder;
addEventListener('keydown', e => {
  if ((e.ctrlKey || e.metaKey) && !e.shiftKey && !e.altKey && e.key.toLowerCase() === 'k') { e.preventDefault(); openFinder(); }
  else if (e.key === 'Escape' && !document.querySelector('dialog[open]')) {
    if ($('drawer').classList.contains('open')) drawer(false);
    else if (inline) inline.close();
    else if (picked.size) clearPicked();
  }
});

// ---- settings
function showLook() {
  const now = document.documentElement.dataset.theme || '';
  document.querySelectorAll('#look button').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.look === now)));
}
document.querySelectorAll('#look button').forEach(b => b.onclick = () => {
  if (b.dataset.look) document.documentElement.dataset.theme = b.dataset.look;
  else delete document.documentElement.dataset.theme;
  remember('theme', b.dataset.look);
  showLook();
});
$('firstImport').onclick = () => { showTab('import'); scrollTo(0, 0); $('statements').focus(); };
$('firstRestore').onclick = () => { $('gear').click(); $('backupPassword').focus(); $('backupResult').textContent = 'Type the backup\'s password, then choose Restore a backup.'; };
$('backupForm').onsubmit = async e => {
  e.preventDefault();
  const say = (text, bad) => { $('backupResult').textContent = text; $('backupResult').className = bad ? 'over' : 'hint'; };
  if (!$('backupPassword').value) { $('backupPassword').focus(); return say('Choose a password for the backup first.', true); }
  $('backupMake').disabled = true;
  say('Making the backup…');
  try {
    const r = await fetch('/api/backup?country=' + country, { method: 'POST', body: JSON.stringify({ password: $('backupPassword').value }), headers: { 'X-Spend': '1' } });
    if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || 'The backup could not be made.');
    const a = el('a');
    a.href = URL.createObjectURL(await r.blob());
    a.download = 'money-tracker-laptop-' + iso(new Date()) + '.mtbackup';
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 60000);
    $('backupPassword').value = '';
    say('Saved to your downloads as ' + a.download + '.');
  } catch (error) { say(error.message, true); }
  $('backupMake').disabled = false;
};
$('backupOpen').onclick = () => {
  if ($('backupPassword').value) return $('backupFile').click();
  $('backupPassword').focus();
  $('backupResult').textContent = 'Type the backup\'s password first.';
  $('backupResult').className = 'over';
};
$('backupFile').onchange = async () => {
  const file = $('backupFile').files[0];
  if (!file || !confirm('Replace everything on this laptop with what is in ' + file.name + '? What is here now is kept in a file beside your data.')) { $('backupFile').value = ''; return; }
  try {
    await call('/api/restore', { method: 'POST', body: file, headers: { 'X-Backup-Password': encodeURIComponent($('backupPassword').value) } });
    $('backupResult').textContent = 'Restored.';
    $('backupResult').className = 'hint';
    $('backupPassword').value = '';
    await load('');
  } catch (e) { $('backupResult').textContent = e.message; $('backupResult').className = 'over'; }
  $('backupFile').value = '';
};
$('gear').onclick = () => { showLook(); showModels().catch(fail); $('settings').showModal(); };

// ---- which model reads unclear bills and answers questions
let modelView;
async function showModels() {
  modelView = await call('/api/models');
  $('modelProvider').replaceChildren(...modelView.providers.map(p => new Option(p.label, p.code)));
  $('modelProvider').value = modelView.provider;
  $('modelBills').checked = modelView.bills;
  $('modelQuestions').checked = modelView.questions;
  $('modelLayouts').checked = modelView.layouts;
  $('modelResult').textContent = '';
  const cloud = modelView.provider !== 'local';
  $('askedOf').textContent = cloud && modelView.questions
    ? 'Answered by ' + modelView.providers.find(p => p.code === modelView.provider).label + '. Your question and the payments it looks up are sent over the internet.'
    : cloud ? 'Questions are turned off for the cloud model. Turn them on in Settings.'
    : 'Answered with the model on this laptop. Nothing is sent over the internet.';
  $('modelUse').hidden = !modelView.use.length;
  $('modelUseTable').replaceChildren();
  row($('modelUseTable'), ['Model', 'For', 'Times', 'Failed', 'Seconds', 'Tokens']);
  for (const u of modelView.use)
    row($('modelUseTable'), [u.model, { bill: 'Bills', statement: 'New statements' }[u.kind] || 'Questions', num(String(u.requests)), num(String(u.failed)), num((u.ms / 1000).toFixed(1)), num((u.in + u.out).toLocaleString())]);
  await showProvider();
}
async function showProvider() {
  const p = modelView.providers.find(x => x.code === $('modelProvider').value), cloud = p.code !== 'local';
  $('cloudBox').hidden = !cloud;
  $('modelKey').value = '';
  $('modelKey').placeholder = p.hasKey ? 'A key is saved' : 'Paste your key';
  $('modelKeyForget').hidden = !p.hasKey;
  const chosen = p.code === modelView.provider;
  // A cloud model starts with nothing allowed: you tick what it may do.
  $('modelBills').checked = chosen && modelView.bills;
  $('modelQuestions').checked = chosen && modelView.questions;
  $('modelLayouts').checked = chosen && modelView.layouts;
  $('modelName').replaceChildren(modelView.model && chosen ? new Option(modelView.model) : new Option(p.hasKey ? 'Loading…' : 'Save a key first', ''));
  if (!cloud || !p.hasKey) return;
  try { fillModels((await post('/api/models/list', { provider: p.code })).models); }
  catch (e) { $('modelResult').textContent = e.message; }
}
function fillModels(names) {
  const kept = $('modelName').value;
  $('modelName').replaceChildren(new Option('Choose a model', ''), ...names.map(n => new Option(n)));
  $('modelName').value = names.includes(kept) ? kept : '';
}
$('modelProvider').onchange = () => { $('modelResult').textContent = ''; showProvider(); };
$('modelKeySave').onclick = async () => {
  if (!$('modelKey').value.trim()) return void ($('modelResult').textContent = 'Paste your key first.');
  $('modelResult').textContent = 'Checking the key…';
  try {
    const names = (await post('/api/models/key', { provider: $('modelProvider').value, key: $('modelKey').value })).models;
    modelView.providers.find(p => p.code === $('modelProvider').value).hasKey = true;
    $('modelKey').value = '';
    $('modelKey').placeholder = 'A key is saved';
    $('modelKeyForget').hidden = false;
    fillModels(names);
    $('modelResult').textContent = 'Key saved on this laptop. Choose a model and what it may do, then Save.';
  } catch (e) { $('modelResult').textContent = e.message; }
};
$('modelKeyForget').onclick = async () => {
  try { await post('/api/models/forget', { provider: $('modelProvider').value }); await showModels(); $('modelResult').textContent = 'Key deleted from this laptop.'; }
  catch (e) { $('modelResult').textContent = e.message; }
};
$('modelSave').onclick = async () => {
  const local = $('modelProvider').value === 'local';
  try {
    await post('/api/models', { provider: $('modelProvider').value, model: $('modelName').value, bills: local || $('modelBills').checked, questions: local || $('modelQuestions').checked, layouts: local || $('modelLayouts').checked });
    await showModels();
    $('modelResult').textContent = 'Saved.';
  } catch (e) { $('modelResult').textContent = e.message; }
};
showModels().catch(() => {});
$('settingsClose').onclick = () => $('settings').close();
for (const id of ['settings', 'finder']) $(id).onclick = e => { if (e.target === $(id)) $(id).close(); };

// ---- dropping files anywhere. Statements are read at once; a CSV waits for you to check its account, and
// on the Groceries page PDFs and photos go to the bill reader instead.
let dragDepth = 0;
const hasFiles = e => [...(e.dataTransfer?.types || [])].includes('Files');
const dropOver = () => { dragDepth = 0; $('dropZone').hidden = true; };
addEventListener('dragenter', e => { if (hasFiles(e)) { e.preventDefault(); dragDepth++; $('dropZone').hidden = false; } });
addEventListener('dragover', e => { if (hasFiles(e)) e.preventDefault(); });
addEventListener('dragleave', e => { if (hasFiles(e) && --dragDepth <= 0) dropOver(); });
addEventListener('drop', e => {
  if (!hasFiles(e)) return;
  e.preventDefault();
  dropOver();
  if (!document.querySelector('dialog[open]')) takeFiles([...e.dataTransfer.files]);
});
function takeFiles(files) {
  const put = (id, list) => { const box = new DataTransfer(); list.forEach(f => box.items.add(f)); $(id).files = box.files; };
  const pdfs = files.filter(f => /\.pdf$/i.test(f.name)), photos = files.filter(f => /^image\/(png|jpeg)$/.test(f.type)),
    tables = files.filter(f => /\.(csv|tsv|txt)$/i.test(f.name));
  const onBills = !document.querySelector('[data-panel="groceries"]').hidden, bills = [...photos, ...(onBills ? pdfs : [])];
  const other = files.length - pdfs.length - photos.length - tables.length;
  const skipped = () => other && fail(new Error(other + (other === 1 ? ' file was' : ' files were') + ' skipped: only PDFs, photos and CSVs can be read.'));
  if (!bills.length && !pdfs.length && !tables.length) return skipped();
  if (bills.length) {
    if ($('readBill').disabled) return fail(new Error('Bills are still being read. Drop these again when that is done.'));
    showTab('groceries');
    put('bill', bills);
    $('readBill').click();
  }
  if (pdfs.length && !onBills) {
    if ($('importStatements').disabled) return fail(new Error('Statements are still being read. Drop these again when that is done.'));
    showTab('import');
    put('statements', pdfs);
    $('importStatements').click();
  }
  if (tables.length) {
    showTab('import');
    put('file', tables.slice(0, 1));
    $('import').focus();
    toast('Check the account for ' + tables[0].name + ', then press Import CSV.' + (tables.length > 1 ? ' One CSV at a time.' : ''));
  }
  skipped();
}

function afterLoad(d) {
  const names = key => [...new Set(d[key].map(t => t.description))].sort().map(n => new Option(n));
  $('payeeList').replaceChildren(...names('transactions'));
  showPicked();
  collectNotices(d);
  showLayouts().catch(() => {});
}
showEye();

showCountry();
load().catch(fail);