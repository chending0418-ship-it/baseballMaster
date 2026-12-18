import { test } from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { mkdtempSync, rmSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createLiveServer, BASE, HOUR } from '../server.mjs';
import { snapshot, uiSnapshot } from './fixture.mjs';

async function setup(t, options = {}) {
  let clock = Date.now();
  const app = createLiveServer({ now: () => clock, ...options });
  await new Promise(resolve => app.server.listen(0, '127.0.0.1', resolve));
  const origin = `http://127.0.0.1:${app.server.address().port}`;
  t.after(() => new Promise(resolve => app.server.close(resolve)));
  const token = randomBytes(32).toString('hex');
  async function request(method, path = '/api/sessions', body, secret = token) {
    const r = await fetch(origin + BASE + path, { method, headers: { ...(secret ? { Authorization: 'Bearer ' + secret } : {}), ...(body ? { 'Content-Type': 'application/json' } : {}) }, body: body ? JSON.stringify(body) : undefined });
    return { status: r.status, headers: r.headers, data: r.headers.get('content-type')?.includes('json') ? await r.json() : await r.text() };
  }
  const create = async (s = snapshot(), extra = {}) => request('POST', undefined, { requestID: randomUUID(), createdAt: clock, snapshot: s, ...extra });
  return { ...app, origin, request, create, token, now: () => clock, advance: ms => { clock += ms; } };
}
test('2.2 public rules, clock, lineups, stats and per-record situations survive reads and upgrade an existing link', async t => {
  const a = await setup(t); const c = await a.create(); const path = '/api/sessions/' + c.data.code;
  const upgraded = uiSnapshot(2);
  assert.equal((await a.request('PUT', path, upgraded)).status, 200);
  assert.deepEqual((await a.request('GET', path)).data.snapshot, upgraded);
  assert.deepEqual(upgraded.entries[0].situation.bases, [1]);
  assert.deepEqual(upgraded.entries.at(-1).situation.bases, [1, 2]);
  const nullable = uiSnapshot(3);
  for (const k of ['hasStarted', 'rules', 'clock', 'batterStats', 'nextBatters']) nullable[k] = null;
  for (const side of [nullable.home, nullable.away]) for (const k of ['shortName', 'playedInnings', 'lineup', 'pitcherID']) side[k] = null;
  assert.equal((await a.request('PUT', path, nullable)).status, 200);
  assert.equal((await a.request('PUT', path, snapshot(4))).status, 200);
});
test('2.2 nested private fields and invalid new values never replace the valid snapshot', async t => {
  const a = await setup(t); const original = uiSnapshot(); const c = await a.create(original);
  const path = '/api/sessions/' + c.data.code;
  const changes = [
    s => { s.rules.private = 'private'; }, s => { s.clock.private = 'private'; },
    s => { s.batterStats.private = 'private'; }, s => { s.home.lineup[0].player.email = 'private'; },
    s => { s.home.lineup[0].private = 'private'; }, s => { s.nextBatters[0].player.email = 'private'; },
    s => { s.nextBatters[0].private = 'private'; }, s => { s.entries[0].situation.private = 'private'; },
    s => { s.entries[0].details[0].situation.private = 'private'; },
    s => { s.clock.elapsedSeconds = -1; }, s => { s.batterStats.hits = 3; },
    s => { s.home.playedInnings.pop(); }, s => { s.home.lineup.push(s.home.lineup[0]); },
    s => { s.nextBatters.push(s.nextBatters[0]); }, s => { s.entries[0].situation.bases = [1, 1]; },
    s => { s.entries[0].situation.bases = [4]; }, s => { s.hasStarted = 'true'; }
  ];
  for (const change of changes) { const invalid = uiSnapshot(2); change(invalid); assert.equal((await a.request('PUT', path, invalid)).status, 400); }
  assert.deepEqual((await a.request('GET', path)).data.snapshot, original);
});
test('creation, conditional reads, updates, heartbeat and no public write permission', async t => {
  const a = await setup(t); const created = await a.create(); assert.equal(created.status, 201);
  const path = '/api/sessions/' + created.data.code;
  const read = await a.request('GET', path, undefined, null);
  assert.equal(read.data.snapshot.batter.number, '00'); assert.equal(read.headers.get('cache-control'), 'no-store');
  assert.equal(JSON.stringify(read.data).includes(a.token), false);
  assert.equal((await a.request('PUT', path, snapshot(2), null)).status, 401);
  assert.equal((await a.request('DELETE', path, undefined, 'f'.repeat(64))).status, 403);
  assert.equal((await a.request('GET', path + '?since=1')).data.unchanged, true);
  a.advance(10000); const heartbeat = await a.request('POST', path);
  assert.equal(heartbeat.data.revision, 1); assert.equal(heartbeat.data.lastSeen, a.now());
  const next = snapshot(2); next.balls = 2;
  assert.equal((await a.request('PUT', path, next)).status, 200);
  assert.equal((await a.request('GET', path)).data.snapshot.balls, 2);
});
test('idempotency, out-of-order requests and atomic undo remove original records', async t => {
  const a = await setup(t); const requestID = randomUUID(); const created = await a.create(snapshot(), { requestID });
  assert.equal((await a.create(snapshot(), { requestID })).data.code, created.data.code); assert.equal(a.count(), 1);
  const path = '/api/sessions/' + created.data.code;
  const updated = snapshot(2); updated.entries.pop(); updated.balls = 0;
  assert.equal((await a.request('PUT', path, updated)).status, 200);
  assert.equal((await a.request('PUT', path, updated)).status, 200);
  assert.equal((await a.request('PUT', path, snapshot())).status, 409);
  assert.equal((await a.request('PUT', path, snapshot(2))).status, 409);
  const read = (await a.request('GET', path)).data.snapshot;
  assert.equal(read.entries.length, 3); assert.equal(read.balls, 0); assert.equal(read.revision, 2);
});
test('batting order follows corrected snapshots, undo and v1 snapshots without the optional field', async t => {
  const a = await setup(t); const c = await a.create(); const path = '/api/sessions/' + c.data.code;
  assert.equal((await a.request('GET', path)).data.snapshot.batterOrder, 4);
  const corrected = snapshot(2); corrected.batterOrder = 7; corrected.batter.name = '更正打者'; corrected.batter.number = '00/0';
  assert.equal((await a.request('PUT', path, corrected)).status, 200);
  assert.deepEqual((await a.request('GET', path)).data.snapshot, corrected);
  assert.equal((await a.request('PUT', path, snapshot(3))).status, 200);
  assert.equal((await a.request('GET', path)).data.snapshot.batterOrder, 4);
  const legacy = snapshot(4); delete legacy.batterOrder;
  assert.equal((await a.request('PUT', path, legacy)).status, 200);
  assert.deepEqual((await a.request('GET', path)).data.snapshot, legacy);
  const unknown = snapshot(5); unknown.batterOrder = null;
  assert.equal((await a.request('PUT', path, unknown)).status, 200);
});
test('invalid batting orders cannot replace the last valid public snapshot', async t => {
  const a = await setup(t); const c = await a.create(); const path = '/api/sessions/' + c.data.code;
  for (const value of [0, -1, 1.5, '4', true, 1000]) {
    assert.equal((await a.request('PUT', path, { ...snapshot(2), batterOrder: value })).status, 400);
  }
  assert.equal((await a.request('PUT', path, { ...snapshot(2), batter: null })).status, 400);
  assert.equal((await a.request('PUT', path, { ...snapshot(2), isFinal: true, endedAt: a.now() })).status, 400);
  assert.deepEqual((await a.request('GET', path)).data.snapshot, snapshot());
  const final = { ...snapshot(2), isFinal: true, endedAt: a.now(), batterOrder: null };
  assert.equal((await a.request('PUT', path, final)).status, 200);
  assert.equal((await a.request('GET', path)).data.snapshot.batterOrder, null);
});
test('completion expires exactly one hour after end, revisions/heartbeats cannot extend it or resurrect it', async t => {
  const a = await setup(t); const c = await a.create(); const path = '/api/sessions/' + c.data.code;
  const final = snapshot(2); final.isFinal = true; final.batterOrder = null; final.endedAt = a.now() - 10000;
  const end = await a.request('PUT', path, final); const expiry = end.data.expiresAt;
  a.advance(20000); final.revision = 3; final.endedAt = a.now();
  assert.equal((await a.request('PUT', path, final)).data.expiresAt, expiry);
  assert.equal((await a.request('POST', path)).data.expiresAt, expiry);
  a.advance(expiry - a.now()); a.sweep(); assert.equal(a.count(), 0);
  assert.equal((await a.request('GET', path)).status, 404);
  assert.equal((await a.request('PUT', path, snapshot(4))).status, 410);
  assert.equal((await a.request('POST', path)).status, 410);
  assert.equal((await a.request('GET', '/' + c.data.code)).status, 410);
});
test('reopening within one hour retains URL; offline idle session expires without client cooperation', async t => {
  const a = await setup(t); const c = await a.create(); const path = '/api/sessions/' + c.data.code;
  const final = snapshot(2); final.isFinal = true; final.batterOrder = null; final.endedAt = a.now(); await a.request('PUT', path, final);
  a.advance(120000); assert.equal((await a.request('PUT', path, snapshot(3))).data.expiresAt, a.now() + HOUR);
  a.advance(HOUR); a.sweep(); assert.equal(a.count(), 0); assert.equal((await a.request('GET', path)).status, 404);
});
test('late terminal upload immediately deletes; manual deletion including lost creation response is idempotent', async t => {
  const a = await setup(t); const requestID = randomUUID(); const c = await a.create(snapshot(), { requestID }); const path = '/api/sessions/' + c.data.code;
  const final = snapshot(2); final.isFinal = true; final.batterOrder = null; final.endedAt = a.now() - HOUR;
  assert.equal((await a.request('PUT', path, final)).status, 410); assert.equal(a.count(), 0);
  await a.create(snapshot(), { requestID: randomUUID() });
  const lostID = randomUUID(); const lost = await a.create(snapshot(), { requestID: lostID });
  assert.equal((await a.request('DELETE', undefined, { requestID: lostID })).status, 200);
  assert.equal((await a.request('DELETE', undefined, { requestID: lostID })).status, 200);
  assert.equal((await a.request('GET', '/api/sessions/' + lost.data.code)).status, 404);
});
test('invalid schema, body limits, old creation, capacity and create rate limit', async t => {
  const a = await setup(t, { maxSessions: 1 });
  assert.equal((await a.create({ ...snapshot(), teams: ['private roster'] })).status, 400);
  assert.equal((await a.create(snapshot(), { createdAt: a.now() - HOUR })).status, 400);
  const invalid = snapshot(); invalid.home.runs = 900; assert.equal((await a.create(invalid)).status, 400);
  assert.equal((await a.create({ ...snapshot(), notice: 'x'.repeat(2 * 1024 * 1024) })).status, 413);
  assert.equal((await a.create()).status, 201); assert.equal((await a.create()).status, 503);
  const b = await setup(t, { createLimit: 1 }); await b.create(); assert.equal((await b.create()).status, 429);
});
test('startup removes expired disk content and secure_delete clears payload bytes', async t => {
  const directory = mkdtempSync(join(tmpdir(), 'bm-live-')); t.after(() => rmSync(directory, { recursive: true, force: true }));
  const dbPath = join(directory, 'live.sqlite'); const a = await setup(t, { dbPath });
  const s = snapshot(); s.home.name = 'UNIQUE_PAYLOAD_ERASE_CHECK'; await a.create(s);
  assert.equal(readFileSync(dbPath).includes('UNIQUE_PAYLOAD_ERASE_CHECK'), true);
  // Separate service instance simulates a restart after the deadline; no requests needed to trigger expiry.
  const b = createLiveServer({ dbPath, now: () => a.now() + HOUR });
  assert.equal(b.count(), 0); assert.equal(readFileSync(dbPath).includes('UNIQUE_PAYLOAD_ERASE_CHECK'), false);
  b.server.emit('close');
});
test('base path, nested viewer, security headers and script routes', async t => {
  const a = await setup(t); const c = await a.create();
  for (const p of ['', '/', '/' + c.data.code, '/app.js', '/style.css']) assert.equal((await a.request('GET', p)).status, 200);
  assert.equal((await a.request('GET', '/api/sessions')).status, 404); // No game directory.
  assert.equal((await a.request('GET', '/../../server.mjs')).status, 404);
  assert.match((await a.request('GET', '/' + c.data.code)).headers.get('content-security-policy'), /frame-ancestors 'none'/);
});
test('five concurrent games / 250 spectators with conditional refresh and writes', async t => {
  const a = await setup(t); const codes = [];
  for (let i = 0; i < 5; i++) codes.push((await a.create({ ...snapshot(), gameID: 'game-' + i })).data.code);
  const begin = performance.now();
  const results = await Promise.all(Array.from({ length: 250 }, (_, i) => a.request('GET', '/api/sessions/' + codes[i % 5] + '?since=1')));
  assert.ok(results.every(r => r.status === 200 && r.data.unchanged));
  const writes = await Promise.all(codes.map((code, i) => a.request('PUT', '/api/sessions/' + code, { ...snapshot(2), gameID: 'game-' + i })));
  assert.ok(writes.every(r => r.status === 200 && r.data.revision === 2));
  t.diagnostic(`250 simultaneous conditional reads: ${Math.round(performance.now() - begin)} ms; errors: 0`);
});

