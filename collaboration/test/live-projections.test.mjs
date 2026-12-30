import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import test from 'node:test';
import { BASE, createCollaborationServer } from '../server.mjs';
import { BASE as LIVE, createLiveServer } from '../../live/server.mjs';
import { uiSnapshot } from '../../live/test/fixture.mjs';
import { boxScoreFor } from '../../live/test/box-score-fixture.mjs';
import { fixture } from './match-fixture.mjs';

async function client(t, app, base, credential) {
  await new Promise(resolve => app.server.listen(0, '127.0.0.1', resolve));
  t.after(async () => {
    app.server.closeAllConnections();
    await new Promise(resolve => app.server.close(resolve));
    app.store?.close();
  });
  const origin = 'http://127.0.0.1:' + app.server.address().port;
  return async (path, method = 'GET', body, authenticated = method !== 'GET') => {
    const headers = { 'X-BM-Protocol': '1', 'Content-Type': 'application/json', Origin: origin };
    if (authenticated) headers.Authorization = 'Bearer ' + credential;
    const result = await fetch(origin + base + path, { method, headers, body: JSON.stringify(body) });
    const data = await result.json();
    assert.ok(result.ok, method + ' ' + path + ': ' + result.status + ' ' + JSON.stringify(data));
    return data;
  };
}

function documentFor(projection) {
  const doc = fixture(projection.isFinal);
  doc.payload.id = projection.gameID;
  doc.projection = projection;
  const state = doc.payload.state;
  for (const k of ['inning', 'isTop', 'balls', 'strikes', 'outs']) state[k] = projection[k];
  for (const side of ['away', 'home']) {
    state[side + 'Team'].name = projection[side].name;
    state[side + 'RunsByInning'] = projection[side].innings;
    state[side + 'Hits'] = projection[side].hits;
    state[side + 'Errors'] = projection[side].errors;
  }
  return doc;
}

test('one publication reconciles on standalone, shared live, and fixed source without sharing standalone statistics', async t => {
  const app = createCollaborationServer({ allowLocalViewer: true });
  const team = await client(t, app, BASE, randomBytes(32).toString('base64url'));
  const single = await client(t, createLiveServer(), LIVE, randomBytes(32).toString('hex'));
  const op = body => ({ operationID: randomUUID(), ...body });
  await team('/devices', 'POST', { label: '记录员' });
  const { teamID } = await team('/teams', 'POST', op({ name: '观赛回归', nickname: '记录员' }));
  const root = '/teams/' + teamID;
  const fixed = root + '/broadcast';
  const { code } = await team(fixed, 'GET', undefined, true);
  const s = uiSnapshot();
  s.gameID = randomUUID();
  s.home.lineup[0].player.number = s.batter.number;
  s.boxScore = boxScoreFor(s);
  s.batter = s.home.lineup[0].player;
  s.batterOrder = 1;
  let shared, game, link, session;
  const raw = () => app.store.db.prepare('SELECT projection FROM shared_games WHERE id=?').get(shared.id).projection;
  async function compare(expected, expectedNext = [], corrected = true) {
    if (!game) {
      session = '/api/sessions/' + (await single('/api/sessions', 'POST', {
        requestID: randomUUID(), createdAt: Date.now(), snapshot: s
      })).code;
      shared = await team(root + '/games', 'POST', op(documentFor(s)));
      game = root + '/games/' + shared.id;
      link = '/live/' + (await team(game + '/live', 'POST', op({ enabled: true }))).liveCode;
    } else {
      await single(session, 'PUT', s);
      shared = await team(game, 'PUT', op({ ...documentFor(s), baseRevision: shared.serverRevision, writerEpoch: 1 }));
    }
    assert.equal((await team(fixed, 'PUT', { snapshot: s, writerEpoch: 1 })).selected, true);
    const stored = raw();
    assert.deepEqual(JSON.parse(stored).snapshot.batter, s.batter);
    assert.equal(Object.hasOwn(JSON.parse(stored).snapshot, 'boxScore'), false);
    const standalone = await single(session);
    const temporary = await team(link);
    const broadcast = await team('/broadcast/' + code);
    for (const { snapshot } of [standalone, temporary, broadcast]) {
      assert.deepEqual(snapshot.batter, expected?.player ?? null);
      assert.equal(snapshot.batterOrder, expected?.order ?? null);
      assert.deepEqual(snapshot.batterStats, corrected ? null : s.batterStats);
      assert.deepEqual(snapshot.nextBatters.map(row => row.order), snapshot === broadcast.snapshot ? [] : expectedNext);
    }
    assert.deepEqual(standalone.snapshot.boxScore, s.boxScore);
    assert.equal(Object.hasOwn(temporary.snapshot, 'boxScore'), false);
    assert.equal(Object.hasOwn(broadcast.snapshot, 'boxScore'), false);
    assert.deepEqual(temporary.box, { batting: [], pitching: [], fielding: [] });
    assert.equal(broadcast.box, null);
    assert.equal(raw(), stored);
    s.revision++;
  }
  await compare(s.away.lineup[3], [5, 6]);
  const current = s.entries.at(-1);
  delete current.order;
  await compare(s.away.lineup[3], [5, 6]);
  s.isTop = current.isTop = false;
  current.player = s.home.lineup[5].player;
  current.order = 6;
  await compare(s.home.lineup[5], [7, 8]);
  current.player = s.home.lineup[0].player;
  current.order = 1;
  s.nextBatters = s.home.lineup.slice(1, 3).map(({ player, order }) => ({ player, order }));
  await compare(s.home.lineup[0], [2, 3], false);

  // Current native fixed-source clients can supply completed appearances only.
  // With no active evidence, never infer the next hitter from the latest result.
  s.batter = s.away.lineup[0].player;
  s.entries = s.entries.filter(entry => entry.status === 'completed' && entry.player.id === s.batter.id);
  await compare(null);

  s.isFinal = true;
  s.batterOrder = null;
  s.endedAt = Date.now();
  await compare({ player: s.batter, order: null }, [2, 3], false);
  await team(game + '/access', 'POST', op({ mode: 'public', baseAccessVersion: 1 }));
  // An old projection with this field must be filtered at read time as well.
  const old = JSON.parse(raw());
  old.snapshot.boxScore = s.boxScore;
  app.store.db.prepare('UPDATE shared_games SET projection=? WHERE id=?').run(JSON.stringify(old), shared.id);
  const before = raw();
  for (const endpoint of [link, '/watch/' + shared.viewCode]) {
    const projection = await team(endpoint);
    const { boxScore, ...snapshot } = old.snapshot;
    assert.deepEqual(projection.snapshot, snapshot);
    assert.deepEqual(projection.box, old.box);
  }
  assert.equal(raw(), before);
});
