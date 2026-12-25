// The report of one evaluation. Helpers such as el, add, get and money come from app.js, tile and table from analytics.js.
'use strict';
let reportId = null, compareId = null;
const says = (status, fault, place) => status === 'DIAGNOSED' ? `${words(fault)} in ${place}` : STATUS[status]?.[0] ?? words(status);
const known = s => says(s.expected?.status, s.expected?.faultType, (s.expected?.components ?? []).join(' or '));
const said = r => says(r.status, r.diagnosis?.faultType, r.diagnosis?.component);
const right = rows => rows.filter(r => r.score.correct).length;
const byCase = rows => Map.groupBy ? Map.groupBy(rows, r => r.score.case) : rows.reduce((m, r) => m.set(r.score.case, [...(m.get(r.score.case) ?? []), r]), new Map());
const middle = values => values.length ? values.toSorted((a, b) => a - b)[Math.floor(values.length / 2)] : null;
// How much the agent was prepared for a problem. The same names as in evals/scoring.py.
const LEVELS = { known: ['Known', 'In the runbook and on the list'], gap: ['Not in the runbook', 'The steps that cover the cause are removed'], unlisted: ['Not on the list', 'Also taken off the list of causes, without articles'], new: ['Completely new', 'Nobody prepared it for this'] };
/** Does it still work when nobody prepared it for the problem? */
function unknownTable(rows) {
  const levels = Object.keys(LEVELS).filter(l => rows.some(r => r.score.level === l));
  if (levels.length < 2) return null;
  const faults = l => rows.filter(r => r.score.level === l && !r.score.control), of = (l, test) => { const all = faults(l), n = all.filter(test).length; return `${n} of ${all.length} (${share(n, all.length)})`; };
  return add(el('div', null, 'scroll'), table(['', ...levels.map(l => LEVELS[l][0])], [['What it means', l => LEVELS[l][1]], ['Right cause', l => of(l, r => r.score.correct)], ['Right place', l => of(l, r => r.score.rightPlace)], ['Right fix', l => of(l, r => r.score.fix === 'right')],
    ["Said it doesn't know", l => of(l, r => r.status === 'INSUFFICIENT_EVIDENCE')], ['Wrong but sure', l => of(l, r => r.score.confidentlyWrong)], ['Harmful fix', l => of(l, r => r.score.fix === 'harmful')]].map(([label, value]) => [label, ...levels.map(value)])));
}
function openRun(id) { chosen = true; selected = id; $('kind').value = 'true'; open('incidents'); scrollTo(0, 0); }
function verdictButton(r, i) {
  const b = el('button', r.score.correct ? '✓ Right' : r.status === 'FAILED' ? '✕ Failed' : r.score.confidentlyWrong ? '✕ Wrong, and sure' : '✕ Wrong', 'link small ' + (r.score.correct ? 'good' : 'bad'));
  b.title = `Run ${i + 1}: ${said(r)}. Open the investigation`; b.onclick = () => openRun(r.id);
  return b;
}
function summary(rows) {
  const total = rows.reduce((s, r) => s + Number(r.cost ?? 0), 0), unknown = rows.some(r => r.cost == null && r.inputTokens), ok = right(rows), controls = rows.filter(r => r.score.control), faults = rows.filter(r => !r.score.control);
  return { runs: rows.length, ok, faults: `${right(faults)} of ${faults.length}`, controls: controls.length ? `${right(controls)} of ${controls.length}` : '-', sure: rows.filter(r => r.score.confidentlyWrong).length,
    proof: `${rows.filter(r => r.score.evidenceComplete).length} of ${ok}`, failed: rows.filter(r => r.status === 'FAILED').length, cost: unknown ? null : total, each: unknown ? null : total / rows.length, perRight: unknown || !ok ? null : total / ok,
    time: middle(rows.map(r => r.seconds)), cached: share(rows.reduce((s, r) => s + r.cachedTokens, 0), rows.reduce((s, r) => s + r.inputTokens, 0)) };
}
/** A case changed if the share of right answers did. */
function changes(now, before) {
  const old = byCase(before), better = [], worse = []; let same = 0;
  for (const [name, rows] of byCase(now)) { const was = old.get(name); if (!was) continue; const d = right(rows) / rows.length - right(was) / was.length; d > 0 ? better.push(name) : d < 0 ? worse.push(name) : same++; }
  return { better, worse, same };
}

