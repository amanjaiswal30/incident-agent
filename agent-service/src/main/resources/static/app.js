// Everything from the API is inserted as text, never as HTML: logs and messages are untrusted.
'use strict';
let GATEWAY = '', runs = [], approvals = [], selected = null, chosen = false, killOn = false, shown = '', answers = null, tab = 'incidents';
const opened = new Set();
const $ = id => document.getElementById(id);
const el = (tag, text, className) => { const e = document.createElement(tag); if (text != null) e.textContent = text; if (className) e.className = className; return e; };
const add = (parent, ...children) => { parent.append(...children.filter(c => c != null && c !== false && c !== 0)); return parent; };
const words = name => { const t = String(name ?? '').replaceAll('_', ' ').toLowerCase(); return t.charAt(0).toUpperCase() + t.slice(1); };
const number = n => Math.round(n ?? 0).toLocaleString();
const money = n => n == null ? 'unknown' : Number(n) === 0 ? 'free' : '$' + Number(n).toFixed(Number(n) < 0.1 ? 4 : 2);
const time = t => new Date(t).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
const duration = s => s < 1 ? `${Math.round(s * 1000)} ms` : s < 60 ? `${Math.max(0, Math.round(s))} s` : `${Math.floor(s / 60)} min ${Math.round(s % 60)} s`;

// The browser may refuse storage. Then the values have to be typed again after a reload.
const keep = (store, key, value) => { try { if (value === undefined) return store().getItem(key) ?? ''; store().setItem(key, value); } catch { return ''; } };
$('person').value = keep(() => localStorage, 'person');
$('token').value = keep(() => sessionStorage, 'token');
$('person').onchange = () => { keep(() => localStorage, 'person', $('person').value); redraw(); };
$('token').onchange = () => { keep(() => sessionStorage, 'token', $('token').value); redraw(); };

const headers = url => url.startsWith('http') ? ($('token').value ? { 'X-Approver-Token': $('token').value } : {}) : ($('api-token').value ? { Authorization: 'Bearer ' + $('api-token').value } : {});
async function get(url) {
  const r = await fetch(url, { headers: headers(url) });
  if (r.status === 401) throw new Error('Enter the access token to continue.');
  if (r.status === 403) throw new Error('Enter the approver token to see what needs your decision.');
  if (!r.ok) throw new Error(`The service answered HTTP ${r.status}.`);
  return r.json();
}
let clearing = 0;
function say(text, stay) {
  $('message').hidden = !text; $('message').textContent = text ?? '';
  clearTimeout(clearing);
  if (text && !stay) clearing = setTimeout(() => say(), 5000);
}
async function send(method, path, body, done) {
  if (!$('person').value.trim()) { say('Enter your name at the top first. It is stored with the decision.'); $('person').focus(); return false; }
  if (!$('token').value) { say('Enter the approver token at the top first. In the demo it is local-demo.'); $('token').focus(); return false; }
  const r = await fetch(GATEWAY + path, { method, headers: { 'Content-Type': 'application/json', 'X-Approver-Token': $('token').value }, body: JSON.stringify({ ...body, person: $('person').value.trim() }) });
  const text = await r.text();
  let reason = ''; try { reason = JSON.parse(text || '{}').message; } catch { /* not JSON */ }
  say(r.ok ? done : r.status === 403 ? 'That approver token is wrong.' : `Not done: ${reason || 'HTTP ' + r.status}`);
  await refresh();
  return r.ok;
}
$('kill').onclick = () => send('PUT', '/api/kill-switch', { on: !killOn }, killOn ? 'Actions are allowed again.' : 'All actions are blocked.');

// ---------- list, sources, pages ----------
const STATUS = {
  QUEUED: ['Waiting to start', 'soft'], WAITING_FOR_PERMISSION: ['Waiting for permission', 'soft'], RUNNING: ['Investigating', ''],
  DIAGNOSED: ['Cause found', 'good'], NO_FAULT: ['No fault', 'good'], INSUFFICIENT_EVIDENCE: ['Not enough evidence', 'warn'], FAILED: ['Failed', 'bad'], DECLINED: ['Not started', 'warn'] };
