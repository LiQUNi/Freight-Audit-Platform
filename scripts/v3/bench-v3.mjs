// V3-06-C 性能对照客户端（Node 24 原生 fetch，无浏览器/外部依赖）
// 用法：node scripts/v3/bench-v3.mjs <seed-w1|run-w1|seed-w2|run-w2|seed-large|run-large|seed-isolation|run-isolation> <outDir>
import {readFileSync, writeFileSync, mkdirSync, existsSync} from 'node:fs';
import {randomUUID, createHash, randomBytes} from 'node:crypto';
import http from 'node:http';
import assert from 'node:assert/strict';

const BASE = process.env.PERF_BASE || 'http://127.0.0.1:8096';
const cmd = process.argv[2];
const OUT = process.argv[3];
if (!cmd || !OUT) throw Error('usage: bench-v3.mjs <cmd> <outDir>');
mkdirSync(OUT, {recursive: true});
const SEED = Number(process.env.PERF_SEED || 20261227);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const percentile = (values, p) => { if (!values.length) return null; const s = [...values].sort((a, b) => a - b); return s[Math.max(0, Math.ceil(s.length * p) - 1)]; };
const rng = seed => { let x = seed >>> 0; return () => { x ^= x << 13; x ^= x >>> 17; x ^= x << 5; return (x >>> 0) / 4294967296; }; };

class Client {
  constructor(base) { this.base = base; this.cookies = new Map(); this.csrfHeader = null; this.csrfToken = null; }
  cookieHeader() { return [...this.cookies.entries()].map(([k, v]) => `${k}=${v}`).join('; '); }
  saveCookies(res) {
    const raw = typeof res.headers.getSetCookie === 'function' ? res.headers.getSetCookie() : [];
    for (const c of raw) { const [pair] = c.split(';'); const i = pair.indexOf('='); if (i > 0) this.cookies.set(pair.slice(0, i).trim(), pair.slice(i + 1).trim()); }
  }
  async raw(method, path, {headers = {}, body, timeout = 180000, redirect = 'manual'} = {}) {
    const h = {...headers};
    const cookie = this.cookieHeader();
    if (cookie) h.Cookie = cookie;
    const res = await fetch(this.base + path, {method, headers: h, body, redirect, signal: AbortSignal.timeout(timeout)});
    this.saveCookies(res);
    return res;
  }
  async csrf() {
    if (!this.csrfHeader) {
      const res = await this.raw('GET', '/api/session');
      const j = await res.json();
      this.csrfHeader = j.csrfHeader; this.csrfToken = j.csrfToken;
    }
    return {[this.csrfHeader]: this.csrfToken};
  }
  async get(path, expected = [200]) {
    const res = await this.raw('GET', path);
    const text = await res.text();
    if (!expected.includes(res.status)) throw Object.assign(Error(`GET ${path} -> ${res.status} ${text.slice(0, 200)}`), {status: res.status});
    return {status: res.status, text, json: () => JSON.parse(text)};
  }
  async send(method, path, {form, json, multipart, expected = [200], timeout = 180000} = {}) {
    const headers = await this.csrf();
    let body;
    if (form) { headers['Content-Type'] = 'application/x-www-form-urlencoded'; body = new URLSearchParams(form).toString(); }
    else if (json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(json); }
    else if (multipart) { body = multipart; }
    const res = await this.raw(method, path, {headers, body, timeout});
    const text = await res.text();
    if (path.endsWith('/organizations/switch')) { this.csrfHeader = null; this.csrfToken = null; }
    if (!expected.includes(res.status)) throw Object.assign(Error(`${method} ${path} -> ${res.status} ${text.slice(0, 240)}`), {status: res.status, text});
    return {status: res.status, text, json: () => JSON.parse(text)};
  }
  async multipartLong(path, fields, files, expected = [200, 202]) {
    const csrfHeaders = await this.csrf();
    const boundary = '----v3perf' + randomBytes(8).toString('hex');
    const parts = [];
    for (const [k, v] of Object.entries(fields)) parts.push(Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="${k}"\r\n\r\n${v}\r\n`));
    for (const [k, f] of Object.entries(files)) parts.push(Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="${k}"; filename="${f.filename}"\r\nContent-Type: ${f.type}\r\n\r\n`), f.data, Buffer.from('\r\n'));
    parts.push(Buffer.from(`--${boundary}--\r\n`));
    const body = Buffer.concat(parts);
    const u = new URL(this.base + path);
    const headers = {...csrfHeaders, 'Content-Type': `multipart/form-data; boundary=${boundary}`, 'Content-Length': body.length};
    const cookie = this.cookieHeader(); if (cookie) headers.Cookie = cookie;
    const res = await new Promise((resolve, reject) => {
      const req = http.request({hostname: u.hostname, port: u.port, path: u.pathname + u.search, method: 'POST', headers}, r => {
        const chunks = []; r.on('data', d => chunks.push(d));
        r.on('end', () => resolve({status: r.statusCode, headers: r.headers, text: Buffer.concat(chunks).toString('utf8')}));
      });
      req.setTimeout(Number(process.env.PERF_MULTIPART_TIMEOUT_MS || 3600000), () => req.destroy(new Error(`multipart timeout ${path}`)));
      req.on('error', reject);
      req.end(body);
    });
    const setCookies = res.headers['set-cookie'] || [];
    for (const c of setCookies) { const [pair] = c.split(';'); const i = pair.indexOf('='); if (i > 0) this.cookies.set(pair.slice(0, i).trim(), pair.slice(i + 1).trim()); }
    if (!expected.includes(res.status)) throw Object.assign(Error(`POST ${path} -> ${res.status} ${res.text.slice(0, 240)}`), {status: res.status, text: res.text});
    return {status: res.status, text: res.text, json: () => JSON.parse(res.text)};
  }
  post(path, opts) { return this.send('POST', path, opts); }
  async formPost(path, form, expected = [200]) { return this.send('POST', path, {form, expected}); }
}