test('long game snapshot stays atomic and strictly rejects nested/private fields', async t => {
  const a = await setup(t);
  const long = snapshot();
  long.entries = Array.from({ length: 1000 }, (_, i) => ({ ...long.entries[0], id: 'pa-' + i, appearanceID: 'pa-' + i, summary: '长比赛逐打席记录 ' + i }));
  const c = await a.create(long); assert.equal(c.status, 201);
  const path = '/api/sessions/' + c.data.code;
  assert.equal((await a.request('GET', path)).data.snapshot.entries.length, 1000);
  const invalid = structuredClone(long); invalid.revision = 2; invalid.batter.privateEmail = 'not-for-publishing';
  assert.equal((await a.request('PUT', path, invalid)).status, 400);
  assert.equal((await a.request('GET', path)).data.revision, 1);
  const other = { ...long, revision: 2, gameID: 'another-game' };
  assert.equal((await a.request('PUT', path, other)).status, 409);
});

test('slow overlapping upload cannot overwrite a newer revision or revive a deleted row', async t => {
  const { request: httpRequest } = await import('node:http');
  const a = await setup(t); const c = await a.create(); const path = '/api/sessions/' + c.data.code;
  async function slowUpload(during) {
    const payload = JSON.stringify(snapshot(2));
    let outgoing;
    const response = new Promise((resolve, reject) => {
      outgoing = httpRequest(a.origin + BASE + path, { method: 'PUT', headers: { Authorization: 'Bearer ' + a.token, 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(payload) } }, r => { r.resume(); r.on('end', () => resolve(r.statusCode)); });
      outgoing.on('error', reject); outgoing.write(payload.slice(0, 20));
    });
    await new Promise(resolve => setTimeout(resolve, 10));
    await during(); outgoing.end(payload.slice(20)); return response;
  }
  assert.equal(await slowUpload(() => a.request('PUT', path, snapshot(3))), 409);
  assert.equal((await a.request('GET', path)).data.revision, 3);
  assert.equal(await slowUpload(() => a.request('DELETE', path)), 410);
  assert.equal((await a.request('GET', path)).status, 404);
});