const FOLLOW_UP = {
  WAITING_FOR_APPROVAL: ['Fix proposed', ''], VERIFYING: ['Checking the fix', ''], RESOLVED: ['Resolved', 'good'], NOT_RESOLVED: ['Fix did not help', 'bad'],
  NOT_VERIFIED: ['Fix not verified', 'warn'], CLEARED_ALONE: ['Cleared by itself', 'good'], REJECTED: ['Fix rejected', 'warn'], EXPIRED: ['Nobody decided', 'warn'], FAILED: ['Fix failed', 'bad'], UNKNOWN: ['Check the fix by hand', 'bad'] };
const EXPLAIN = {
  VERIFYING: 'The fix ran. The agent is watching whether the alert clears and stays clear.', RESOLVED: 'The alert cleared after the fix and stayed clear.',
  NOT_RESOLVED: 'The alert kept firing after the fix.', NOT_VERIFIED: 'Prometheus did not answer, so nobody knows whether the fix helped. Check by hand.',
  CLEARED_ALONE: 'The alert cleared before anyone approved the fix, so it was not needed.', REJECTED: 'A person rejected the fix. The agent does not propose another one.',
  EXPIRED: 'Nobody decided within 10 minutes, so the fix did not run.', FAILED: 'The fix could not be run.', UNKNOWN: 'The connection dropped while the fix ran, so it may or may not have happened. Check by hand.' };
const title = run => run.alert.annotations?.summary ?? run.alert.labels?.alertname ?? 'Alert';
const pendingFor = run => approvals.filter(a => a.status === 'PENDING' && Date.parse(a.expiresAt) > Date.now() && (a.investigationId === run.id || a.tool === 'page_team' && a.investigationId === run.incident));

function showList() {
  if (!runs.length) return $('list').replaceChildren(el('p', $('kind').value === 'true' ? 'No evaluation runs yet. Start some with: python3 evals/run.py' : 'No incidents yet. Break something: python3 faults/faults.py inject poison_message', 'soft small'));
  $('list').replaceChildren(...runs.map(run => {
    const item = el('button', null, 'item'), [label, tone] = FOLLOW_UP[run.followUp] ?? STATUS[run.status] ?? [words(run.status), ''];
    item.setAttribute('aria-current', run.id === selected);
    add(item, el('div', title(run)), pendingFor(run).length ? el('div', 'Needs your decision', 'needs small') : el('div', label + (run.degraded ? ', degraded' : ''), tone + ' small'),
      el('div', [run.diagnosis?.faultType && words(run.diagnosis.faultType), run.round > 1 && `round ${run.round}`, new Date(run.startedAt).toLocaleString([], { dateStyle: 'short', timeStyle: 'short' })].filter(Boolean).join(', '), 'soft small'));
    item.onclick = () => { selected = run.id; chosen = true; shown = ''; refresh(); };
    return item;
  }));
}
function showSources(all) {
  const box = $('sources'), down = all.filter(s => s.downSince), last = Math.max(0, ...all.map(s => Date.parse(s.checkedAt)));
  const stale = all.length && Date.now() - last > 180000;
  box.className = down.length || stale ? 'warning' : '';
  if (stale) box.textContent = `The tools were last checked at ${time(last)}, so it is not known whether they work now.`;
  else if (!all.length) box.textContent = 'The tools have not been checked yet.';
  else if (!down.length) box.textContent = `All ${all.length} tools and sources work. Checked at ${time(last)}.`;
  else {
    const names = down.map(s => s.source), blocked = names.some(n => ['The tools server', 'The model'].includes(n));
    box.replaceChildren(el('div', 'Not working: ' + names.join(', '), 'strong'), ...down.map(s => el('div', `${s.source} has not answered since ${time(s.downSince)}. ${s.reason ?? ''}`)),
      el('div', blocked ? 'Nothing can be investigated until it works again.' : `Investigations run without ${down.length > 1 ? 'them' : 'it'} and are marked as degraded.${names.includes('Prometheus') ? ' No new alert can fire while Prometheus is down.' : ''}`));
  }
}
function showPages() {
  const sent = approvals.filter(a => a.tool === 'page_team' && !['PENDING', 'REJECTED', 'EXPIRED'].includes(a.status)).slice(0, 8), key = sent.map(a => a.id + a.status).join();
  if ($('pages').dataset.key === key) return;   // Keeps opened messages open.
  $('pages').dataset.key = key;
  $('pages').replaceChildren(...(sent.length ? sent.map(a => {
    const d = el('details'), args = JSON.parse(a.args);
    return add(d, el('summary', `${args.team}: ${args.title}`), el('pre', args.message), el('p', a.status === 'EXECUTED' ? a.result : `${words(a.status)}. ${a.result ?? ''}`, 'soft'));
  }) : [el('p', 'None yet. A team gets a message when the cause is theirs, or when the agent needs a person.', 'soft')]));
}