async function register(username, password) {
  const c = new Client(BASE);
  const page = await c.raw('GET', '/register'); const html = await page.text();
  const m = html.match(/name="_csrf"\s+value="([^"]+)"/) || html.match(/value="([^"]+)"\s+name="_csrf"/);
  if (!m) throw Error('no csrf on register page');
  const res = await c.raw('POST', '/register', {headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: new URLSearchParams({username, password, confirmPassword: password, _csrf: m[1]}).toString()});
  await res.text();
  if (res.status !== 200 && res.status !== 302) throw Error('register failed ' + username + ' ' + res.status);
}
async function login(username, password) {
  const c = new Client(BASE);
  const page = await c.raw('GET', '/login'); const html = await page.text();
  const m = html.match(/name="_csrf"\s+value="([^"]+)"/) || html.match(/value="([^"]+)"\s+name="_csrf"/);
  if (!m) throw Error('no csrf on login page');
  const res = await c.raw('POST', '/login', {headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: new URLSearchParams({username, password, _csrf: m[1]}).toString()});
  await res.text();
  if (res.status !== 302 && res.status !== 200) throw Error('login failed ' + username + ' ' + res.status);
  await c.csrf();
  return c;
}
const termsFor = contract => ({carrier: 'CN', contract, route: 'CN-US', service: 'STANDARD_PARCEL', currency: 'CNY', from: '2026-10-01', through: '2026-10-31', divisor: 5000, dimension_unit: 'CM', weight_unit: 'G', first_grams: 500, step_grams: 100, first_cents: 5600, step_cents: 400, remote_authorized: false, remote_condition: '', remote_fee_cents: 0, peak_bps: 800, peak_base: 'WEIGHT_SUBTOTAL', peak_billing_mode: 'BUNDLED_IN_BASE', rounding: 'STEP_CEIL_HALF_UP'});
function csv(rows, prefix) {
  const warehouse = '运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\n' + Array.from({length: rows}, (_, i) => `${prefix}${String(i).padStart(6, '0')},2026-10-15,500,10,10,10,否,否`).join('\n') + '\n';
  const bills = '账单号,行号,运单号,费目,计费克,收费分\n' + Array.from({length: rows}, (_, i) => `B1,L${prefix}${String(i).padStart(6, '0')},${prefix}${String(i).padStart(6, '0')},BASE,500,6960`).join('\n') + '\n';
  return {warehouse, bills, warehouseSha256: createHash('sha256').update(warehouse).digest('hex'), billsSha256: createHash('sha256').update(bills).digest('hex')};
}
async function publishTariff(owner, reviewer, logistics, contract) {
  const draft = (await logistics.post('/api/tariffs', {json: termsFor(contract)})).json();
  await logistics.post('/api/tariffs/' + draft.id + '/submit', {json: {}});
  await reviewer.post('/api/tariffs/' + draft.id + '/approve', {json: {}});
  await owner.post('/api/tariffs/' + draft.id + '/publish', {json: {}});
  return draft.id;
}
async function waitRun(c, run, {expect = 'COMPLETED', timeout = 600000, poll = 1000} = {}) {
  const deadline = Date.now() + timeout; let last = null;
  while (Date.now() < deadline) {
    const s = (await c.get('/api/relations/runs/' + run)).json(); last = s;
    if (s.status === expect) return s;
    if (['FAILED', 'INTERRUPTED', 'CANCELLED'].includes(s.status)) throw Error(`run ${run} status=${s.status} error=${s.error || ''}`);
    await sleep(poll);
  }
  throw Error(`run ${run} wait ${expect} timeout last=${JSON.stringify(last)}`);
}
async function importInput(c, name, contract, prefix, rows) {
  const data = csv(rows, prefix);
  const files = {
    warehouse: {filename: 'warehouse.csv', type: 'text/csv', data: Buffer.from(data.warehouse)},
    bills: {filename: 'bills.csv', type: 'text/csv', data: Buffer.from(data.bills)},
  };
  const preview = (await c.multipartLong('/api/relations/preview', {name, carrier: 'CN', contract}, files, [200])).json();
  const res = await c.multipartLong('/api/relations/import', {name, carrier: 'CN', contract, confirmation: preview.hash}, files, [200, 202]);
  const body = res.json();
  return {input: body.id, run: body.run, sha256: data.warehouseSha256};
}
async function makeTenant(label, roles = ['owner', 'reviewer', 'logistics']) {
  const suffix = randomUUID().slice(0, 6);
  const accounts = {};
  for (const r of roles) {
    const u = `perf_${label}_${r}_${suffix}`, p = 'Perf-' + randomUUID().slice(0, 12);
    await register(u, p); accounts[r] = {username: u, password: p};
  }
  const owner = await login(accounts.owner.username, accounts.owner.password);
  const org = (await owner.formPost('/api/organizations/create', {name: `性能租户 ${label} ${suffix}`})).json();
  const space = org.space;
  await owner.formPost('/api/organizations/switch', {space});
  const clients = {owner};
  for (const r of roles.filter(x => x !== 'owner')) {
    const inv = (await owner.formPost('/api/organizations/invite', {username: accounts[r].username, role: r === 'logistics' ? 'LOGISTICS' : r === 'reviewer' ? 'REVIEWER' : 'CASHIER'})).json();
    const c = await login(accounts[r].username, accounts[r].password);
    await c.formPost('/api/organizations/join', {code: inv.code});
    await c.formPost('/api/organizations/switch', {space});
    clients[r] = c;
  }
  return {label, suffix, space, accounts, clients};
}
const stateFile = name => `${OUT}/${name}-state.json`;
const saveState = (name, obj) => writeFileSync(stateFile(name), JSON.stringify(obj, null, 2));

