import test from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { BASE, CollaborationStore, createCollaborationServer } from '../server.mjs';
import { maintain } from '../maintenance.mjs';
import { fixture } from './match-fixture.mjs';

const secret = () => randomBytes(32).toString('base64url');
const op = fields => ({ operationID: randomUUID(), ...fields });
const cup = fields => op({ id: randomUUID(), name: '跨年杯', gameIDs: [], expectedRevision: 0, deleted: false, ...fields });
const next = (body, fields = {}) => ({ ...body, operationID: randomUUID(), expectedRevision: body.expectedRevision + 1, ...fields });

async function setup(t, options) {
  let now = 1_800_000_000_000;
  const app = createCollaborationServer({ now: () => now, requestsPerMinute: 1000, ...options });
  const { store: s, server } = app;
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(async () => {
    server.closeAllConnections();
    await new Promise(resolve => server.close(resolve));
    s.close();
  });
  const device = label => {
    const key = secret();
    return { key, id: s.register(key, { label }).deviceID };
  };
  const admin = device('管理员');
  const { teamID: team } = s.createTeam(admin.id, op({ name: '海鹰', nickname: '教练' }));
  const add = role => {
    const actor = device(role), token = secret();
    s.invite(team, admin.id, op({ token, role }));
    return { ...actor, memberID: s.redeem(actor.id, op({ token, nickname: role })).memberID };
  };
  const game = (actor, payload = fixture(), teamID = team) => s.games.create(teamID, actor.id, op(payload)).id;
  const origin = 'http://127.0.0.1:' + server.address().port + BASE;
  const request = async (actor, body, status = 200, code, teamID = team) => {
    const response = await fetch(origin + '/teams/' + teamID + '/cups', {
      method: body ? 'POST' : 'GET',
      headers: { 'X-BM-Protocol': '1', 'Content-Type': 'application/json', Authorization: 'Bearer ' + actor.key },
      body: JSON.stringify(body)
    });
    const data = await response.json();
    assert.ok([status].flat().includes(response.status), response.status + ' ' + JSON.stringify(data));
    assert.equal(response.headers.get('cache-control'), 'no-store');
    if (code) {
      assert.equal(data.error.code, code);
      assert.deepEqual(Object.keys(data), ['error']);
    }
    return data;
  };
  return { s, origin, team, admin, device, add, game, request, advance: milliseconds => { now += milliseconds; } };
}

test('admin creates, renames, changes assignments and deletes a cup without touching either game or team revisions', async t => {
  const { s, team, admin, game, request, origin } = await setup(t);
  const capabilities = await (await fetch(origin + '/capabilities')).json();
  assert.ok(capabilities.capabilities.includes('team-cups'));
  const one = game(admin), two = game(admin, fixture(true));
  const snapshot = () => [one, two].map(id => s.games.document(team, id, admin.id));
  const before = snapshot();
  const initial = { teamID: team, cups: [], addableGameIDs: [one, two].sort() };
  assert.deepEqual(await request(admin), initial);

  const create = cup({ name: '  跨年杯  ', gameIDs: [one.toUpperCase()] });
  const result = await request(admin, { ...create, id: create.id.toUpperCase() }, 200, null, team.toUpperCase());
  assert.deepEqual(result, { teamID: team, cups: [{ id: create.id, name: '跨年杯', revision: 1, gameIDs: [one] }], addableGameIDs: [two] });
  const update = next(create, { name: '冬季联赛', gameIDs: [two, one] });
  const edited = await request(admin, update);
  assert.deepEqual(edited.cups, [{ id: create.id, name: update.name, revision: 2, gameIDs: [one, two].sort() }]);
  assert.deepEqual(edited.addableGameIDs, []);
  const remove = next(update, { gameIDs: [two] });
  const reduced = await request(admin, remove);
  assert.deepEqual(reduced.cups[0].gameIDs, [two]);
  assert.deepEqual(reduced.addableGameIDs, [one]);
  const deletion = next(remove, { deleted: true, gameIDs: [] });
  assert.deepEqual(await request(admin, deletion), initial);
  assert.deepEqual(await request(admin, deletion), initial);
  assert.deepEqual(await request(admin, create), initial);
  await request(admin, { ...create, operationID: randomUUID() }, 409, 'cup_changed');
  await request(admin, next(deletion, { deleted: false }), 409, 'cup_changed');
  assert.deepEqual(snapshot(), before);
  assert.equal(s.listTeams(admin.id).teams[0].revision, 1);
  assert.deepEqual(s.auditPage(team, admin.id).events.filter(e => e.objectID === create.id).map(e => e.action),
    ['cupDeleted', 'cupUpdated', 'cupUpdated', 'cupCreated']);
  assert.equal(s.db.prepare('SELECT name FROM team_cups WHERE team_id=? AND id=?').get(team, create.id).name, '');
});