// ---------- one incident ----------
function stages(run, steps) {
  const asked = run.status === 'WAITING_FOR_PERMISSION' || steps.length || run.finishedAt, f = run.followUp, found = run.status === 'DIAGNOSED';
  const list = [['Alert fired', 'done']];
  if (run.status === 'WAITING_FOR_PERMISSION') list.push(['Your permission', 'now']);
  if (run.status === 'DECLINED') list.push(['Not started', 'stop']);
  else list.push(['Gather evidence', run.finishedAt ? 'done' : asked && run.status === 'RUNNING' ? 'now' : '']);
  if (run.finishedAt && !found && run.status !== 'DECLINED') list.push([STATUS[run.status]?.[0] ?? words(run.status), run.status === 'NO_FAULT' ? 'done' : 'stop']);
  else if (run.status !== 'DECLINED') list.push(['Name the cause', found ? 'done' : '']);
  if (!run.evaluation && (!run.finishedAt || f)) {
    const decided = f && !['WAITING_FOR_APPROVAL', 'CLEARED_ALONE'].includes(f), bad = ['REJECTED', 'EXPIRED'].includes(f);
    list.push([bad ? FOLLOW_UP[f][0] : f === 'CLEARED_ALONE' ? 'Cleared by itself' : 'You approve the fix', bad ? 'stop' : decided || f === 'CLEARED_ALONE' ? 'done' : f ? 'now' : '']);
    if (!bad && f !== 'CLEARED_ALONE') list.push(['NOT_RESOLVED', 'NOT_VERIFIED', 'FAILED', 'UNKNOWN'].includes(f) ? [FOLLOW_UP[f][0], 'stop'] : ['Alert clears', f === 'RESOLVED' ? 'done' : f === 'VERIFYING' ? 'now' : '']);
  }
  return add(el('ol', null, 'stages'), ...list.map(([name, state]) => { const li = el('li', name, state); if (state === 'now') li.setAttribute('aria-current', 'step'); return li; }));
}
const ACTIONS = {
  skip_to_dlq: a => ['Move the blocking record aside?', `Record ${a.offset} on partition ${a.partition} moves to the dead-letter topic, orders.dlq. The orders behind it are then processed.`, 'That one order is not processed. Later orders from the same customer go ahead of it.', 'Move the record'],
  restart_service: a => [`Restart ${a.service}?`, `${a.service} stops and starts again.`, 'It is unavailable for a few seconds.', `Restart ${a.service}`],
  rollback_change: a => ['Undo the change?', `Change ${a.changeId} goes back to its earlier value, and the service restarts.`, 'Whatever the change was meant to do is undone too.', 'Undo the change'] };