async function seedW2() {
  const n = Number(process.env.PERF_W2_INPUTS || 4);
  const tenants = [];
  for (let i = 0; i < n; i++) {
    const t = await makeTenant(`w2_${i}`, ['owner', 'reviewer', 'logistics']);
    const contract = `C-PERF-W2-${t.suffix}`;
    const cid = await publishTariff(t.clients.owner, t.clients.reviewer, t.clients.logistics, contract);
    const imp = await importInput(t.clients.logistics, `W2 1200 input ${i}`, contract, `W2${t.suffix.slice(0, 2)}I${i}-`, 1200);
    const done = await waitRun(t.clients.logistics, imp.run, {timeout: 300000});
    tenants.push({label: t.label, suffix: t.suffix, space: t.space, accounts: t.accounts, contract, contractId: cid, input: imp.input, run: imp.run, offset: done.offset, total: done.total});
  }
  saveState('w2', {base: BASE, tenants, rows: 1200});
  console.log(JSON.stringify({ok: true, command: 'seed-w2', tenants: tenants.length}));
}

async function runW2() {
  const st = JSON.parse(readFileSync(stateFile('w2'), 'utf8'));
  const rounds = Number(process.env.PERF_ROUNDS || 3);
  const runsPerRound = Number(process.env.PERF_W2_RUNS || 30);
  const concurrency = Number(process.env.PERF_W2_CONCURRENCY || 4);
  const sessions = [];
  for (const t of st.tenants) {
    const c = await login(t.accounts.logistics.username, t.accounts.logistics.password);
    await c.formPost('/api/organizations/switch', {space: t.space});
    sessions.push({client: c, tenant: t});
  }
  const report = {command: 'run-w2', base: BASE, started: new Date().toISOString(), rows: st.rows, tenants: st.tenants.length, runsPerRound, concurrency, rounds: [], warmups: [], errors: [], pollMs: 1000};
  const save = () => writeFileSync(`${OUT}/w2-result.json`, JSON.stringify(report, null, 2)); save();
  const one = async (idx, slot) => {
    const s = sessions[slot % sessions.length];
    const input = s.tenant.input;
    const t0 = performance.now();
    const body = (await s.client.post(`/api/relations/${input}/recalculate`, {json: {}, expected: [202]})).json();
    const submitMs = performance.now() - t0;
    assert.equal(body.runs.length, 1);
    const run = body.runs[0];
    const done = await waitRun(s.client, run, {poll: 1000});
    const e2eMs = performance.now() - t0;
    return {idx, tenant: s.tenant.label, input, run, submitMs, e2eMs, status: done.status, offset: done.offset, total: done.total};
  };
  for (let i = 0; i < 2; i++) report.warmups.push(await one(i, i));
  for (let round = 1; round <= rounds; round++) {
    const item = {round, started: new Date().toISOString(), samples: []};
    report.rounds.push(item);
    const startedAt = performance.now();
    const workerCount = Math.min(concurrency, sessions.length);
    const workers = Array.from({length: workerCount}, async (_, w) => {
      for (let idx = w; idx < runsPerRound; idx += workerCount) {
        try { item.samples.push(await one(idx, w)); } catch (e) { report.errors.push({round, idx, message: e.message}); item.samples.push({error: e.message}); }
        save();
      }
    });
    await Promise.all(workers);
    item.durationMs = performance.now() - startedAt;
    item.runs = item.samples.filter(s => !s.error).length;
    item.errors = item.samples.filter(s => s.error).length;
    item.completedRunsPerSecond = item.runs / (item.durationMs / 1000);
    save();
  }
  report.ok = report.errors.length === 0;
  save();
  console.log(JSON.stringify({ok: report.ok, command: 'run-w2', rounds: report.rounds.map(r => ({round: r.round, runs: r.runs, rps: r.completedRunsPerSecond}))}));
}