test('members only read, scorers append their own games to the existing set and cannot rename, remove, create or delete', async t => {
  const { admin, add, game, request } = await setup(t);
  const scorer = add('scorer'), other = add('scorer'), member = add('member');
  const seed = game(admin), mine = game(scorer), theirs = game(other, fixture(true));
  const create = cup({ gameIDs: [seed] });
  const state = await request(admin, create);
  assert.deepEqual(state.addableGameIDs, [mine, theirs].sort());
  assert.deepEqual(await request(member), { ...state, addableGameIDs: [] });
  assert.deepEqual(await request(scorer), { ...state, addableGameIDs: [mine] });
  assert.deepEqual(await request(other), { ...state, addableGameIDs: [theirs] });
  const append = next(create, { gameIDs: [seed, mine] });
  for (const body of [cup(), append, next(create, { deleted: true })]) await request(member, body, 403, 'forbidden');
  for (const body of [cup({ gameIDs: [mine] }), next(create), next(create, { deleted: true }),
    next(create, { gameIDs: [mine] }), next(create, { gameIDs: [seed, mine], name: '新名称' }),
    next(create, { gameIDs: [seed, mine, theirs] })]) await request(scorer, body, 403, 'forbidden');
  assert.deepEqual(await request(admin), state);
  const saved = await request(scorer, append);
  assert.deepEqual(saved.cups[0].gameIDs, [seed, mine].sort());
  assert.deepEqual(saved.addableGameIDs, []);
  assert.deepEqual(await request(scorer, append), saved);
  assert.deepEqual(await request(member), saved);
  await request(scorer, next(append, { gameIDs: [seed] }), 403, 'forbidden');
  const all = await request(other, next(append, { gameIDs: [seed, mine, theirs] }));
  assert.equal(all.cups[0].revision, 3);
  assert.deepEqual(all.cups[0].gameIDs, [seed, mine, theirs].sort());
  assert.deepEqual(await request(scorer, append), all);
});

test('team and game identities stay isolated even with identical team names, cup IDs, source IDs and one common administrator', async t => {
  const { s, team, admin, add, device, game, request } = await setup(t);
  const firstMember = add('member'), outsider = device('未入队');
  const other = s.createTeam(admin.id, op({ name: '海鹰', nickname: '同名队' })).teamID;
  const payload = fixture(true), a = game(admin, payload), b = game(admin, payload, other);
  assert.notEqual(a, b);
  const create = cup({ gameIDs: [a] });
  await request({ key: secret() }, undefined, 401, 'unauthorized');
  await request(outsider, undefined, 404, 'not_found');
  await request(outsider, create, 404, 'not_found');
  await request(firstMember, undefined, 404, 'not_found', other);
  await request(firstMember, create, 404, 'not_found', other);
  for (const gameID of [payload.payload.id, b, randomUUID()]) {
    await request(admin, cup({ gameIDs: [a, gameID] }), 404, 'not_found');
  }
  const stateA = await request(admin, create);
  await request(admin, create, 409, 'operation_conflict', other);
  await request(admin, cup({ gameIDs: [a] }), 404, 'not_found', other);
  const stateB = await request(admin, cup({ id: create.id, name: '春季杯', gameIDs: [b] }), 200, null, other);
  assert.deepEqual(stateB, { teamID: other, cups: [{ id: create.id, name: '春季杯', revision: 1, gameIDs: [b] }], addableGameIDs: [] });
  assert.deepEqual(await request(admin), stateA);
  assert.throws(() => s.db.prepare('INSERT INTO team_cup_games(team_id,cup_id,game_id) VALUES(?,?,?)')
    .run(team, create.id, b), /FOREIGN KEY/);
  await request(admin, next(create, { deleted: true }));
  assert.deepEqual(await request(admin, undefined, 200, null, other), stateB);
});