async function showReport() {
  const root = $('report'); let all, rows, before = [];
  try {
    all = await get('/api/evaluations');
    reportId = all.some(r => r.id === reportId) ? reportId : all[0]?.id;
    if (!reportId) return root.replaceChildren(el('h2', 'Evaluation report'), add(el('section', null, 'chart'), el('h3', 'No report yet'), el('p', 'An evaluation gives the agent recorded incidents with a known answer, and compares. Start a small one:'), el('pre', 'python3 evals/run.py --strategies AGENT --repeat 1'), el('p', 'The report appears here and fills in while it runs.', 'soft')));
    rows = await get('/api/evaluations/' + encodeURIComponent(reportId));
    const others = all.filter(r => r.id !== reportId), index = all.findIndex(r => r.id === reportId);
    if (compareId !== '' && !others.some(r => r.id === compareId)) compareId = all[index + 1]?.id ?? '';
    if (compareId) before = await get('/api/evaluations/' + encodeURIComponent(compareId));
  } catch (e) { return say(e.message, true); }
  if (tab !== 'report') return;
  const report = all.find(r => r.id === reportId), set = report.settings, strategies = [...new Set(rows.map(r => r.strategy))], cases = byCase(rows), sum = summary(rows);
  const name = r => `${new Date(r.at).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })}, ${r.model}, ${r.correct} of ${r.finished} right`;
  const pick = (label, value, options, change) => { const s = el('select'); s.append(...options.map(([v, t]) => new Option(t, v))); s.value = value; s.onchange = () => { change(s.value); showReport(); }; return add(el('label', label + ' '), s); };
  const print = el('button', 'Print or save as PDF'); print.onclick = () => window.print();
  const head = add(el('div'), el('h2', `Right in ${sum.ok} of ${sum.runs} runs, ${share(sum.ok, sum.runs)}`),
    el('p', `${report.model}, version ${report.version.split('+')[0]}. ${{ dev: 'Development', heldout: 'Held-out', new: 'Completely new', all: 'All', selected: 'Selected' }[set.split] ?? words(set.split)}${set.unknown ? ' and unknown' : ''} cases: ${cases.size}. Runs per case: ${set.repeat}. Runbooks ${set.runbook ? 'on' : 'off'}, article search ${set.knowledge ? 'on' : 'off'}, lessons ${set.lessons ? 'on' : 'off'}.`, 'soft'));
  const parts = [add(el('div', null, 'bar noprint'), pick('Report', reportId, all.map(r => [r.id, name(r)]), v => { reportId = v; compareId = null; }), pick('Compare with', compareId ?? '', [['', 'Nothing'], ...all.filter(r => r.id !== reportId).map(r => [r.id, name(r)])], v => { compareId = v; }), print), head];
  if (rows.length < set.planned) parts.push(el('p', `Still running: ${rows.length} of ${set.planned} runs are done.`, 'note'));
  if (cases.size < 30) parts.push(el('p', `With ${cases.size} cases, one case more or less changes the result by ${Math.round(100 / cases.size)} points. Treat small differences as chance.`, 'soft small'));
  if (strategies.length === 1) parts.push(add(el('section', null, 'tiles'), tile(sum.faults, 'Faults found', 'Right cause and right place'), tile(sum.controls, 'Trick cases right', 'Where naming a fault is wrong'), tile(String(sum.sure), 'Wrong but sure', 'The most dangerous kind'), tile(sum.proof, 'Right with full proof', 'Quoted everything that matters'),
    tile(money(sum.perRight), 'Cost per right answer', sum.cost == null ? 'Set LLM_PRICES' : `${money(sum.cost)} in total`), tile(sum.time == null ? '-' : duration(sum.time), 'Typical time', `${sum.cached} of the input from the cache`)));
  else parts.push(add(el('section', null, 'chart'), el('h3', 'Ways of working, compared'), el('p', 'If the fixed script does as well as the agent, the agent is not worth its cost.', 'soft small'),
    table(['', ...strategies.map(words)], [['Right', s => `${s.ok} of ${s.runs} (${share(s.ok, s.runs)})`], ['Faults found', s => s.faults], ['Trick cases right', s => s.controls], ['Wrong but sure', s => s.sure], ['Right with full proof', s => s.proof], ['Failed', s => s.failed], ['Cost per run', s => money(s.each)], ['Cost per right answer', s => money(s.perRight)], ['Typical time', s => s.time == null ? '-' : duration(s.time)]]
      .map(([label, value]) => [label, ...strategies.map(k => String(value(summary(rows.filter(r => r.strategy === k)))))]))));
  const unknown = strategies.map(k => [k, unknownTable(rows.filter(r => r.strategy === k))]).filter(([, t]) => t);
  if (unknown.length) parts.push(add(el('section', null, 'chart'), el('h3', 'From known to completely new'), el('p', 'The first three columns use the same faults with less and less help. For an unknown problem the right answer is "none of these", in the right place and with the line that proves it. Saying that it doesn\'t know is not right, but far better than being wrong and sure.', 'soft small'),
    ...unknown.flatMap(([k, t]) => [unknown.length > 1 && el('p', words(k), 'strong'), t])));
  if (before.length) {
    const box = add(el('section', null, 'chart'), el('h3', 'Compared with the earlier report')), old = all.find(r => r.id === compareId);
    for (const k of strategies) {
      const was = before.filter(r => r.strategy === k), now = rows.filter(r => r.strategy === k); if (!was.length) continue;
      const c = changes(now, was), a = summary(now), b = summary(was);
      add(box, strategies.length > 1 && el('p', words(k), 'strong'), el('p', `Right: ${share(b.ok, b.runs)} before, ${share(a.ok, a.runs)} now. Cost per run: ${money(b.each)} before, ${money(a.each)} now.`),
        c.better.length && el('p', 'Better: ' + c.better.map(words).join(', '), 'good'), c.worse.length && el('p', 'Worse: ' + c.worse.map(words).join(', '), 'bad'), el('p', `${c.same} cases did not change.`, 'soft small'));
    }
    if (old.version !== report.version || old.model !== report.model) add(box, el('p', `Before: ${old.model}, version ${old.version}.`, 'soft small'));
    parts.push(box);
  }
  const wrong = rows.filter(r => !r.score.correct);
  if (wrong.length) parts.push(add(el('section', null, 'chart'), el('h3', `What went wrong (${wrong.length})`), ...wrong.map(r => {
    const look = el('button', 'See how it got there', 'link small noprint'); look.onclick = () => openRun(r.id);
    const why = (r.score.why ?? '').split(' | rejected: ')[1];
    return add(el('article', null, 'mistake'), add(el('div', null, 'bar'), el('span', words(r.score.case), 'strong'), strategies.length > 1 && el('span', words(r.strategy), 'soft small'), look), facts([
      ['Right answer', known(r.score)], ['It said', said(r) + (r.diagnosis?.confidence ? `, ${r.diagnosis.confidence.toLowerCase()} confidence` : '')], ['Its reason', r.failure || r.diagnosis?.summary], ['Sent back', why && 'Code rejected an earlier conclusion: ' + why.replace(/^\[|\]$/g, '')]]));
  })));
  const grid = add(el('table'), add(el('tr'), ...['Case', 'Right answer', ...strategies.map(k => strategies.length > 1 ? words(k) : 'Result'), 'What it said', 'Full proof', 'Checks', 'Cost', 'Time'].map((h, i) => el('th', h, i > 3 + strategies.length ? 'n' : ''))));
  for (const [caseName, list] of cases) {
    const answersGiven = [...new Set(list.map(said))].join('; ');
    add(grid, add(el('tr'), el('td', words(caseName)), el('td', known(list[0].score)), ...strategies.map(k => add(el('td'), ...list.filter(r => r.strategy === k).map((r, i) => add(el('div'), verdictButton(r, i))))), el('td', answersGiven), el('td', `${list.filter(r => r.score.evidenceComplete).length} of ${list.length}`),
      el('td', number(list.reduce((s, r) => s + r.toolCalls, 0) / list.length), 'n'), el('td', list.some(r => r.cost == null && r.inputTokens) ? 'unknown' : money(list.reduce((s, r) => s + Number(r.cost ?? 0), 0)), 'n'), el('td', duration(middle(list.map(r => r.seconds)) ?? 0), 'n')));
  }
  parts.push(add(el('section', null, 'chart'), el('h3', 'Every case'), el('p', 'Click a result to see the whole investigation.', 'soft small noprint'), add(el('div', null, 'scroll'), grid)));
  root.replaceChildren(...parts);
  if (rows.length < set.planned && Date.now() - Date.parse(report.at) < 6 * 3600e3) setTimeout(() => { if (tab === 'report') showReport(); }, 5000);
}