async function seedW1() {
  const tenants = [];
  const count = Number(process.env.PERF_TENANTS || 8);
  for (let i = 0; i < count; i++) {
    const t = await makeTenant('w1t' + i, ['owner', 'reviewer', 'logistics']);
    const caseContract = `C-PERF-W1-CASE-${t.suffix}`;
    await publishTariff(t.clients.owner, t.clients.reviewer, t.clients.logistics, caseContract);
    const caseImp = await importInput(t.clients.logistics, `W1 case pool ${i}`, caseContract, `W1${i}C`, 200);
    await waitRun(t.clients.logistics, caseImp.run, {timeout: 300000});
    const conflictContract = `C-PERF-W1-CONFLICT-${t.suffix}`;
    await publishTariff(t.clients.owner, t.clients.reviewer, t.clients.logistics, conflictContract);
    const conflictInputs = [];
    for (let k = 0; k < 2; k++) {
      const imp = await importInput(t.clients.logistics, `W1 conflict ${i}-${k}`, conflictContract, `W1${i}A${k}`, 20);
      await waitRun(t.clients.logistics, imp.run, {timeout: 120000});
      conflictInputs.push(imp.input);
    }
    const indContract = `C-PERF-W1-IND-${t.suffix}`;
    await publishTariff(t.clients.owner, t.clients.reviewer, t.clients.logistics, indContract);
    const indImp = await importInput(t.clients.logistics, `W1 independent ${i}`, indContract, `W1${i}I`, 20);
    await waitRun(t.clients.logistics, indImp.run, {timeout: 120000});
    const cancelContract = `C-PERF-W1-CANCEL-${t.suffix}`;
    await publishTariff(t.clients.owner, t.clients.reviewer, t.clients.logistics, cancelContract);
    const cancelImp = await importInput(t.clients.logistics, `W1 cancel ${i}`, cancelContract, `W1${i}X`, 800);
    await waitRun(t.clients.logistics, cancelImp.run, {timeout: 300000});
    const eligible = (await t.clients.logistics.get(`/api/cases/eligible?input=${caseImp.input}&offset=0&limit=200`)).json();
    assert.ok(eligible.length >= 200, 'eligible pool');
    tenants.push({...t, caseContract, caseInput: caseImp.input, conflictInputs, indInput: indImp.input, cancelContract, cancelInput: cancelImp.input, eligible: eligible.map(e => ({id: e.id, available: e.available}))});
  }
  const plain = tenants.map(t => ({label: t.label, suffix: t.suffix, space: t.space, accounts: t.accounts, caseContract: t.caseContract, caseInput: t.caseInput, conflictInputs: t.conflictInputs, indInput: t.indInput, cancelContract: t.cancelContract, cancelInput: t.cancelInput, eligible: t.eligible}));
  saveState('w1', {base: BASE, tenants: plain, seed: SEED});
  console.log(JSON.stringify({ok: true, command: 'seed-w1', tenants: plain.length}));
}