function buttons(approval, yes, no, done) {
  const go = el('button', yes, 'main'), stop = el('button', no), bar = add(el('div', null, 'bar'), go, stop);
  const decide = async (verb, text) => { go.disabled = stop.disabled = true; if (!await send('POST', `/api/approvals/${approval.id}/${verb}`, {}, text)) go.disabled = stop.disabled = false; };
  go.onclick = () => decide('approve', done); stop.onclick = () => decide('reject', 'Declined.');
  return add(bar, el('span', `Expires at ${time(approval.expiresAt)}`, 'soft small'));
}
const facts = pairs => add(el('dl'), ...pairs.filter(p => p[1]).flatMap(([name, value]) => [el('dt', name), typeof value === 'string' ? el('dd', value) : add(el('dd'), ...value)]));
function askCard(approval, run) {
  const args = JSON.parse(approval.args), box = el('section', null, 'ask'), d = run.diagnosis;
  if (approval.tool === 'use_outside_model') return add(box, el('h3', `Let ${args.model} read this incident?`), facts([
    ['Goes to', args.destination + ', outside this machine'],
    ['What it gets', 'The alert, and everything the agent reads for it: logs, metrics, Kafka records with customer IDs, database queries and recent changes.'],
    ['Removed first', 'Email addresses, card numbers, passwords and keys in common formats. Names and customer IDs stay.'],
    ['So far', 'Nothing has been read or sent. This covers only this investigation.']]), buttons(approval, 'Allow for this incident', 'Don’t allow', 'Allowed. The investigation starts now.'));
  if (approval.tool === 'page_team') return add(box, el('h3', `Tell ${args.team}?`), el('p', args.title), el('pre', args.message), buttons(approval, 'Send the message', 'Don’t send', 'Sent.'));
  const [question, what, cost, yes] = ACTIONS[approval.tool]?.(args) ?? [`Run ${approval.tool}?`, approval.args, '', 'Run it'];
  return add(box, el('h3', question), facts([
    ['What happens', what], ['The cost', cost], ['Why', d?.summary],
    ['Proof', d?.evidence?.length && d.evidence.map(e => add(el('div'), el('q', e.quote), ' ', jump(e.id)))],
    ['Ruled out', d?.ruledOut?.length ? d.ruledOut.map(words).join(', ') : 'The agent did not name another cause that it ruled out.'],
    ['Confidence', d && words(d.confidence)], ['Afterwards', 'The agent watches the alert. If it does not clear, it tries again and asks you again.']]), buttons(approval, yes, 'Reject', 'Approved. Watch the alert clear.'));
}
function jump(id) {
  const b = el('button', 'Show where', 'link small');
  b.onclick = () => { const target = $('step-' + id); target?.scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'center' }); };
  return b;
}
function verdict(run) {
  const d = run.diagnosis, box = el('section', null, 'verdict');
  if (!d && !run.failure) return null;
  if (!d) return add(box, el('h3', STATUS[run.status][0]), el('p', run.failure));
  add(box, el('h3', d.status === 'DIAGNOSED' ? `${words(d.faultType)} in ${d.component}` : STATUS[d.status]?.[0]), el('p', d.summary));
  if (d.evidence.length) add(box, ...d.evidence.map(e => add(el('div', null, 'small'), el('mark', e.quote), ' ', jump(e.id))));
  add(box, el('p', [d.status === 'DIAGNOSED' && `${words(d.confidence)} confidence.`, d.ruledOut.length && `Ruled out: ${d.ruledOut.map(words).join(', ')}.`].filter(Boolean).join(' '), 'soft small'));
  if (EXPLAIN[run.followUp]) add(box, el('p', EXPLAIN[run.followUp], (FOLLOW_UP[run.followUp][1] || 'strong')));
  return box;
}
const LOOKED = {
  search_logs: a => `Searched the logs${a.level ? ` for ${a.level.toLowerCase()} lines` : ''}${a.service ? ` of ${a.service}` : ''}${a.contains ? ` containing “${a.contains}”` : ''}`,
  get_consumer_group: () => 'Looked at the Kafka consumer group', peek_record: a => `Read record ${a.offset} on partition ${a.partition}`,
  query_metric: a => `Looked at the metric ${words(a.name).toLowerCase()}`, list_changes: () => 'Looked at recent changes', inspect_database: () => 'Looked at the database sessions', search_knowledge: a => `Searched the articles for “${a.query ?? ''}”` };