test('viewer and link titles follow each game, escape names, and disappear on expiry', async t => {
  const a = await setup(t);
  const first = snapshot(); first.away.name = '客队 & <script> $& $1'; first.home.name = '主队 "甲"';
  const created = await a.create(first); assert.equal(created.status, 201);
  const path = '/' + created.data.code;
  const html = await a.request('GET', path, undefined, null);
  assert.equal(html.headers.get('cache-control'), 'no-store');
  assert.ok(html.data.includes('<title>客队 &amp; &lt;script&gt; $&amp; $1 vs 主队 &quot;甲&quot;｜文字直播</title>'));
  assert.ok(html.data.includes('property="og:title" content="客队 &amp; &lt;script&gt; $&amp; $1 vs 主队 &quot;甲&quot;｜文字直播"'));
  assert.ok(!html.data.includes(a.token));
  const other = snapshot(); other.gameID = 'other'; other.away.name = '乙队'; other.home.name = '丙队';
  const second = await a.create(other);
  assert.match((await a.request('GET', '/' + second.data.code)).data, /<title>乙队 vs 丙队｜文字直播<\/title>/);
  const updated = snapshot(2); updated.away.name = '主队 "甲"'; updated.home.name = '客队更名';
  assert.equal((await a.request('PUT', '/api/sessions/' + created.data.code, updated)).status, 200);
  assert.match((await a.request('GET', path)).data, /<title>主队 &quot;甲&quot; vs 客队更名｜文字直播<\/title>/);
  await a.request('DELETE', '/api/sessions/' + created.data.code);
  const gone = await a.request('GET', path); assert.equal(gone.status, 410); assert.ok(!gone.data.includes('客队更名'));
  a.advance(HOUR + 1);
  const expired = await a.request('GET', '/' + second.data.code); assert.equal(expired.status, 410); assert.ok(!expired.data.includes('乙队 vs 丙队'));
});