async function runW1() {
  const st = JSON.parse(readFileSync(stateFile('w1'), 'utf8'));
  const rounds = Number(process.env.PERF_ROUNDS || 3);
  const concurrency = 8;
  assert.equal(st.tenants.length, concurrency, 'W1 requires 8 tenants (one worker per tenant)');
  const mix = {relation_list: 180, relation_detail: 180, contract_list: 120, case_list: 120, alerts_list: 60, eligible_list: 60, recalc: 140, cancel: 100, contract_publish: 120, case_create_submit: 120};
  const mixKinds = [];
  for (const [k, n] of Object.entries(mix)) for (let i = 0; i < n; i++) mixKinds.push(k);
  assert.equal(mixKinds.length, 1200);
  const rand = rng(SEED); for (let i = mixKinds.length - 1; i > 0; i--) { const j = Math.floor(rand() * (i + 1)); [mixKinds[i], mixKinds[j]] = [mixKinds[j], mixKinds[i]]; }
  const workers = [];
  for (const t of st.tenants) {
    const logistics = await login(t.accounts.logistics.username, t.accounts.logistics.password);
    await logistics.formPost('/api/organizations/switch', {space: t.space});
    const reviewer = await login(t.accounts.reviewer.username, t.accounts.reviewer.password);
    await reviewer.formPost('/api/organizations/switch', {space: t.space});
    const owner = await login(t.accounts.owner.username, t.accounts.owner.password);
    await owner.formPost('/api/organizations/switch', {space: t.space});
    workers.push({tenant: t, logistics, reviewer, owner, nextEligible: 0, nextRecalc: 0});
  }
  const report = {command: 'run-w1', base: BASE, started: new Date().toISOString(), seed: st.seed, concurrency, mix, rounds: [], warmup: [], errors: [], businessConflicts: 0, conflictByGroup: {}, samples: []};
  const save = () => writeFileSync(`${OUT}/w1-result.json`, JSON.stringify(report, null, 2)); save();
  const doOp = async (worker, kind, seq) => {
    const c = worker.logistics, t = worker.tenant;
    const t0 = performance.now();
    let extra = {}, conflict = false;
    try {
      if (kind === 'relation_list') await c.get('/api/relations');
      else if (kind === 'relation_detail') await c.get(`/api/relations/${t.caseInput}?offset=0&limit=20`);
      else if (kind === 'contract_list') await c.get('/api/tariffs');
      else if (kind === 'case_list') await c.get('/api/cases');
      else if (kind === 'alerts_list') await c.get('/api/alerts?limit=20');
      else if (kind === 'eligible_list') await c.get(`/api/cases/eligible?input=${t.caseInput}&offset=0&limit=50`);
      else if (kind === 'recalc') {
        worker.nextRecalc = (worker.nextRecalc || 0) + 1;
        if (worker.nextRecalc % 2 === 1) {
          extra = {group: 'independent'};
          const body = (await c.post(`/api/relations/${t.indInput}/recalculate`, {json: {}, expected: [202]})).json();
          const run = body.runs[0];
          const done = await waitRun(c, run, {expect: 'COMPLETED'});
          extra = {group: 'independent', run, e2eMs: performance.now() - t0, status: done.status};
        } else {
          extra = {group: 'same_source_conflict'};
          const results = await Promise.all(t.conflictInputs.map(async input => {
            try {
              const body = (await c.post(`/api/relations/${input}/recalculate`, {json: {}, expected: [202]})).json();
              return {ok: true, run: body.runs[0]};
            } catch (e) {
              if (e.status === 409) return {ok: false, status: 409, error: e.message.slice(0, 200)};
              throw e;
            }
          }));
          const runs = results.filter(r => r.ok).map(r => r.run);
          const conflicts = results.filter(r => !r.ok).length;
          if (conflicts > 0) {
            report.businessConflicts += conflicts;
            report.conflictByGroup.same_source_conflict = (report.conflictByGroup.same_source_conflict || 0) + conflicts;
          }
          if (runs.length === 0) {
            return {kind, seq, ok: true, conflict: true, status: 409, latencyMs: performance.now() - t0, extra, error: 'same_source_conflict both 409'};
          }
          for (const run of runs) await waitRun(c, run, {expect: 'COMPLETED'});
          extra = {group: 'same_source_conflict', run: runs[0], conflicts, e2eMs: performance.now() - t0, status: 'COMPLETED'};
        }
      } else if (kind === 'cancel') {
        const body = (await c.post(`/api/relations/${t.cancelInput}/recalculate`, {json: {}, expected: [202]})).json();
        const run = body.runs[0];
        const c0 = performance.now();
        const cancel = (await c.post(`/api/relations/runs/${run}/cancel`, {json: {}})).json();
        const cancelMs = performance.now() - c0;
        const term = await waitRun(c, run, {expect: 'CANCELLED'});
        extra = {run, cancelMs, state: cancel.state, terminal: term.status};
      } else if (kind === 'contract_publish') {
        const contract = `C-PERF-MIX-${t.suffix}-${String(seq).padStart(4, '0')}`;
        const id = await publishTariff(worker.owner, worker.reviewer, c, contract);
        extra = {contract, id};
      } else if (kind === 'case_create_submit') {
        const eligible = t.eligible[worker.nextEligible++];
        if (!eligible) throw Error('eligible pool exhausted');
        const created = (await c.formPost('/api/cases', {assessment: eligible.id, amount: eligible.available, title: '性能混合案件', reason: 'W1 混合负载'})).json();
        const detail = (await c.get('/api/cases/' + created.id)).json();
        await c.formPost(`/api/cases/${created.id}/submit`, {version: detail.version ?? 1});
        extra = {caseId: created.id};
      }
      return {kind, seq, ok: true, status: 200, latencyMs: performance.now() - t0, extra, conflict};
    } catch (e) {
      const status = e.status || 0;
      if (status === 409) {
        report.businessConflicts++;
        if (extra.group) report.conflictByGroup[extra.group] = (report.conflictByGroup[extra.group] || 0) + 1;
        return {kind, seq, ok: true, conflict: true, status: 409, latencyMs: performance.now() - t0, extra, error: e.message.slice(0, 200)};
      }
      report.errors.push({kind, seq, status, message: e.message.slice(0, 300)});
      return {kind, seq, ok: false, status, latencyMs: performance.now() - t0, extra, error: e.message.slice(0, 200)};
    }
  };
  for (const w of workers) for (const kind of ['relation_detail', 'contract_list']) report.warmup.push(await doOp(w, kind, 0));
  for (let round = 1; round <= rounds; round++) {
    const item = {round, started: new Date().toISOString(), samples: []};
    report.rounds.push(item);
    let next = 0; const startedAt = performance.now();
    const tasks = workers.map(async (worker) => {
      while (true) {
        const idx = next++; if (idx >= mixKinds.length) break;
        const sample = await doOp(worker, mixKinds[idx], round * 10000 + idx);
        sample.round = round; item.samples.push(sample); report.samples.push(sample);
      }
    });
    await Promise.all(tasks);
    item.durationMs = performance.now() - startedAt;
    const okSamples = item.samples.filter(s => s.ok);
    item.ops = item.samples.length; item.successes = okSamples.length; item.errors = item.samples.filter(s => !s.ok).length;
    item.businessConflicts = item.samples.reduce((n, s) => n + (s.conflict ? 1 : ((s.extra && s.extra.conflicts) || 0)), 0);
    item.opsPerSecond = item.ops / (item.durationMs / 1000);
    const lat = okSamples.filter(s => !s.conflict).map(s => s.latencyMs);
    item.latencyMs = {p50: percentile(lat, .5), p95: percentile(lat, .95), p99: percentile(lat, .99), max: lat.length ? Math.max(...lat) : null};
    const rec = okSamples.filter(s => s.kind === 'recalc' && !s.conflict);
    item.recalcE2eMs = {p50: percentile(rec.map(s => s.extra.e2eMs), .5), p95: percentile(rec.map(s => s.extra.e2eMs), .95), p99: percentile(rec.map(s => s.extra.e2eMs), .99)};
    const can = okSamples.filter(s => s.kind === 'cancel');
    item.cancel = {count: can.length, cancelled: can.filter(s => s.extra.terminal === 'CANCELLED').length, p95: percentile(can.map(s => s.extra.cancelMs), .95)};
    save();
  }
  report.ok = report.errors.length === 0;
  save();
  console.log(JSON.stringify({ok: report.ok, command: 'run-w1', errors: report.errors.length, conflicts: report.businessConflicts, rounds: report.rounds.map(r => ({round: r.round, ops: r.ops, opsPerSecond: r.opsPerSecond, p95: r.latencyMs.p95, errors: r.errors}))}));
}