test('competing writes give one winner, reject stale revisions and replay a current view without cached team data', async t => {
  const { s, team, admin, game, request } = await setup(t);
  const id = game(admin), a = cup(), b = cup({ name: '第二赛会' });
  await request(admin, a);
  await request(admin, b);
  const contenders = [next(a, { gameIDs: [id] }), next(b, { gameIDs: [id] })];
  const result = await Promise.all(contenders.map(body => request(admin, body, [200, 409])));
  assert.equal(result.filter(r => r.cups).length, 1);
  assert.equal(result.find(r => r.error)?.error.code, 'cup_game_conflict');
  const winner = contenders[result.findIndex(r => r.cups)];
  const loser = contenders.find(body => body !== winner);
  await request(admin, loser, 409, 'cup_game_conflict');
  await request(admin, { ...winner, operationID: randomUUID() }, 409, 'cup_changed');
  await request(admin, { ...winner, name: '不同请求' }, 409, 'operation_conflict');
  const newer = await request(admin, next(winner, { name: '更名后的最新赛会' }));
  assert.deepEqual(await request(admin, { ...winner, operationID: winner.operationID.toUpperCase() }), newer);
  assert.equal(newer.cups.find(c => c.id === winner.id).revision, 3);
  const receipt = JSON.parse(s.db.prepare('SELECT result FROM operations WHERE operation_id=?').get(winner.operationID).result);
  assert.deepEqual(receipt, { teamID: team, memberID: s.membership(team, admin.id).id, addedGameIDs: null });
  assert.equal(s.db.prepare('SELECT COUNT(*) AS n FROM team_cup_games WHERE game_id=?').get(id).n, 1);
});

test('handoff, demotion, membership revocation and device revocation fence successful operation replays', async t => {
  const { s, team, admin, add, game, request } = await setup(t);
  const scorer = add('scorer'), other = add('scorer'), promoted = add('scorer');
  const mine = game(scorer);
  const create = cup(), append = next(create, { gameIDs: [mine] });
  await request(admin, create);
  await request(scorer, append);
  s.games.handoff(team, mine, admin.id, 'force', op({ targetDeviceID: other.id, writerEpoch: 1, baseRevision: 1, confirmRisk: true }));
  await request(scorer, append, 403, 'forbidden');
  const change = (actor, role, baseRevision, active) => s.changeMember(team, actor.memberID, admin.id, op({ role, baseRevision, active }));
  change(promoted, 'admin', 1);
  const rename = next(append, { name: '管理员更名' });
  await request(promoted, rename);
  change(promoted, 'scorer', 2);
  await request(promoted, rename, 403, 'forbidden');
  const second = game(promoted), addition = next(rename, { gameIDs: [mine, second] });
  await request(promoted, addition);
  change(promoted, 'member', 3);
  await request(promoted, addition, 403, 'forbidden');
  assert.deepEqual((await request(promoted)).addableGameIDs, []);
  change(promoted, 'member', 4, false);
  await request(promoted, undefined, 404, 'not_found');
  await request(promoted, addition, 404, 'not_found');
  const third = game(other), push = next(addition, { gameIDs: [mine, second, third] });
  await request(other, push);
  s.security.removeDevice(team, other.id, admin.id, op({ memberID: other.memberID, baseRevision: 1 }));
  await request(other, undefined, 404, 'not_found');
  await request(other, push, 404, 'not_found');
  assert.equal((await request(admin)).cups[0].revision, 5);
});

test('paired scorer can group a game by member responsibility without transferring its writer device', async t => {
  const { s, team, admin, add, device, game, request } = await setup(t);
  const scorer = add('scorer'), paired = device('配对平板');
  const token = secret(), pair = s.security.createPair(paired.id, op({ token }));
  const { phrase, memberRevision } = s.security.previewPair(team, scorer.id, { token });
  s.security.approvePair(team, pair.id, scorer.id, op({ token, phrase, memberRevision }));
  s.security.acceptPair(pair.id, paired.id, op({ phrase, memberRevision }));
  const id = game(scorer), create = cup(), append = next(create, { gameIDs: [id] });
  await request(admin, create);
  assert.deepEqual((await request(paired)).addableGameIDs, [id]);
  const state = await request(paired, append);
  assert.deepEqual(await request(scorer), state);
  assert.equal(s.games.document(team, id, paired.id).canWrite, false);
  assert.equal(s.games.document(team, id, scorer.id).canWrite, true);
  s.security.removeDevice(team, paired.id, admin.id, op({ memberID: scorer.memberID, baseRevision: 1 }));
  await request(paired, append, 404, 'not_found');
  assert.deepEqual(await request(scorer), state);
});