function parse(text) { try { return JSON.parse(text || '{}'); } catch { return {}; } }
/** The result as text, with the quoted proof marked. */
function result(text, quotes) {
  const box = el('pre'); let rest = text;
  while (rest) {
    const hit = quotes.map(q => [rest.indexOf(q), q]).filter(h => h[0] >= 0).sort((a, b) => a[0] - b[0])[0];
    if (!hit) { box.append(rest); break; }
    box.append(rest.slice(0, hit[0]), el('mark', hit[1])); rest = rest.slice(hit[0] + hit[1].length);
  }
  return box;
}
function more(key, label, content) {
  const d = el('details'); d.open = opened.has(key);
  d.ontoggle = () => d.open ? opened.add(key) : opened.delete(key);
  return add(d, el('summary', label, 'small soft'), content);
}
function threadItem(run, step) {
  const li = (className, ...content) => add(el('li', null, className), ...content), id = run.id + step.seq, text = (step.response ?? '').trim();
  switch (step.kind) {
    case 'SOURCE_CHECK': return li(step.name === 'DEGRADED' ? 'wrong' : '', el('div', step.name === 'DEGRADED' ? text : 'Checked first that every source answers. They all do.', step.name === 'DEGRADED' ? 'warn' : 'soft'));
    case 'KNOWN_INCIDENTS': case 'LESSONS': case 'EARLIER_ROUNDS': return li('', el('div', step.request, 'strong'), el('pre', text));
    case 'RUNBOOK': return li('', el('div', `Runbook ${step.name}: ${step.request}`, 'question'));
    case 'THOUGHT': return li('thought', add(el('div', null, 'says'), el('div', 'The agent', 'soft small'), el('p', text)));
    case 'MODEL_CALL': { const t = step.request.match(/([\d,]+) input tokens \((\d+) from the cache\), (\d+) output/);
      return li('model', el('div', `${run.model} read everything so far and decided what to do next. ${duration(step.latencyMs / 1000)}${t ? `, ${number(t[1])} tokens in, ${number(t[3])} out` : ''}`, 'soft small')); }
    case 'TOOL_CALL': {
      const quotes = (run.diagnosis?.evidence ?? []).filter(e => e.id === step.evidenceId).map(e => e.quote), down = text.startsWith('UNAVAILABLE: ');
      const item = li(quotes.length ? 'proof' : down ? 'wrong' : ''), box = el('div', null, 'check'), lines = text.split('\n'), cut = 6;
      item.id = 'step-' + step.evidenceId;
      add(box, add(el('div', null, 'bar'), el('span', (LOOKED[step.name] ?? (() => words(step.name)))(parse(step.request)), 'strong'), quotes.length && el('span', 'Used as proof', 'tag'), el('span', `${step.evidenceId}, ${duration(step.latencyMs / 1000)}`, 'soft small')));
      if (down) add(box, el('div', 'No answer. ' + text.replace('UNAVAILABLE: ', ''), 'warn'));
      else if (lines.length <= cut || quotes.length) add(box, result(text, quotes));
      else add(box, result(lines.slice(0, cut).join('\n'), []), more(id, `Show all ${lines.length} lines`, result(text, [])));
      return add(item, box); }
    case 'EVIDENCE_CHECK': return text === 'accepted' ? li('', el('div', 'Code checked the conclusion: every quote really appears in the results.', 'good')) : li('wrong', el('div', 'Code sent the conclusion back: ' + text, 'warn'));
    case 'ACTION': return li('', el('div', text.startsWith('PENDING') || text.startsWith('ALREADY') ? `Asked you to approve the fix: ${words(step.name).toLowerCase()}` : `The fix could not be proposed: ${text}`));
    case 'PAGE': return li('', el('div', text.startsWith('PENDING') ? `Asked you before telling ${step.name}` : text.startsWith('Not sent') ? `Would tell ${step.name}. ${text}` : `Told ${step.name}`));
    case 'FOLLOW_UP': return li('', el('div', text, FOLLOW_UP[step.name]?.[1] || 'strong'));
    default: return li('', el('div', `${words(step.name)}. ${text}`));
  }
}
function working(run, steps) {
  if (run.finishedAt || run.status !== 'RUNNING') return null;
  const last = steps.at(-1)?.kind, li = el('li', null, 'working'), clock = el('span', '', 'soft'); clock.id = 'clock'; clock.dataset.since = run.startedAt;
  return add(li, el('span', !last ? 'Starting ' : ['SOURCE_CHECK', 'RUNBOOK', 'THOUGHT'].includes(last) ? 'Gathering results ' : `${run.model} is thinking `), clock);
}
async function feedback(run) {
  answers ??= await get('/api/answers');
  const box = el('details', null, 'verdict'), d = run.diagnosis;
  const choice = (label, values, value) => { const l = el('label', label + ' '), s = el('select'); s.append(...['', ...values].map(v => new Option(v ? (v === v.toUpperCase() ? words(v) : v) : 'Choose', v))); s.value = values.includes(value) ? value : ''; return [add(l, s), s]; };
  const [faultLabel, fault] = choice('Real cause', answers.faultTypes, run.status === 'NO_FAULT' ? 'NO_FAULT' : d.faultType), [placeLabel, place] = choice('Where', answers.components, d.component);
  const noteLabel = el('label', 'How to recognise it next time (optional)'), note = el('textarea'); note.maxLength = 400; note.rows = 2; noteLabel.append(note);
  const save = el('button', 'Save the real cause'), said = el('span'); said.setAttribute('role', 'status');
  save.onclick = async () => {
    const person = $('person').value.trim(); if (!person) { said.textContent = 'Enter your name at the top first.'; return; }
    const r = await fetch(`/api/investigations/${run.id}/feedback`, { method: 'POST', headers: { 'Content-Type': 'application/json', ...headers('') }, body: JSON.stringify({ faultType: fault.value, component: place.value || null, note: note.value, person }) });
    const body = await r.json();
    said.textContent = !r.ok ? 'Not saved: ' + (body.message || r.status) : body.correct ? 'Saved. The agent was right.' : 'Saved. Later investigations of this alert are told about this mistake.';
  };
  return add(box, el('summary', 'Was this right? Tell the agent the real cause', 'strong'), add(el('div', null, 'bar'), faultLabel, placeLabel), noteLabel, add(el('div', null, 'bar'), save, said));
}
function everything(run, steps) {
  const list = el('div');
  for (const s of steps) { const d = el('details'); add(d, el('summary', `${s.seq}. ${s.evidenceId ? s.evidenceId + ' ' : ''}${s.kind} ${s.name}, ${s.latencyMs} ms`, 'small'), el('pre', s.request || '(nothing)'), el('pre', s.response || '(nothing)')); list.append(d); }
  return more(run.id + 'all', `Every step in full (${steps.length})`, list);
}
async function showDetail() {
  const box = $('detail'), run = runs.find(r => r.id === selected) ?? (selected && await get('/api/investigations/' + selected));
  if (!run) return box.replaceChildren(add(el('section', null, 'verdict'), el('h2', 'Nothing to investigate'), el('p', 'When an alert fires, the agent starts here and shows each step as it takes it.')));
  const steps = await get(`/api/investigations/${run.id}/steps`), pending = pendingFor(run);
  const key = [run.id, run.status, run.followUp, run.degraded, steps.length, pending.map(a => a.id)].join();
  if (key === shown) return;   // Keeps opened parts open while nothing changes.
  shown = key;
  const head = add(el('div'), el('h2', title(run)), el('p', [run.alert.labels?.alertname, run.round > 1 && `round ${run.round}`, `${run.toolCalls} checks`, `${number(run.inputTokens + run.outputTokens)} tokens`, run.inputTokens && `cost ${money(run.costUsd)}`, run.finishedAt && run.toolCalls && `took ${duration((Date.parse(run.finishedAt) - Date.parse(run.startedAt)) / 1000)}`].filter(Boolean).join(', '), 'soft'), stages(run, steps));
  const thread = add(el('ol', null, 'thread'), ...steps.map(s => threadItem(run, s)), working(run, steps));
  const parts = [head, run.degraded && el('p', `Degraded: no answer from ${run.degraded}. The result ${run.finishedAt ? 'was reached' : 'will be reached'} without it and may be incomplete.`, 'note'), ...pending.map(a => askCard(a, run)),
    !pending.some(a => ACTIONS[a.tool]) && verdict(run), run.diagnosis && !pending.length && await feedback(run),
    steps.length ? add(el('section'), Object.assign(el('h3', run.finishedAt ? 'How the agent got there' : 'What the agent is doing'), { style: 'margin-bottom:14px' }), thread) : null, steps.length ? everything(run, steps) : null];
  box.replaceChildren(...parts.filter(Boolean));
}

