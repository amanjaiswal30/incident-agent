// The analytics page. Helpers such as el, add, get and money come from app.js.
'use strict';
const view = { days: '7', evaluations: 'false' };
const SVG = 'http://www.w3.org/2000/svg';
const svg = (tag, attributes, text) => { const e = document.createElementNS(SVG, tag); for (const [k, v] of Object.entries(attributes)) e.setAttribute(k, v); if (text != null) e.textContent = text; return e; };
const share = (part, whole) => whole ? Math.round(100 * part / whole) + '%' : '-';
const TOOL = { search_logs: 'Logs', get_consumer_group: 'Kafka consumer group', peek_record: 'One Kafka record', query_metric: 'Metrics', list_changes: 'Recent changes', inspect_database: 'Database', search_knowledge: 'Articles' };

/** Shows the same details on hover and on keyboard focus. Values come first. */
function tip(target, lines) {
  const show = (x, y) => { $('tip').replaceChildren(...lines.map((l, i) => el('div', l, i ? '' : 'strong'))); $('tip').hidden = false; const box = $('tip').getBoundingClientRect(); $('tip').style.left = Math.min(x + 12, innerWidth - box.width - 8) + 'px'; $('tip').style.top = Math.max(8, y - box.height - 10) + 'px'; };
  target.onpointermove = e => show(e.clientX, e.clientY);
  target.onfocus = () => { const r = target.getBoundingClientRect(); show(r.left, r.top); };
  target.onpointerleave = target.onblur = () => { $('tip').hidden = true; };
}
function table(heads, rows) {
  const t = el('table');
  add(t, add(el('tr'), ...heads.map((h, i) => el('th', h, i ? 'n' : ''))), ...rows.map(r => add(el('tr'), ...r.map((c, i) => el('td', c, i ? 'n' : '')))));
  return add(el('div', null, 'scroll'), t);
}
const chart = (name, note, body, heads, rows) => add(el('section', null, 'chart'), el('h3', name), note && el('p', note, 'soft small'), body, heads && add(el('details'), el('summary', 'Show as a table', 'small soft'), table(heads, rows)));

/** Columns. Each entry: { label, parts: [{ value, color }], tip: [] }. Parts are stacked from the bottom. */
function columns(entries, format, name) {
  const W = 520, H = 210, left = 52, bottom = 24, top = 18, right = 6, total = e => e.parts.reduce((s, p) => s + p.value, 0);
  const max = Math.max(...entries.map(total), 0), step = nice(max / 3), high = step * Math.max(1, Math.ceil(max / step)), y = v => top + (H - top - bottom) * (1 - v / high), slot = (W - left - right) / entries.length, wide = Math.min(24, slot * .7);
  const box = svg('svg', { viewBox: `0 0 ${W} ${H}`, role: 'group', 'aria-label': name });
  for (let v = 0; v <= high + step / 2; v += step) box.append(svg('line', { x1: left, x2: W - right, y1: y(v), y2: y(v), stroke: 'var(--grid)' }), svg('text', { x: left - 8, y: y(v) + 4, 'text-anchor': 'end' }, format(v)));
  const every = Math.ceil(entries.length / Math.floor((W - left) / 62)), peak = entries.reduce((a, e) => total(e) > total(a) ? e : a, entries[0]);
  entries.forEach((e, i) => {
    const x = left + slot * i + (slot - wide) / 2, hit = svg('rect', { class: 'hit', x: left + slot * i, y: top, width: slot, height: H - top - bottom, tabindex: 0, role: 'img', 'aria-label': e.tip.join(', ') }), bars = svg('g', { 'pointer-events': 'none' });
    let base = 0;
    const parts = e.parts.filter(p => p.value > 0);
    parts.forEach((p, k) => { const last = k === parts.length - 1, y1 = y(base) - (k ? 2 : 0), y2 = Math.min(y(base + p.value), y1 - 1), r = last ? Math.min(4, y1 - y2) : 0; bars.append(svg('path', { d: `M${x},${y1}V${y2 + r}Q${x},${y2} ${x + r},${y2}H${x + wide - r}Q${x + wide},${y2} ${x + wide},${y2 + r}V${y1}Z`, fill: p.color })); base += p.value; });
    if (e === peak && total(e) > 0) bars.append(svg('text', { x: x + wide / 2, y: y(total(e)) - 6, 'text-anchor': 'middle' }, format(total(e))));
    tip(hit, e.tip); box.append(hit, bars);
    if (i % every === 0) box.append(svg('text', { x: x + wide / 2, y: H - 7, 'text-anchor': 'middle' }, e.label));
  });
  return box;
}
function nice(v) { if (!(v > 0)) return 1; const p = 10 ** Math.floor(Math.log10(v)); return [1, 2, 2.5, 5, 10].find(m => m * p >= v) * p; }
function bars(rows) {
  const max = Math.max(...rows.map(r => r.value), 1), box = el('div', null, 'bars');
  for (const r of rows) { const track = el('div', null, 'track'), fill = el('div', null, 'fill'); fill.style.width = `calc((100% - 70px) * ${r.value / max})`; track.tabIndex = 0; tip(track, r.tip); add(track, fill, el('span', r.text)); add(box, el('div', r.name), track); }
  return box;
}
/** Every hour or day of the range, so a quiet one shows as a gap and not as if it never existed. */
function fill(periods, days) {
  const known = new Map(periods.map(p => [p.start, p])), hourly = days === 1, now = new Date(), out = [], pad = n => String(n).padStart(2, '0');
  for (let i = hourly ? 23 : days - 1; i >= 0; i--) {
    const d = new Date(now.getFullYear(), now.getMonth(), now.getDate() - (hourly ? 0 : i), hourly ? now.getHours() - i : 0);
    const start = `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${hourly ? pad(d.getHours()) : '00'}:00`;
    out.push({ date: d, runs: 0, cost: 0, tokens: 0, ...known.get(start) });
  }
  return out.map(p => ({ ...p, label: hourly ? pad(p.date.getHours()) + ':00' : p.date.toLocaleDateString([], { day: 'numeric', month: 'short' }) }));
}
function findings(a) {
  const out = [], first = a.modelCalls[0], last = a.modelCalls.at(-1), t = a.totals, text = a.tools.reduce((s, x) => s + x.calls * x.characters, 0), big = a.tools[0];
  if (first && last !== first && last.input > first.input) out.push(`The model reads ${number(first.input)} tokens in its first call and ${number(last.input)} in call ${last.nth}. It has no memory, so everything so far is sent again each time.`);
  if (t.input) out.push(t.cached ? `${share(t.cached, t.input)} of the input came from the provider's cache, at a lower price.` : 'Nothing came from the provider’s cache. A local model has none, and a hosted one starts to help from the second call.');
  if (big && text) out.push(`${TOOL[big.name] ?? big.name} return the most text, ${share(big.calls * big.characters, text)} of everything the tools returned. Shortening that saves the most.`);
  const unused = a.tools.filter(x => x.calls >= 5 && !x.proof).map(x => TOOL[x.name] ?? x.name);
  if (unused.length) out.push(`Never used as proof: ${unused.join(', ')}. They may still help to rule something out.`);
  return out;
}
function tile(value, label, note) { return add(el('div'), el('span', label, 'soft small'), el('b', value), note && el('span', note, 'soft small')); }