test('scheduled games and drafts stay out of candidates, and only eligibility changes advance a cup revision', async t => {
  const { s, team, admin, game, request } = await setup(t);
  const scheduled = fixture();
  scheduled.payload.status = 2;
  const id = game(admin, scheduled);
  assert.deepEqual((await request(admin)).addableGameIDs, []);
  await request(admin, cup({ gameIDs: [id] }), 404, 'not_found');
  const update = (baseRevision, status) => {
    const body = structuredClone(scheduled);
    body.payload.status = status;
    s.games.update(team, id, admin.id, op({ ...body, baseRevision, writerEpoch: 1 }));
    return body;
  };
  const live = update(1, 0);
  const draft = s.drafts.submit(team, id, admin.id, op({ ...live, conflictID: randomUUID(), reason: '离线记录' }));
  assert.deepEqual((await request(admin)).addableGameIDs, [id]);
  await request(admin, cup({ gameIDs: [draft.draftID] }), 404, 'not_found');
  const create = cup({ gameIDs: [id] });
  const state = await request(admin, create);
  update(2, 0);
  assert.deepEqual(await request(admin), state);
  update(3, 2);
  const hidden = await request(admin);
  assert.deepEqual(hidden.addableGameIDs, []);
  assert.deepEqual(hidden.cups[0], { id: create.id, name: create.name, gameIDs: [], revision: 2 });
  await request(admin, next(create), 409, 'cup_changed');
  update(4, 0);
  assert.deepEqual((await request(admin)).cups[0], { ...state.cups[0], revision: 3 });
});

test('soft deletion hides games, restoration preserves the cup until removed, and permanent purge clears associations', async t => {
  const { s, team, admin, game, request, advance } = await setup(t);
  const id = game(admin, fixture(true)), create = cup({ gameIDs: [id] });
  const removeOrRestore = revision => s.games.deleteOrRestore(team, id, admin.id,
    op({ baseRevision: revision, writerEpoch: revision, deleted: revision % 2 === 1 }));
  await request(admin, create);
  removeOrRestore(1);
  const hidden = await request(admin, create);
  assert.deepEqual(hidden.cups[0], { id: create.id, name: create.name, revision: 2, gameIDs: [] });
  assert.deepEqual(hidden.addableGameIDs, []);
  await request(admin, next(create), 409, 'cup_changed');
  await request(admin, cup({ gameIDs: [id] }), 404, 'not_found');
  const rename = cup({ id: create.id, name: '冬季杯', expectedRevision: 2 });
  await request(admin, rename);
  removeOrRestore(2);
  assert.deepEqual((await request(admin)).cups[0], { id: create.id, name: rename.name, revision: 4, gameIDs: [id] });
  removeOrRestore(3);
  await request(admin, next(rename, { expectedRevision: 5, deleted: true }));
  removeOrRestore(4);
  assert.deepEqual(await request(admin), { teamID: team, cups: [], addableGameIDs: [id] });
  const replacement = cup({ gameIDs: [id] });
  await request(admin, replacement);
  removeOrRestore(5);
  advance(31 * 86400000);
  assert.equal(maintain(s).purgedGames, 0);
  assert.equal(s.db.prepare('SELECT COUNT(*) AS n FROM team_cup_games WHERE game_id=?').get(id).n, 1);
  assert.deepEqual((await request(admin)).cups[0].gameIDs, []);
  assert.equal(maintain(s, [id]).purgedGames, 1);
  assert.equal(s.db.prepare('SELECT COUNT(*) AS n FROM team_cup_games').get().n, 0);
  assert.deepEqual((await request(admin)).cups[0].gameIDs, []);
  await request(admin, replacement, 410, 'operation_expired');
  await request(admin, cup({ gameIDs: [id] }), 404, 'not_found');
});

