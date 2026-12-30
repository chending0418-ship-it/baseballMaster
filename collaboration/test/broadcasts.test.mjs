import test from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createCollaborationServer, CollaborationStore, BASE } from '../server.mjs';
import { uiSnapshot } from '../../live/test/fixture.mjs';

test('stable team sources start empty, follow one match, switch explicitly and stay separate from text live', async t => {
  let now = Date.now();
  const app = createCollaborationServer({ now: () => now });
  await new Promise(resolve => app.server.listen(0, '127.0.0.1', resolve));
  t.after(async () => {
    app.server.closeAllConnections();
    await new Promise(resolve => app.server.close(resolve));
    app.store.close();
  });
  const origin = 'http://127.0.0.1:' + app.server.address().port;
  async function request(method, path, body, key) {
    const headers = { 'X-BM-Protocol': '1', 'Content-Type': 'application/json' };
    if (key) headers.Authorization = 'Bearer ' + key;
    const res = await fetch(origin + BASE + path, { method, headers, body: body && JSON.stringify(body) });
    return { status: res.status, data: await res.json() };
  }
  const token = () => randomBytes(32).toString('base64url');
  const admin = token();
  const other = token();
  const op = body => ({ operationID: randomUUID(), ...body });
  await request('POST', '/devices', { label: 'admin' }, admin);
  await request('POST', '/devices', { label: 'other' }, other);
  const { data: { teamID } } = await request('POST', '/teams', op({ name: '测试队', nickname: '记录员' }), admin);
  const route = '/teams/' + teamID + '/broadcast';
  const access = () => request('GET', route, undefined, admin);
  assert.equal((await request('GET', route, undefined, other)).status, 404);
  const { data: { code } } = await access();
  const read = (suffix = '') => request('GET', '/broadcast/' + code + suffix);
  assert.equal((await read()).data.active, false);
  assert.equal((await access()).data.code, code);

  const a = uiSnapshot(), b = uiSnapshot();
  a.gameID = randomUUID(); b.gameID = randomUUID();
  const upload = (snapshot, extra = {}) => request('PUT', route, { snapshot, ...extra }, admin);
  assert.equal((await upload({ ...a, hasStarted: false })).status, 409);
  assert.equal((await upload(a, { pitching: { strikes: 17, strikeouts: 2 } })).data.selected, true);
  const first = (await read()).data;
  assert.equal(first.snapshot.gameID, a.gameID);
  assert.equal(first.box.pitching[0].values.strikes, 17);
  assert.equal((await request('GET', '/live/' + code)).status, 404);
  assert.equal((await read('?since=' + encodeURIComponent(first.revision))).data.snapshot, undefined);
  assert.equal((await upload({ ...a, strikes: 2 })).status, 409);
  assert.equal((await upload({ ...a, revision: 2, strikes: 2 })).data.selected, true);
  assert.equal((await read()).data.snapshot.strikes, 2);
  assert.equal((await upload(b)).data.selected, false);
  assert.equal((await upload(b, { expectedGameID: randomUUID() })).data.selected, false);
  assert.equal((await upload(b, { expectedGameID: a.gameID.toUpperCase() })).data.selected, true);
  assert.equal((await read()).data.snapshot.gameID, b.gameID);
  assert.equal((await upload({ ...a, revision: 3 })).data.selected, false);

  const final = { ...b, revision: 2, batterOrder: null, isFinal: true, endedAt: now };
  assert.equal((await upload(final)).data.selected, true);
  now += 59_000;
  assert.equal((await upload({ ...final, revision: 3 })).data.selected, true);
  assert.equal((await read()).data.snapshot.isFinal, true);
  now += 1001;
  assert.equal((await read()).data.active, false);
  assert.equal((await access()).data.code, code);
  assert.equal((await upload({ ...a, revision: 4 })).data.selected, false);
  const c = { ...a, gameID: randomUUID() };
  assert.equal((await upload(c)).data.selected, true);
  const wrongSide = { ...c, revision: 2, batter: c.home.lineup[0].player, batterOrder: 1 };
  assert.equal((await upload(wrongSide)).data.selected, true);
  const corrected = (await read()).data.snapshot;
  assert.deepEqual(corrected.batter, c.away.lineup[3].player);
  assert.equal(corrected.batterOrder, 4);
  assert.equal(corrected.batterStats, null);

  const { data: rotated } = await request('POST', route + '/rotate', { expectedCode: code }, admin);
  assert.notEqual(rotated.code, code);
  assert.equal((await read()).status, 404);
  assert.equal((await request('GET', '/broadcast/' + rotated.code)).data.snapshot.gameID, c.gameID);
});