test('2.3 slow pitch rule choices and actual counts survive the public projection', async t => {
  const a = await setup(t), state = uiSnapshot();
  state.mode = 'slowPitch'; state.balls = 1; state.strikes = 1; state.pitchCount = 0;
  state.rules = {scheduledInnings: 6, timeLimitMinutes: 90, competitionFormat: 'timed', initialBalls: 1, initialStrikes: 1,
    twoStrikeFoulPolicy: 'oneExtraFoul', fieldersCount: 10, rulesVersion: 2, extraFoulUsed: false};
  state.away.lineup = Array.from({length:12}, (_, i) => ({player:{id:`away-${i}`,name:`客队球员${i+1}`,number:String(i+1)},order:i+1,position:i===9?'自由人':i>=10?'打击':'守备'}));
  const created = await a.create(state); assert.equal(created.status, 201);
  const read = await a.request('GET', `/api/sessions/${created.data.code}`, undefined, null);
  assert.equal(read.status, 200); assert.equal(read.data.snapshot.mode, 'slowPitch');
  assert.equal(read.data.snapshot.away.lineup.length, 12); assert.equal(read.data.snapshot.pitchCount, 0);
  assert.deepEqual(read.data.snapshot.rules, state.rules);
  for (const change of [r=>r.initialBalls=4,r=>r.initialStrikes=3,r=>r.twoStrikeFoulPolicy='unlimited',r=>r.competitionFormat='guess',r=>r.extraFoulUsed='yes']) {
    const invalid=structuredClone(state); change(invalid.rules); assert.equal((await a.create(invalid)).status, 400);
  }
});