async function seedLarge() {
  const t = await makeTenant('large', ['owner', 'reviewer', 'logistics']);
  const contract = `C-PERF-LARGE-${t.suffix}`;
  await publishTariff(t.clients.owner, t.clients.reviewer, t.clients.logistics, contract);
  const rows = Number(process.env.PERF_LARGE_ROWS || 100000);
  const imp = await importInput(t.clients.logistics, 'W2 100k input', contract, `LG${t.suffix.slice(0, 2)}-`, rows);
  const done = await waitRun(t.clients.logistics, imp.run, {timeout: 1800000});
  saveState('large', {base: BASE, tenant: t.accounts, space: t.space, contract, input: imp.input, importRun: imp.run, rows, sha256: imp.sha256, importOffset: done.offset, importTotal: done.total});
  console.log(JSON.stringify({ok: true, command: 'seed-large', rows, input: imp.input}));
}

async function runLarge() {
  const st = JSON.parse(readFileSync(stateFile('large'), 'utf8'));
  const logistics = await login(st.tenant.logistics.username, st.tenant.logistics.password);
  await logistics.formPost('/api/organizations/switch', {space: st.space});
  const report = {command: 'run-large', base: BASE, started: new Date().toISOString(), rows: st.rows, input: st.input, rounds: [], errors: [], pollMs: 1000};
  const save = () => writeFileSync(`${OUT}/large-result.json`, JSON.stringify(report, null, 2)); save();
  for (let i = 1; i <= Number(process.env.PERF_LARGE_RUNS || 3); i++) {
    try {
      const t0 = performance.now();
      const body = (await logistics.post(`/api/relations/${st.input}/recalculate`, {json: {}, expected: [202]})).json();
      const submitMs = performance.now() - t0;
      const run = body.runs[0];
      const done = await waitRun(logistics, run, {timeout: 1800000, poll: 1000});
      report.rounds.push({round: i, run, submitMs, e2eMs: performance.now() - t0, status: done.status, offset: done.offset, total: done.total});
    } catch (e) { report.errors.push({round: i, message: e.message.slice(0, 300)}); }
    save();
  }
  report.ok = report.errors.length === 0;
  save();
  console.log(JSON.stringify({ok: report.ok, command: 'run-large', rounds: report.rounds.length}));
}