// ---------- loop ----------
async function refresh() {
  try {
    [runs, approvals] = await Promise.all([get('/api/investigations?evaluations=' + $('kind').value), get(GATEWAY + '/api/approvals')]);
    const needsYou = runs.find(r => pendingFor(r).length);
    // Follows the newest incident until the person picks one.
    if (!chosen) selected = (needsYou ?? runs[0])?.id ?? null;
    showList(); showSources(await get('/api/sources')); showPages();
    if (tab === 'incidents') await showDetail();
    killOn = (await get(GATEWAY + '/api/kill-switch')).on;
    $('kill').textContent = killOn ? 'Actions are blocked. Allow them' : 'Block all actions';
    document.title = (approvals.some(a => a.status === 'PENDING' && Date.parse(a.expiresAt) > Date.now()) ? '(!) ' : '') + 'Incident agent';
    if ($('message').dataset.lost) { delete $('message').dataset.lost; say(); }
  } catch (e) { $('message').dataset.lost = '1'; say(e.message.startsWith('Enter') ? e.message : `The page can't reach the agent, so it may be out of date. ${e.message}`, true); }
}
const redraw = () => { shown = ''; refresh(); };
$('kind').onchange = () => { selected = null; chosen = false; redraw(); };
function open(name) {
  tab = name;
  for (const t of ['incidents', 'analytics', 'report']) { $(t).hidden = t !== name; t === name ? $('tab-' + t).setAttribute('aria-current', 'page') : $('tab-' + t).removeAttribute('aria-current'); }
  if (name === 'analytics') showAnalytics(); else if (name === 'report') showReport(); else redraw();
}
for (const t of ['incidents', 'analytics', 'report']) $('tab-' + t).onclick = () => open(t);
setInterval(() => { const c = $('clock'); if (c) c.textContent = duration((Date.now() - Date.parse(c.dataset.since)) / 1000); }, 1000);
fetch('/ui-settings').then(r => r.json()).then(async settings => {
  GATEWAY = settings.gatewayUrl; if (settings.name) add(document.querySelector('.top h1'), el('span', ' ' + settings.name, 'soft small')); $('access').hidden = !settings.needsToken;
  for (;;) { await refresh(); await new Promise(r => setTimeout(r, runs.some(x => !x.finishedAt) ? 1500 : 3000)); }
}).catch(e => say(`The page can't reach the agent. ${e.message}`, true));