test('dissolving a team blocks reads and retries, restoration changes membership, and expiry erases cup metadata', async t => {
  const { s, team, admin, add, game, request, advance } = await setup(t);
  const member = add('member'), id = game(admin), create = cup({ gameIDs: [id] });
  const confirm = { name: '海鹰', confirm: true };
  await request(admin, create);
  s.lifecycle.dissolve(team, admin.id, op({ ...confirm, baseRevision: 1 }));
  await request(admin, undefined, 404, 'not_found');
  await request(admin, create, 404, 'not_found');
  s.lifecycle.restore(team, admin.id, op(confirm));
  await request(member, undefined, 404, 'not_found');
  await request(admin, create, 403, 'forbidden');
  assert.deepEqual((await request(admin)).cups[0], { id: create.id, name: create.name, gameIDs: [id], revision: 3 });
  s.lifecycle.dissolve(team, admin.id, op({ ...confirm, baseRevision: 3 }));
  advance(31 * 86400000);
  assert.equal(maintain(s).expiredTeams, 1);
  assert.equal(s.db.prepare('SELECT COUNT(*) AS n FROM team_cups').get().n, 0);
  assert.equal(s.db.prepare('SELECT COUNT(*) AS n FROM team_cup_games').get().n, 0);
});

test('malformed requests cannot create partial data and a storage failure rolls back all deltas and its operation', async t => {
  const { s, team, admin, game, request } = await setup(t, { maxGamesPerTeam: 2 });
  const one = game(admin), two = game(admin);
  const fields = [{ id: 'not-a-uuid' }, { operationID: '' }, { name: '   ' }, { name: '杯\n赛' },
    { name: '名'.repeat(81) }, { name: 1 }, { expectedRevision: -1 }, { expectedRevision: 0.5 },
    { expectedRevision: '0' }, { deleted: 0 }, { gameIDs: [one, one.toUpperCase()] }, { gameIDs: {} },
    { gameIDs: [one, two, randomUUID()] }, { gameIDs: [null] }, { teamID: team }, { role: 'admin' }];
  for (const invalid of fields) await request(admin, cup(invalid), 400, 'invalid_request');
  const create = cup({ name: '名'.repeat(80), gameIDs: [one] });
  const before = await request(admin, create);
  const replace = next(create, { name: '更新杯赛', gameIDs: [two] });
  s.db.exec("CREATE TRIGGER fail_cup BEFORE INSERT ON team_cup_games BEGIN SELECT RAISE(ABORT,'disk full'); END;");
  await request(admin, replace, 503, 'service_unavailable');
  assert.deepEqual(await request(admin), before);
  assert.equal(s.db.prepare('SELECT COUNT(*) AS n FROM operations WHERE operation_id=?').get(replace.operationID).n, 0);
  s.db.exec('DROP TRIGGER fail_cup');
  const saved = await request(admin, replace);
  assert.deepEqual(saved.cups[0], { id: create.id, name: replace.name, gameIDs: [two], revision: 2 });
  assert.deepEqual(saved.addableGameIDs, [one]);
});

test('a pre-cup database migrates with scheduled games filtered and keeps games, assignments and retry receipts after reopen', t => {
  const folder = mkdtempSync(join(tmpdir(), 'bm-cups-'));
  const database = join(folder, 'team.sqlite');
  t.after(() => rmSync(folder, { recursive: true, force: true }));
  let s = new CollaborationStore({ database });
  const device = s.register(secret(), { label: '旧版' }).deviceID;
  const team = s.createTeam(device, op({ name: '海鹰', nickname: '教练' })).teamID;
  const scheduled = fixture();
  scheduled.payload.status = 2;
  s.games.create(team, device, op(scheduled));
  const id = s.games.create(team, device, op(fixture(true))).id;
  const game = s.games.document(team, id, device);
  // Recreate the pre-upgrade schema while preserving both existing game payloads.
  s.db.exec('DROP TRIGGER cup_game_visibility; DROP TABLE team_cup_games; DROP TABLE team_cups; ' +
    'DROP INDEX cup_candidates; DROP INDEX shared_game_identity; ALTER TABLE shared_games DROP COLUMN scheduled;');
  s.close();
  s = new CollaborationStore({ database });
  assert.deepEqual(s.cups.list(team, device), { teamID: team, cups: [], addableGameIDs: [id] });
  const create = cup({ gameIDs: [id] }), saved = s.cups.save(team, device, create);
  s.close();
  s = new CollaborationStore({ database });
  try {
    assert.deepEqual(s.cups.list(team, device), saved);
    assert.deepEqual(s.cups.save(team, device, create), saved);
    assert.deepEqual(s.games.document(team, id, device), game);
    assert.deepEqual(s.db.prepare('PRAGMA foreign_key_check').all(), []);
  } finally { s.close(); }
});
