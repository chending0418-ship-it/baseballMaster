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
function started(name, source = randomUUID()) {
  const doc = fixture();
  doc.payload.id = doc.projection.gameID = source;
  doc.payload.state.awayTeam.name = doc.projection.away.name = name;
  doc.payload.state.balls = doc.projection.balls = 1;
  doc.projection.hasStarted = true;
  doc.projection.revision = 9;
  return doc;
}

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
    function reopen(copyID = randomUUID()) {
      const game = fixture(true);
      const source = game.payload.id;
      game.payload.id = game.projection.gameID = copyID.toUpperCase();
      game.payload.ourTeamID = game.payload.state.homeTeam.id;
      game.payload.isHome = true;
      game.payload.state.awayTeam.name = game.projection.away.name = 'B';
      Object.assign(game, { sourceID: source, sourceTeamID: game.payload.ourTeamID, playerLinks: [] });
      const { token } = store.imports.preview(teamID, deviceID, game);
      const { id } = store.imports.commit(teamID, deviceID, op({ ...game, previewToken: token, independent: true }));
      game.payload.status = 0;
      game.payload.state.isFinal = game.projection.isFinal = false;
      game.projection.endedAt = null;
      game.payload.state.balls = game.projection.balls = 1;
      game.projection.hasStarted = true;
      game.projection.revision = 9;
      store.games.update(teamID, id, deviceID, op({ ...game, baseRevision: 1, writerEpoch: 1 }));
      return { id, source, copyID };
    }
    const put = (gameID, writerEpoch, extra) => store.broadcasts.publish(teamID, deviceID,
      { snapshot: { ...uiSnapshot(), gameID }, writerEpoch, ...extra });
    const upload = (game, client, extra = {}) => {
      const { payload, projection, writerEpoch } = store.games.document(teamID, game, deviceID);
      const snapshot = { ...projection.snapshot, entries: [] };
      // SharedMatch.isolated installs the server ID on iOS. Android sends
      // the original ID and also follows it with expectedGameID on refresh.
      if (client === 'ios') snapshot.gameID = game.toUpperCase();
      else {
        snapshot.gameID = payload.id.toUpperCase();
        snapshot.nextBatters = [];
        snapshot.notice = '';
        extra = { expectedGameID: snapshot.gameID, ...extra };
      }
      return store.broadcasts.publish(teamID, deviceID, { snapshot, writerEpoch, ...extra });
    };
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
    return { teamID, id, source: doc.payload.id, reopen, put, upload, read, sources, create, update, scorer, idle };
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

