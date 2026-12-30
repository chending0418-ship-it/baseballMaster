import test from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { CollaborationStore } from '../server.mjs';
import { uiSnapshot } from '../../live/test/fixture.mjs';
import { fixture } from './match-fixture.mjs';

const op = fields => ({ operationID: randomUUID(), ...fields });
const change = (deleted, version) => op({ deleted, baseRevision: version, writerEpoch: version });
function setup(t) {
  const dir = mkdtempSync(join(tmpdir(), 'broadcast-archive-'));
  const options = { database: join(dir, 'team.sqlite'), now: () => 1800000000000 };
  let store = new CollaborationStore(options);
  t.after(() => { store.close(); rmSync(dir, { recursive: true, force: true }); });
  const { deviceID } = store.register(randomBytes(32).toString('base64url'), { label: '记分设备' });
  function team(doc = fixture()) {
    const { teamID } = store.createTeam(deviceID, op({ name: '合成球队', nickname: '记录员' }));
    const sources = () => store.broadcasts.sources(teamID, deviceID);
    const { code } = sources();
    const create = game => store.games.create(teamID, deviceID, op(game)).id;
    const id = create(doc);
    const put = (gameID, writerEpoch, extra) => store.broadcasts.publish(teamID, deviceID,
      { snapshot: { ...uiSnapshot(), gameID }, writerEpoch, ...extra });
    const read = cursor => store.broadcasts.read(code, cursor);
    const update = (body, game = id, actor = deviceID) => store.games.deleteOrRestore(teamID, game, actor, body);
    const scorer = () => {
      const token = randomBytes(32).toString('base64url');
      const { deviceID: other } = store.register(randomBytes(32).toString('base64url'), { label: '第二台设备' });
      store.invite(teamID, deviceID, op({ token, role: 'scorer' }));
      store.redeem(other, op({ token, nickname: '第二位记录员' }));
      return other;
    };
    const idle = cursor => {
      for (const since of [undefined, cursor]) {
        assert.deepEqual(read(since), { active: false, serverTime: options.now() });
      }
      assert.deepEqual(sources(), { code, activeGameID: null, activeMatch: null });
    };
    return { teamID, id, source: doc.payload.id, put, read, sources, create, update, scorer, idle };
  }
  return { team, onAir: id => store.broadcasts.active.has(id), get db() { return store.db; }, restart() { store.close(); store = new CollaborationStore(options); } };
}

test('deleting an on-air shared game stops its fixed link immediately and requires explicit reselection after restore', t => {
  const app = setup(t);
  const a = app.team();
  assert.equal(a.put(a.id.toUpperCase(), 1).selected, true);
  const before = a.read();
  assert.equal(before.snapshot.gameID, a.source);
  const deletion = change(true, 1);
  a.update(deletion);
  assert.equal(app.onAir(a.teamID), false);
  assert.equal(a.read().active, false);
  a.idle(before.revision);
  for (const alias of [a.source, a.id]) {
    assert.throws(() => a.put(alias, 1, { expectedGameID: null }), e => e.status === 409 && e.code === 'deleted');
  }
  app.restart();
  a.idle(before.revision);
  a.update(change(false, 2));
  a.idle(before.revision);
  assert.equal(a.put(a.source, 3).selected, false);
  assert.equal(a.put(a.id, 3, { expectedGameID: a.source }).selected, false);
  assert.equal(a.put(a.id, 3, { expectedGameID: null }).selected, true);
  const resumed = a.read();
  assert.notEqual(resumed.revision, before.revision);
  a.update(deletion); // Replaying a committed request must not revoke a later, explicit switch.
  assert.deepEqual(a.read(), resumed);
});

test('deleting another match keeps the selected game and identical source IDs on other teams isolated', t => {
  const app = setup(t);
  const doc = fixture();
  const a = app.team(doc), b = app.team(doc);
  assert.equal(a.put(a.source.toUpperCase(), 1).selected, true);
  assert.equal(b.put(b.source, 1).selected, true);
  const first = a.read(), other = b.read();
  a.update(change(true, 1), a.create(fixture()));
  assert.deepEqual(a.read(), first);
  a.update(change(true, 1));
  assert.deepEqual(b.read(), other);
  const next = a.create(fixture());
  assert.equal(a.put(next, 1).selected, true);
  a.update(change(false, 2));
  assert.equal(a.put(a.source, 3).selected, false);
  const selected = a.sources().activeGameID;
  assert.equal(a.put(a.source, 3, { expectedGameID: selected }).selected, true);
  assert.deepEqual(b.read(), other);
});

test('a canonical source UUID takes precedence over an unrelated server UUID in the same team', t => {
  const app = setup(t);
  const a = app.team();
  const other = fixture();
  other.payload.id = other.projection.gameID = a.id;
  const selected = a.create(other);
  assert.equal(a.put(selected, 1).selected, true);
  const frame = a.read();
  assert.equal(frame.snapshot.gameID, a.id);
  a.update(change(true, 1));
  assert.deepEqual(a.read(), frame);
  app.restart();
  assert.equal(a.sources().activeGameID, a.id);
  a.update(change(true, 1), selected);
  a.idle(frame.revision);
});

test('failed archive transaction preserves both the on-air frame and the saved selection', t => {
  const app = setup(t);
  const a = app.team();
  assert.equal(a.put(a.source, 1).selected, true);
  const first = a.read(), selected = a.sources();
  assert.throws(() => a.update(change(true, 1), a.id, a.scorer()), e => e.code === 'forbidden');
  assert.throws(() => a.update(change(true, 2)), e => e.code === 'revision_conflict');
  app.db.exec("CREATE TEMP TRIGGER fail_receipt BEFORE INSERT ON operations BEGIN SELECT RAISE(ABORT,'write failed'); END");
  const deletion = change(true, 1);
  assert.throws(() => a.update(deletion), /write failed/);
  assert.deepEqual(a.read(), first);
  assert.deepEqual(a.sources(), selected);
  assert.equal(app.db.prepare('SELECT deleted FROM shared_games WHERE id=?').get(a.id).deleted, 0);
  assert.equal(app.db.prepare('SELECT count(*) AS n FROM team_broadcast_displaced').get().n, 0);
  app.db.exec('DROP TRIGGER fail_receipt');
  a.update(deletion);
  assert.equal(app.onAir(a.teamID), false);
  assert.equal(a.read().active, false);
});

test('a legacy deletion cannot leak a stale frame or reserve the fixed source after restart', t => {
  const app = setup(t);
  const a = app.team(), b = app.team();
  for (const x of [a, b]) {
    assert.equal(x.put(x.source, 1).selected, true);
    app.db.prepare('UPDATE shared_games SET deleted=1,revision=2,epoch=2 WHERE id=?').run(x.id);
  }
  app.db.prepare('UPDATE team_broadcast_selection SET game_id=? WHERE team_id=?').run(b.id.toUpperCase(), b.teamID);
  assert.equal(a.read().active, false);
  app.restart();
  assert.equal(app.db.prepare('SELECT count(*) AS n FROM team_broadcast_selection').get().n, 0);
  for (const x of [a, b]) {
    assert.equal(x.sources().activeGameID, null);
    x.update(change(false, 2));
    assert.equal(x.put(x.source, 3).selected, false);
    assert.equal(x.put(x.id, 3, { expectedGameID: null }).selected, true);
  }
});