test('restart keeps the selected match and its revision while the live payload stays temporary', t => {
  const dir = mkdtempSync(join(tmpdir(), 'team-broadcast-'));
  t.after(() => rmSync(dir, { force: true, recursive: true }));
  const database = join(dir, 'team.sqlite');
  const key = randomBytes(32).toString('base64url');
  let now = Date.now();
  const options = { database, now: () => now };
  const old = { ...uiSnapshot(), gameID: randomUUID() };
  const selected = { ...old, gameID: randomUUID(), revision: 2, balls: 1 };
  const next = { ...old, gameID: randomUUID() };
  const first = new CollaborationStore(options);
  let code, teamID, deviceID, cursor;
  try {
    ({ deviceID } = first.register(key, { label: '测试设备' }));
    ({ teamID } = first.createTeam(deviceID, { operationID: randomUUID(), name: '固定链接球队', nickname: '记录员' }));
    ({ code } = first.broadcasts.sources(teamID, deviceID));
    assert.equal(first.broadcasts.publish(teamID, deviceID, { snapshot: old }).selected, true);
    assert.equal(first.broadcasts.publish(teamID, deviceID, { snapshot: selected, expectedGameID: old.gameID }).selected, true);
    cursor = first.broadcasts.read(code).revision;
  } finally { first.close(); }

  const reopened = new CollaborationStore(options);
  try {
    assert.deepEqual(reopened.broadcasts.sources(teamID, deviceID), { code, activeGameID: selected.gameID, activeMatch: null });
    assert.equal(reopened.broadcasts.read(code).active, false);
    const put = (snapshot, fields = {}) => reopened.broadcasts.publish(teamID, deviceID, { snapshot, ...fields });
    assert.equal(put(old).selected, false);
    assert.equal(put(next).selected, false);
    assert.equal(put(old, { expectedGameID: old.gameID }).selected, false);
    assert.throws(() => put({ ...selected, revision: 1 }), error => error.code === 'broadcast_revision');
    assert.throws(() => put({ ...selected, balls: 0 }), error => error.code === 'broadcast_revision');
    assert.equal(reopened.broadcasts.read(code).active, false);
    assert.equal(put(selected).selected, true);
    const resumed = reopened.broadcasts.read(code, cursor);
    assert.notEqual(resumed.revision, cursor);
    assert.equal(resumed.snapshot.gameID, selected.gameID);
    assert.equal(resumed.snapshot.balls, 1);

    const final = { ...selected, revision: 3, batterOrder: null, isFinal: true, endedAt: now };
    assert.equal(put(final).selected, true);
  } finally { reopened.close(); }

  now += 59_000;
  const afterFinal = new CollaborationStore(options);
  try {
    const put = snapshot => afterFinal.broadcasts.publish(teamID, deviceID, { snapshot });
    const final = { ...selected, revision: 3, batterOrder: null, isFinal: true, endedAt: now - 59_000 };
    assert.equal(put(final).selected, true);
    now += 1_001;
    assert.equal(afterFinal.broadcasts.read(code).active, false);
    assert.equal(put(old).selected, false);
    assert.equal(put(next).selected, true);
    assert.equal(afterFinal.broadcasts.publish(teamID, deviceID, { snapshot: old, expectedGameID: next.gameID }).selected, true);
    assert.equal(afterFinal.broadcasts.read(code).snapshot.gameID, old.gameID);
  } finally { afterFinal.close(); }
});

test('pre-upgrade links wait for explicit selection instead of airing the first reconnecting match', t => {
  const dir = mkdtempSync(join(tmpdir(), 'team-broadcast-legacy-'));
  t.after(() => rmSync(dir, { force: true, recursive: true }));
  const database = join(dir, 'team.sqlite');
  const legacy = new CollaborationStore({ database });
  let code, teamID, deviceID;
  try {
    ({ deviceID } = legacy.register(randomBytes(32).toString('base64url'), { label: '旧版设备' }));
    ({ teamID } = legacy.createTeam(deviceID, { operationID: randomUUID(), name: '原有球队', nickname: '记录员' }));
    ({ code } = legacy.broadcasts.sources(teamID, deviceID));
    legacy.db.exec(`DROP TABLE team_broadcast_selection; DROP TABLE team_broadcast_displaced;
      DROP TABLE team_broadcast_confirmation;
      DELETE FROM metadata WHERE key='teamBroadcastSelectionV1';`);
  } finally { legacy.close(); }

  const upgraded = new CollaborationStore({ database });
  try {
    const old = { ...uiSnapshot(), gameID: randomUUID() };
    const selected = { ...old, gameID: randomUUID() };
    assert.equal(upgraded.broadcasts.sources(teamID, deviceID).code, code);
    assert.equal(upgraded.broadcasts.publish(teamID, deviceID, { snapshot: old }).selected, false);
    assert.equal(upgraded.broadcasts.read(code).active, false);
    assert.equal(upgraded.broadcasts.publish(teamID, deviceID, { snapshot: selected, expectedGameID: null }).selected, true);
    assert.equal(upgraded.broadcasts.read(code).snapshot.gameID, selected.gameID);
    assert.equal(upgraded.broadcasts.publish(teamID, deviceID, { snapshot: selected }).selected, true);
  } finally { upgraded.close(); }
});