test('a verified source binding survives deletion of another game with an overlapping server UUID', t => {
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

test('fixed upload refuses both interpretations of a same-team UUID and preserves the verified selection', t => {
  const app = setup(t);
  const a = app.team(started('A'));
  const b = a.create(started('B', a.id));
  const other = app.team(started('other', a.id));
  assert.equal(other.upload(other.id, 'android', { expectedGameID: null }).selected, true);
  const unaffected = other.read();
  const ambiguous = f => assert.throws(f, e => e.status === 409 && e.code === 'broadcast_game_ambiguous');
  ambiguous(() => a.upload(a.id, 'ios'));
  ambiguous(() => a.upload(b, 'android', { expectedGameID: null }));
  a.idle();

  assert.equal(a.upload(b, 'ios').activeGameID, a.id);
  const frame = a.read();
  assert.equal(frame.snapshot.away.name, 'B');
  ambiguous(() => a.upload(b, 'android'));
  ambiguous(() => a.upload(b, 'android', { expectedGameID: a.sources().activeGameID }));
  ambiguous(() => a.upload(a.id, 'ios', { expectedGameID: a.id }));
  assert.deepEqual(a.read(), frame);
  a.update(change(true, 1), b);
  a.idle(frame.revision);
  ambiguous(() => a.upload(a.id, 'ios'));
  assert.equal(a.upload(a.id, 'android', { expectedGameID: null }).selected, true);
  assert.equal(a.upload(a.id, 'android').selected, true);
  assert.equal(a.read().snapshot.away.name, 'A');
  app.restart();
  assert.equal(a.sources().activeGameID, a.source);
  assert.equal(a.upload(a.id, 'android').selected, true);
  const activeA = a.read();
  a.update(change(false, 2), b);
  a.update(change(true, 3), b);
  assert.deepEqual(a.read(), activeA);
  assert.equal(other.sources().activeGameID, unaffected.snapshot.gameID);
  assert.equal(other.upload(other.id, 'android').selected, true);
  assert.deepEqual(other.read().snapshot, unaffected.snapshot);
});

test('legacy selections cannot keep an ambiguous frame alive on read, deletion, or restart', t => {
  const app = setup(t);
  const a = app.team(started('A'));
  const b = a.create(started('B', a.id));
  const c = a.create(started('C'));
  const other = app.team(started('other', a.id));
  // The old resolver could save B's frame under A.source. Also exercise a
  // legacy server UUID stored directly, and a rollback retaining stale columns.
  const oldFrame = { ...started('B').projection, gameID: a.source };
  assert.equal(a.put(a.source, 1, { snapshot: oldFrame }).selected, true);
  const before = a.read();
  assert.equal(before.snapshot.away.name, 'B');
  app.db.prepare('UPDATE team_broadcast_selection SET shared_binding=NULL WHERE team_id=?').run(a.teamID);
  a.idle(before.revision);
  a.update(change(true, 1), b);
  assert.equal(app.db.prepare('SELECT 1 FROM team_broadcast_selection WHERE team_id=?').get(a.teamID), undefined);
  a.update(change(false, 2), b);
  assert.equal(a.upload(b, 'ios').selected, false);
  assert.equal(a.put(a.source, 1).selected, false);
  assert.equal(a.upload(b, 'ios', { expectedGameID: null }).selected, true);
  app.db.prepare('UPDATE team_broadcast_selection SET digest=? WHERE team_id=?').run('old-writer', a.teamID);
  app.restart();
  a.idle();
  assert.equal(a.upload(b, 'ios').selected, false);

  assert.equal(a.put(a.source, 1, { snapshot: oldFrame, expectedGameID: null }).selected, true);
  assert.equal(other.upload(other.id, 'ios').selected, true);
  app.db.exec('ALTER TABLE team_broadcast_selection DROP COLUMN shared_binding');
  app.db.prepare('UPDATE shared_games SET deleted=1,revision=4,epoch=4 WHERE id=?').run(b);
  app.restart();
  a.idle();
  assert.equal(other.sources().activeGameID, other.source);
  assert.equal(other.upload(other.id, 'ios').selected, true);
  assert.equal(a.put(a.source, 1).selected, false);
  a.update(change(false, 4), b);
  assert.equal(a.upload(b, 'ios').selected, false);
  assert.equal(a.upload(c, 'ios').selected, true);
  const current = a.read();
  a.update(change(true, 5), b);
  assert.deepEqual(a.read(), current);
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

test('reopened imports accept copy UUID refresh only for the selected game and retire on delete', t => {
  const app = setup(t);
  const a = app.team(started('A'));
  const b = a.reopen();
  assert.equal(a.upload(a.id, 'ios').selected, true);
  assert.equal(a.upload(b.id, 'android').selected, false);
  assert.equal(a.upload(b.id, 'android', { expectedGameID: a.source }).activeGameID, b.source);
  assert.equal(a.upload(b.id, 'android').selected, true);
  assert.equal(a.read().snapshot.gameID, b.source);
  app.restart();
  assert.equal(a.upload(b.id, 'android').selected, true);
  const before = a.read();
  a.update(op({deleted:true, baseRevision:2, writerEpoch:1}), b.id);
  a.idle(before.revision);
  assert.throws(() => a.put(b.copyID, 1), e => e.code === 'deleted');
  a.update(op({deleted:false, baseRevision:3, writerEpoch:2}), b.id);
  assert.equal(a.upload(b.id, 'android').selected, false);
  assert.equal(a.upload(b.id, 'android', {expectedGameID:null}).selected, true);
});

test('a historical copy overlapping a server UUID cannot hijack or keep a legacy selection', t => {
  const app = setup(t);
  const a = app.team(started('A'));
  const b = a.reopen(a.id);
  const ambiguous = fn => assert.throws(fn, e => e.code === 'broadcast_game_ambiguous');
  ambiguous(() => a.upload(b.id, 'android', {expectedGameID:null}));
  ambiguous(() => a.upload(a.id, 'ios'));
  assert.equal(a.upload(a.id, 'android', {expectedGameID:null}).selected, true);
  app.restart();
  assert.equal(a.sources().activeGameID, a.source);
  assert.equal(a.upload(a.id, 'android').selected, true);
  app.db.exec("UPDATE team_broadcast_selection SET shared_binding=substr(shared_binding,-64)");
  a.idle();
  app.restart();
  a.idle();
  assert.equal(a.put(a.source,1).selected,false);
  assert.equal(a.upload(b.id,'ios').selected,false);
  assert.equal(a.upload(b.id,'ios',{expectedGameID:null}).selected,true);
  a.update(change(true,1));
  assert.equal(a.read().active,true);
  a.update(op({deleted:true, baseRevision:2, writerEpoch:1}), b.id);
  a.idle();
});