test('public reads reconcile a stale leadoff hitter using the active half and player identity', async t => {
  const a = await setup(t);
  const state = uiSnapshot();
  const visitor = state.away.lineup[3];
  const homeLeadoff = state.home.lineup[0];
  homeLeadoff.player.number = visitor.player.number;
  state.batter = homeLeadoff.player;
  state.batterOrder = 1;
  const current = state.entries.at(-1);
  const created = await a.create(state);
  const path = '/api/sessions/' + created.data.code;
  async function readChanged() {
    state.revision++;
    assert.equal((await a.request('PUT', path, state)).status, 200);
    return (await a.request('GET', path, undefined, null)).data.snapshot;
  }
  function expectBatter(view, slot) {
    assert.deepEqual(view.batter, slot?.player ?? null);
    assert.equal(view.batterOrder, slot?.order ?? null);
  }
  const original = (await a.request('GET', path, undefined, null)).data.snapshot;
  expectBatter(original, visitor);
  assert.deepEqual(original.nextBatters.map(row => row.order), [5, 6]);
  assert.equal(original.batterStats, null);

  delete current.order;
  expectBatter(await readChanged(), visitor);
  current.inning--;
  expectBatter(await readChanged(), null);

  current.inning = state.inning;
  state.isTop = current.isTop = false;
  const homeSixth = state.home.lineup[5];
  current.player = homeSixth.player;
  current.order = homeSixth.order;
  state.batter = state.away.lineup[0].player;
  expectBatter(await readChanged(), homeSixth);

  state.batter = homeLeadoff.player;
  expectBatter(await readChanged(), homeSixth);
  current.status = 'completed';
  expectBatter(await readChanged(), homeLeadoff);
  current.status = 'current';
  current.player = homeLeadoff.player;
  current.order = 1;
  expectBatter(await readChanged(), homeLeadoff);

  // If a known defensive player is supplied but the evidence is absent or
  // ambiguous, suppress the card rather than choosing by name or jersey number.
  state.batter = state.away.lineup[0].player;
  state.away.lineup[0].order = null;
  state.currentAppearanceID = null;
  const unknown = await readChanged();
  expectBatter(unknown, null);
  assert.deepEqual(unknown.nextBatters, []);
  state.currentAppearanceID = current.appearanceID;
  current.order = 3;
  expectBatter(await readChanged(), null);
});