test('fixed source verifies the pre-correction digest once, then binds retries to the full publication across restarts', t => {
  const dir = mkdtempSync(join(tmpdir(), 'broadcast-digest-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const options = { database: join(dir, 'test.sqlite') };
  const snapshot = uiSnapshot(9);
  delete snapshot.clock;
  snapshot.gameID = '12345678-1234-4123-8123-123456789abc';
  snapshot.batter = snapshot.home.lineup[0].player;
  snapshot.batterOrder = 1;
  const pitching = { strikes: 17, strikeouts: 2 };
  // Captured from this synthetic input with the archived 2026-12-20 service.
  const legacy = '85d4893cf7a25a68ce66b25a66daff026b12607a6f31ad399f52a688df617cb2';
  let store = new CollaborationStore(options);
  t.after(() => store.close());
  const { deviceID } = store.register(randomBytes(32).toString('base64url'), { label: '记分设备' });
  const { teamID } = store.createTeam(deviceID, { operationID: randomUUID(), name: '合成球队', nickname: '记录员' });
  const { code } = store.broadcasts.sources(teamID, deviceID);
  const put = (state, line = pitching) => store.broadcasts.publish(teamID, deviceID, { snapshot: state, pitching: line });
  const conflict = f => assert.throws(f, e => e.status === 409 && e.code === 'broadcast_revision');
  const restart = () => { store.close(); store = new CollaborationStore(options); };
  assert.equal(put(snapshot).selected, true);
  const savedDigest = () => store.db.prepare('SELECT digest FROM team_broadcast_selection WHERE team_id=?').get(teamID).digest;
  assert.equal(savedDigest(), legacy);
  store.db.exec('ALTER TABLE team_broadcast_selection DROP COLUMN publication_receipt');
  restart();
  conflict(() => put({ ...snapshot, revision: 8 }));
  conflict(() => put({ ...snapshot, strikes: 2 }));
  conflict(() => put(snapshot, { ...pitching, strikes: 18 }));
  assert.equal(store.broadcasts.read(code).active, false);
  assert.equal(put(snapshot).selected, true);
  assert.equal(savedDigest(), legacy);
  const corrected = store.broadcasts.read(code);
  assert.deepEqual(corrected.snapshot.batter, snapshot.away.lineup[3].player);
  assert.equal(corrected.snapshot.batterOrder, 4);
  assert.equal(corrected.snapshot.batterStats, null);
  assert.deepEqual(corrected.box.pitching[0].values, pitching);
  restart();
  // Even edits which would have produced the same original or corrected
  // compact projection cannot bypass revision checks after the migration.
  const changed = structuredClone(snapshot);
  changed.entries.at(-1).order = 3;
  conflict(() => put(changed));
  conflict(() => put({ ...snapshot, batter: snapshot.home.lineup[1].player }));
  conflict(() => put(snapshot, { ...pitching, strikeouts: 3 }));
  assert.equal(put(snapshot).selected, true);

  // A rollback writer updated only the original columns for revision 10.
  // Its revision 9 receipt remains on disk and must not block this retry.
  const rolledBack = 'a37561e25b79574274d1b5106bdb182608410bb074006a639fe42063f2057ab8';
  store.db.prepare('UPDATE team_broadcast_selection SET revision=10, digest=? WHERE team_id=?').run(rolledBack, teamID);
  restart();
  conflict(() => put(snapshot));
  conflict(() => put({ ...snapshot, revision: 10 }));
  const resumed = { ...snapshot, revision: 10, strikes: 2 };
  assert.equal(put(resumed).selected, true);
  assert.equal(savedDigest(), rolledBack);
  assert.equal(store.broadcasts.read(code).snapshot.strikes, 2);
  conflict(() => put({ ...resumed, entries: [] }));
  assert.equal(put({ ...resumed, revision: 11, balls: 3 }).selected, true);
  const next = { ...snapshot, gameID: randomUUID() };
  assert.equal(put(next).selected, false);
  assert.equal(store.broadcasts.publish(teamID, deviceID, { snapshot: next, expectedGameID: snapshot.gameID }).selected, true);
  assert.equal(put({ ...snapshot, revision: 12 }).selected, false);
});

test('680fc711 retries use its exact batter correction before upgrading to a strict full receipt', t => {
  const dir = mkdtempSync(join(tmpdir(), 'broadcast-main-digest-'));
  const options = { database: join(dir, 'team.sqlite') };
  let store = new CollaborationStore(options);
  t.after(() => { store.close(); rmSync(dir, { recursive: true, force: true }); });
  const restart = () => { store.close(); store = new CollaborationStore(options); };
  const { deviceID } = store.register(randomBytes(32).toString('base64url'), { label: '记分设备' });
  const pitching = { strikes: 17, strikeouts: 2 };
  const conflict = f => assert.throws(f, e => e.status === 409 && e.code === 'broadcast_revision');
  // Captured by publishing these synthetic inputs to 680fc711. Its fallback
  // for an appearance without an explicit order differed from today's.
  const full = '0c602f6884f73b0673f5280cf86e7f04de63fc356e354be43923a122e5cbbc5f';
  const empty = 'c663b9877424f4b1a6e3607bac431ba9d32bf2b4a663332c0c896bbc3f9dc8b2';
  const rollback = 'b50b02c1f4ab8eed11089e2fac327975f0aeecad12a441714f76d6a6ed54c51b';
  for (const shape of ['full', 'compact', 'missing-order']) {
    const { teamID } = store.createTeam(deviceID, { operationID: randomUUID(), name: shape, nickname: '记录员' });
    const { code } = store.broadcasts.sources(teamID, deviceID);
    const put = (snapshot, line = pitching) => store.broadcasts.publish(teamID, deviceID, { snapshot, pitching: line });
    const snapshot = uiSnapshot(9);
    delete snapshot.clock;
    snapshot.gameID = '12345678-1234-4123-8123-123456789abc';
    snapshot.batter = snapshot.home.lineup[0].player;
    snapshot.batterOrder = 1;
    if (shape === 'compact') { snapshot.entries = []; snapshot.nextBatters = []; }
    if (shape === 'missing-order') delete snapshot.entries.at(-1).order;
    assert.equal(put(snapshot).selected, true);
    store.db.prepare('UPDATE team_broadcast_selection SET publication_receipt=NULL, digest=? WHERE team_id=?')
      .run(shape === 'full' ? full : empty, teamID);
    restart();
    conflict(() => put({ ...snapshot, revision: 8 }));
    conflict(() => put({ ...snapshot, strikes: 2 }));
    conflict(() => put(snapshot, { ...pitching, strikes: 18 }));
    conflict(() => put({ ...snapshot, boxScore: null }));
    assert.equal(store.broadcasts.read(code).active, false);
    assert.equal(put(snapshot).selected, true);
    const result = store.broadcasts.read(code).snapshot;
    assert.deepEqual(result.batter, shape === 'compact' ? null : snapshot.away.lineup[3].player);
    restart();
    conflict(() => put({ ...snapshot, notice: 'changed' }));
    conflict(() => put({ ...snapshot, batter: snapshot.home.lineup[1].player }));
    assert.equal(put(snapshot).selected, true);
    if (shape !== 'full') continue;
    // An intervening rollback leaves revision 9's receipt on revision 10.
    store.db.prepare('UPDATE team_broadcast_selection SET revision=10, digest=? WHERE team_id=?').run(rollback, teamID);
    restart();
    conflict(() => put({ ...snapshot, revision: 10 }));
    assert.equal(put({ ...snapshot, revision: 10, strikes: 2 }).selected, true);
    // A changed input would collapse to the saved digest under 680fc711.
    // A valid receipt must prevent falling back to that legacy comparison.
    const correct = { ...snapshot, revision: 11, batter: snapshot.away.lineup[3].player, batterOrder: 4, batterStats: null };
    assert.equal(put(correct).selected, true);
    restart();
    conflict(() => put({ ...snapshot, revision: 11 }));
    assert.equal(put(correct).selected, true);
  }
});