async function seedIsolation() {
  const t = await makeTenant('iso', ['owner', 'reviewer', 'logistics', 'cashier']);
  const contract = `C-PERF-ISO-${t.suffix}`;
  await publishTariff(t.clients.owner, t.clients.reviewer, t.clients.logistics, contract);
  const imp = await importInput(t.clients.logistics, 'ISO case pool', contract, `IS${t.suffix.slice(0, 2)}-`, 200);
  await waitRun(t.clients.logistics, imp.run, {timeout: 300000});
  const eligible = (await t.clients.logistics.get(`/api/cases/eligible?input=${imp.input}&offset=0&limit=200`)).json();
  const cases = [];
  for (let i = 0; i < 4; i++) {
    const e = eligible[i];
    const created = (await t.clients.logistics.formPost('/api/cases', {assessment: e.id, amount: e.available, title: `隔离场景案件 ${i}`, reason: '文档隔离'})).json();
    let d = (await t.clients.logistics.get('/api/cases/' + created.id)).json();
    await t.clients.logistics.formPost(`/api/cases/${created.id}/submit`, {version: d.version});
    d = (await t.clients.logistics.get('/api/cases/' + created.id)).json(); await t.clients.reviewer.formPost(`/api/cases/${created.id}/approve`, {version: d.version});
    d = (await t.clients.logistics.get('/api/cases/' + created.id)).json(); await t.clients.reviewer.formPost(`/api/cases/${created.id}/register`, {version: d.version, reference: `ISO-REG-${i}`});
    d = (await t.clients.logistics.get('/api/cases/' + created.id)).json(); await t.clients.reviewer.formPost(`/api/cases/${created.id}/decision`, {reference: `ISO-CAR-${i}`, accepted: e.available, note: '认可'});
    cases.push({caseId: created.id, available: e.available, scenario: ['normal', 'ocr_busy', 'model_timeout', 'worker_exit'][i]});
  }
  saveState('isolation', {base: BASE, tenant: t.accounts, space: t.space, input: imp.input, contract, cases});
  console.log(JSON.stringify({ok: true, command: 'seed-isolation', cases: cases.length}));
}