async function showAnalytics() {
  const root = $('analytics');
  root.style.opacity = root.childElementCount ? .5 : 1;
  let a;
  try { a = await get(`/api/analytics?days=${view.days}&evaluations=${view.evaluations}&zone=${encodeURIComponent(Intl.DateTimeFormat().resolvedOptions().timeZone)}`); } catch (e) { root.style.opacity = 1; return say(e.message, true); }
  root.style.opacity = 1;
  const pick = (label, key, options) => { const l = el('label', label + ' '), s = el('select'); s.append(...options.map(([v, t]) => new Option(t, v))); s.value = view[key]; s.onchange = () => { view[key] = s.value; showAnalytics(); }; return add(l, s); };
  const reload = el('button', 'Refresh'); reload.onclick = showAnalytics;
  const filters = add(el('div', null, 'bar'), pick('Period', 'days', [['1', 'Last 24 hours'], ['7', 'Last 7 days'], ['30', 'Last 30 days'], ['90', 'Last 90 days']]), pick('Show', 'evaluations', [['false', 'Live incidents'], ['true', 'Evaluation runs']]), reload);
  const t = a.totals, evals = view.evaluations === 'true';
  if (!t.runs) return root.replaceChildren(add(el('div'), el('h2', 'Analytics')), filters, add(el('section', null, 'chart'), el('p', evals ? 'No evaluation runs in this period. Start some with: python3 evals/run.py --strategies AGENT --repeat 1' : 'No incidents in this period. Break something at random with: python3 faults/faults.py inject random')));
  const paid = Number(t.cost), unknown = t.unknownCost > 0;
  const tiles = add(el('section', null, 'tiles'),
    tile(number(t.runs), evals ? 'Evaluation runs' : 'Investigations', `${number(t.diagnosed)} found a cause, ${number(t.notEnough)} not enough evidence, ${number(t.failed)} failed`),
    tile(t.scored ? share(t.scoredRight, t.scored) : t.judged ? share(t.judgedRight, t.judged) : '-', 'Right cause', t.scored ? `${t.scoredRight} of ${t.scored} with a known answer` : t.judged ? `${t.judgedRight} of ${t.judged} that a person checked` : evals ? 'Runs from before scores were stored' : 'Nobody has checked one yet'),
    tile(unknown ? 'unknown' : money(paid), 'Total cost', unknown ? 'Set LLM_PRICES for this model' : `${money(a.spentToday)} in the last 24 hours${a.dailyLimit ? `, limit ${money(a.dailyLimit)}` : ''}`),
    tile(unknown || !t.withModel ? '-' : money(paid / t.withModel), 'Cost per investigation', t.withModel ? `${number((t.input + t.output) / t.withModel)} tokens on average` : 'The model was not used'),
    tile(t.medianSeconds == null ? '-' : duration(t.medianSeconds), 'Typical time', t.slowSeconds == null ? '' : `95% take at most ${duration(t.slowSeconds)}`));
  const periods = fill(a.periods, Number(view.days)), blue = 'var(--series-1)', pale = 'var(--series-2)', free = !paid;
  const legend = add(el('div', null, 'legend'), ...[['New', blue], ['From the cache, cheaper', pale]].map(([n, c]) => { const k = el('span'), i = el('i'); i.style.background = c; return add(k, i, n); }));
  const charts = add(el('div', null, 'charts'),
    chart(free ? 'Tokens over time' : 'Cost over time', null, columns(periods.map(p => ({ label: p.label, parts: [{ value: Number(free ? p.tokens : p.cost), color: blue }], tip: [free ? number(p.tokens) + ' tokens' : money(p.cost), p.label, `${p.runs} investigations`, number(p.tokens) + ' tokens'] })), free ? compact : dollars, 'Cost over time'),
      ['Period', 'Investigations', 'Cost', 'Tokens'], periods.filter(p => p.runs).map(p => [p.label, p.runs, money(p.cost), number(p.tokens)])),
    a.modelCalls.length ? chart('Input tokens, by model call', 'Average size of the first call of an investigation, the second, and so on.', add(el('div'), legend, columns(a.modelCalls.map(c => ({ label: 'Call ' + c.nth, parts: [{ value: Math.max(0, c.input - c.cached), color: blue }, { value: Number(c.cached), color: pale }], tip: [number(c.input) + ' tokens in', `Call ${c.nth}`, `${number(c.input - c.cached)} new, ${number(c.cached)} from the cache`, `${number(c.output)} out, ${duration(c.ms / 1000)}`, `${c.runs} investigations got this far`] })), compact, 'Input tokens by model call')),
      ['Call', 'Investigations', 'Input', 'From the cache', 'Output', 'Time'], a.modelCalls.map(c => [c.nth, c.runs, number(c.input), number(c.cached), number(c.output), duration(c.ms / 1000)])) : null,
    a.tools.length ? chart('What the agent looked at', 'How often each tool was used.', bars(a.tools.toSorted((x, y) => y.calls - x.calls).map(x => ({ name: TOOL[x.name] ?? x.name, value: x.calls, text: number(x.calls), tip: [`${x.calls} calls`, TOOL[x.name] ?? x.name, `${number(x.characters)} characters each`, `${x.proof} used as proof`, x.unanswered ? `${x.unanswered} without an answer` : 'Always answered'] }))),
      ['Tool', 'Calls', 'Characters each', 'Used as proof', 'No answer', 'Time'], a.tools.map(x => [TOOL[x.name] ?? x.name, x.calls, number(x.characters), x.proof, x.unanswered, `${x.ms} ms`])) : null,
    a.causes.length ? chart('What it concluded', null, bars(a.causes.map(c => ({ name: words(c.cause), value: c.runs, text: number(c.runs), tip: [`${c.runs} investigations`, words(c.cause)] }))), ['Conclusion', 'Investigations'], a.causes.map(c => [words(c.cause), c.runs])) : null);
  const versions = a.versions.length ? add(el('section', null, 'chart'), el('h3', 'Accuracy by version'), el('p', 'Compared with the known answer. A changed prompt or limit gets a new version, so compare rows with the same cases.', 'soft small'),
    table(['Model', 'Version', 'Way of working', 'Runs', 'Cases', 'Right cause', 'Wrong but sure', 'Cost per right answer', 'Latest'], a.versions.map(v => [v.model, v.version, words(v.strategy), v.runs, v.cases, `${v.right} (${share(v.right, v.runs)})`, v.confidentlyWrong, v.cost == null ? 'unknown' : v.right ? money(v.cost / v.right) : 'none right', v.latest]))) : null;
  const notes = findings(a);
  root.replaceChildren(...[el('h2', 'Analytics'), filters, tiles, notes.length && add(el('section', null, 'chart'), el('h3', 'What stands out'), ...notes.map(n => el('p', n))), charts, versions].filter(Boolean));
}
const compact = n => n >= 1e6 ? +(n / 1e6).toFixed(1) + 'M' : n >= 1e4 ? +(n / 1e3).toFixed(1) + 'K' : Number.isInteger(n) ? n.toLocaleString() : String(+n.toFixed(2));
const dollars = n => '$' + (n === 0 ? '0' : n < 0.01 ? +n.toFixed(5) : +n.toFixed(3));