async function runIsolation() {
  const st = JSON.parse(readFileSync(stateFile('isolation'), 'utf8'));
  const scenario = process.env.PERF_SCENARIO || 'normal';
  const caseInfo = st.cases.find(c => c.scenario === scenario) || null;
  const readSessions = [];
  for (const role of ['owner', 'reviewer', 'logistics', 'cashier']) {
    const c = await login(st.tenant[role].username, st.tenant[role].password);
    await c.formPost('/api/organizations/switch', {space: st.space});
    readSessions.push(c);
  }
  const [owner, reviewer, logistics, cashier] = readSessions;
  const ops = ['relation_list', 'relation_detail', 'contract_list', 'case_list', 'eligible_list', 'alerts_list', 'case_detail'];
  const report = {command: 'run-isolation', scenario, base: BASE, started: new Date().toISOString(), opsCount: 200, workers: 4, samples: [], errors: [], settlement: null};
  const caseId = st.cases[0].caseId;
  const doRead = async (i) => {
    const c = readSessions[i % readSessions.length]; const kind = ops[i % ops.length]; const t0 = performance.now();
    try {
      if (kind === 'relation_list') await c.get('/api/relations');
      else if (kind === 'relation_detail') await c.get(`/api/relations/${st.input}?offset=0&limit=20`);
      else if (kind === 'contract_list') await c.get('/api/tariffs');
      else if (kind === 'case_list') await c.get('/api/cases');
      else if (kind === 'eligible_list') await c.get(`/api/cases/eligible?input=${st.input}&offset=0&limit=50`);
      else if (kind === 'alerts_list') await c.get('/api/alerts?limit=20');
      else if (kind === 'case_detail') await c.get('/api/cases/' + caseId);
      return {kind, ok: true, latencyMs: performance.now() - t0};
    } catch (e) { report.errors.push({kind, status: e.status || 0, message: e.message.slice(0, 200)}); return {kind, ok: false, latencyMs: performance.now() - t0}; }
  };
  let next = 0;
  await Promise.all(Array.from({length: 4}, async () => { while (true) { const i = next++; if (i >= 200) break; report.samples.push(await doRead(i)); } }));
  // 人工核销/结案（不依赖文档）
  if (caseInfo) {
    const t0 = performance.now();
    try {
      const pay = await cashier.formPost(`/api/cases/${caseInfo.caseId}/payments`, {reference: `ISO-PAY-${scenario}`, amount: caseInfo.available, note: '隔离场景到账'});
      const d = (await logistics.get('/api/cases/' + caseInfo.caseId)).json();
      const close = await reviewer.formPost(`/api/cases/${caseInfo.caseId}/close`, {version: d.version, reason: '隔离场景结案'});
      report.settlement = {ok: pay.status === 200 && close.status === 200, ms: performance.now() - t0};
    } catch (e) { report.errors.push({kind: 'settlement', status: e.status || 0, message: e.message.slice(0, 200)}); report.settlement = {ok: false, ms: performance.now() - t0}; }
  }
  const lat = report.samples.filter(s => s.ok).map(s => s.latencyMs);
  report.okSamples = report.samples.filter(s => s.ok).length;
  report.errorCount = report.errors.length;
  report.latencyMs = {p50: percentile(lat, .5), p95: percentile(lat, .95), p99: percentile(lat, .99), max: lat.length ? Math.max(...lat) : null};
  report.ok = report.errors.length === 0;
  writeFileSync(`${OUT}/isolation-${scenario}.json`, JSON.stringify(report, null, 2));
  console.log(JSON.stringify({ok: report.ok, scenario, p95: report.latencyMs.p95, p99: report.latencyMs.p99, errors: report.errorCount, settlement: report.settlement}));
}

async function busyUpload() {
  const st = JSON.parse(readFileSync(stateFile('isolation'), 'utf8'));
  const logistics = await login(st.tenant.logistics.username, st.tenant.logistics.password);
  await logistics.formPost('/api/organizations/switch', {space: st.space});
  const file = process.env.PERF_UPLOAD_FILE || 'fixtures/acceptance/scanned.pdf';
  const bytes = readFileSync(file);
  const n = Number(process.env.PERF_UPLOAD_COUNT || 8);
  const t0 = performance.now();
  const results = await Promise.all(Array.from({length: n}, async () => {
    const fd = new FormData(); fd.append('file', new Blob([bytes], {type: 'application/pdf'}), 'scanned.pdf');
    const res = await logistics.post('/api/tariffs/uploads', {multipart: fd, expected: [200, 503]});
    return {status: res.status, taskId: res.status === 200 ? res.json().taskId : null};
  }));
  const out = {command: 'busy-upload', file, count: n, elapsedMs: performance.now() - t0, statuses: results.map(r => r.status), tasks: results.map(r => r.taskId).filter(Boolean)};
  writeFileSync(`${OUT}/busy-upload.json`, JSON.stringify(out, null, 2));
  console.log(JSON.stringify({ok: true, ...out}));
}

const commands = {'seed-w2': seedW2, 'run-w2': runW2, 'seed-w1': seedW1, 'run-w1': runW1, 'seed-large': seedLarge, 'run-large': runLarge, 'seed-isolation': seedIsolation, 'run-isolation': runIsolation, 'busy-upload': busyUpload};
if (!commands[cmd]) throw Error('unknown command ' + cmd);
await commands[cmd]();
