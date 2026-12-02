import test from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { fixture } from './match-fixture.mjs';
import { maintain } from '../maintenance.mjs';
import { postgameSnapshot } from '../postgame-source.mjs';
import { createCollaborationServer } from '../server.mjs';

const player = (id, side) => ({
  id, side, games: 1, batting: [4, 3, 2, 5, 1, 3, 1, 0, 0, 0, 0], fielding: [2, 1, 0, 0]
});
const game = {
  mode: 'standard', ownHome: true, away: [0, 2, 0], home: [1, 0, 3], totals: [2, 3, 0, 4, 6, 0],
  incomplete: false, events: [{ inning: 3, top: false, kind: 'HR', batter: 'P1',
    before: [3, 0, 2, 3, 0, 1], beforeScore: [2, 1], afterScore: [2, 4], pending: false }]
};
const input = { scope: 'single', games: [game], players: [player('P1', 1), player('P2', 0)] };

async function serverTest(t, options) {
  const app = createCollaborationServer(options);
  await new Promise(resolve => app.server.listen(0, '127.0.0.1', resolve));
  t.after(async () => {
    app.server.closeAllConnections();
    await new Promise(resolve => app.server.close(resolve));
    app.store.close();
  });
  const url = 'http://127.0.0.1:' + app.server.address().port + '/api/v3/';
  const request = async (method, path, body, token) => {
    const headers = { 'X-BM-Protocol': '1', 'Content-Type': 'application/json' };
    if (token) headers.Authorization = 'Bearer ' + token;
    const response = await fetch(url + path, { method, headers, body: body ? JSON.stringify(body) : undefined });
    return { status: response.status, body: await response.json() };
  };
  async function enroll() {
    const token = randomBytes(32).toString('base64url');
    assert.equal((await request('POST', 'devices', { label: 'QA' }, token)).status, 200);
    return token;
  }
  return { request, enroll, store: app.store };
}

test('game analysis is device-scoped, asynchronous and sends only allowed baseball data', async t => {
  let up, sent = 0;
  const result = new Promise(resolve => { up = resolve; });
  const { request, enroll } = await serverTest(t, { gameAnalysis: {
    apiKey: 'fixture-key', fetcher: async (url, request) => {
      sent++;
      assert.equal(url.href, 'https://api.vveai.com/v1/chat/completions');
      const body = JSON.parse(request.body);
      assert.equal(request.headers.Authorization, 'Bearer fixture-key');
      assert.match(body.messages[0].content, /简体中文/);
      assert.deepEqual(JSON.parse(body.messages[1].content), {
        ...input, scoreTurningPoint: { inning: 3, top: false, before: [2, 1], after: [2, 4], runs: 3 }
      });
      await result;
      return Response.json({ choices: [{ message: { content: JSON.stringify({
        reviewFocus: '回看第三局落后时的打席，核对领先分如何进垒。', overview: '主队第 3 局反超。', situations: ['P1击出本垒打。'],
        players: [{ id: 'P1', evaluation: '两支安打，贡献 5 个总垒数。' }, { id: 'P2', evaluation: '本场有 2 支安打。' }],
        mvp: { id: 'P1', reason: '第 3 局的长打改变了比分。' }, extra: 'ignored'
      }) } }] });
    }
  } });
  const first = await enroll(), other = await enroll();
  const data = { requestID: randomUUID(), input };
  assert.equal((await request('POST', 'game-analysis', data)).status, 401);
  const invalid = structuredClone(data);
  invalid.input.players[0].name = 'fixture name';
  assert.equal((await request('POST', 'game-analysis', invalid, first)).status, 400);
  const started = await request('POST', 'game-analysis', data, first);
  assert.deepEqual(started, { status: 202, body: { state: 'pending' } });
  const reorderedInput = { players: input.players, games: input.games, scope: input.scope };
  assert.equal((await request('POST', 'game-analysis', { ...data, input: reorderedInput }, first)).status, 202);
  assert.equal((await request('POST', 'game-analysis', { ...data, requestID: randomUUID() }, first)).status, 429);
  assert.equal((await request('GET', 'game-analysis/' + data.requestID, null, other)).status, 404);
  assert.equal(sent, 1);
  up();
  const response = await request('GET', 'game-analysis/' + data.requestID, null, first);
  assert.equal(response.body.state, 'ready');
  assert.deepEqual(response.body.report.players.map(p => p.id), ['P1', 'P2']);
  assert.equal(response.body.report.mvp.id, 'P1');
  assert.match(response.body.report.reviewFocus, /第三局/);
  assert.equal(response.body.report.extra, undefined);
});

test('turning points handle ties, scoreless games and incomplete line scores without inventing a play', async t => {
  const evidence = [];
  const { request, enroll } = await serverTest(t, { gameAnalysis: {
    apiKey: 'fixture-key', fetcher: async (_, request) => {
      const { scoreTurningPoint } = JSON.parse(JSON.parse(request.body).messages[1].content);
      evidence.push(scoreTurningPoint);
      return Response.json({ choices: [{ message: { content: JSON.stringify({
        overview: '按逐局比分复盘。', situations: [], players: [], mvp: null
      }) } }] });
    }
  } });
  const token = await enroll();
  for (const [away, home, totalAway, totalHome] of [
    [[1, 2, 0], [1, 0, 2], 3, 3], [[0], [0], 0, 0], [[1], [0], 2, 0],
    [[2, 0, 1], [0, 2, 0], 3, 2]
  ]) {
    const id = randomUUID();
    const data = { scope: 'single', games: [{ ...game, away, home, totals: [totalAway, 0, 0, totalHome, 0, 0],
      events: [], incomplete: true }], players: [] };
    assert.equal((await request('POST', 'game-analysis', { requestID: id, input: data }, token)).status, 202);
    assert.equal((await request('GET', 'game-analysis/' + id, null, token)).body.state, 'ready');
  }
  assert.deepEqual(evidence, [
    { inning: 3, top: false, before: [3, 1], after: [3, 3], runs: 2 }, null, null,
    { inning: 3, top: true, before: [2, 2], after: [3, 2], runs: 1 }
  ]);
});

test('selected games are retained, incomplete provider output is rejected, and the daily bound applies', async t => {
  const selection = { scope: 'filtered', games: [game, { ...game, mode: 'slowPitch' }], players: [player('P1', 2)] };
  const { request, enroll } = await serverTest(t, { gameAnalysis: {
    apiKey: 'fixture-key', dailyLimit: 1, fetcher: async (_, request) => {
      assert.equal(JSON.parse(JSON.parse(request.body).messages[1].content).games.length, 2);
      return Response.json({ choices: [{ message: { content: JSON.stringify({
        overview: '概要', situations: [], players: [{ id: 'P9', evaluation: '未知球员' }], mvp: null
      }) } }] });
    }
  } });
  const token = await enroll();
  const id = randomUUID();
  assert.equal((await request('POST', 'game-analysis', { requestID: id, input: selection }, token)).status, 202);
  assert.deepEqual((await request('GET', 'game-analysis/' + id, null, token)).body, { state: 'failed' });
  const blocked = await request('POST', 'game-analysis', { requestID: randomUUID(), input }, token);
  assert.equal(blocked.status, 429);
  assert.equal(blocked.body.error.code, 'analysis_limit');
});

test('game analysis is off when the feature key is absent', async t => {
  const { request, enroll } = await serverTest(t);
  const response = await request('POST', 'game-analysis', { requestID: randomUUID(), input }, await enroll());
  assert.equal(response.status, 503);
  assert.equal(response.body.error.code, 'analysis_unavailable');
});

test('one official report across team members, workers, restarts, later edits and provider outages', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'postgame-'));
  t.after(() => rmSync(dir, { recursive:true, force:true }));
  const database = join(dir, 'matches.sqlite');
  let release, count = 0;
  const wait = new Promise(resolve => { release = resolve; });
  let now = Date.now();
  const options = { database, now:() => now, gameAnalysis: { apiKey:'fixture', fetcher: async (_, req) => {
    const messages = JSON.parse(req.body).messages;
    assert.match(messages[0].content, /自然な日本語/);
    const input = JSON.parse(messages[1].content);
    assert.equal(input.reportLanguage, 'ja');
    assert.equal(input.games[0].totals[0], 2);
    assert.equal(input.players[0].id, 'P1');
    assert.ok(!JSON.stringify(input).includes('甲球员'));
    count++;
    await wait;
    return Response.json({choices:[{message:{content:JSON.stringify({overview:'先攻チームが初回に先制。', situations:[],
      reviewFocus:'回看首局的长打。', players:[{id:'P1',evaluation:'一支长打。'}], mvp:{id:'P1',reason:'长打推进跑者。'}})}}]});
  } } };
  const a = await serverTest(t, options), b = await serverTest(t, options);
  const admin = await a.enroll(), member = await b.enroll(), outsider = await a.enroll();
  const op = body => ({operationID:randomUUID(), ...body});
  const team = (await a.request('POST','teams',op({name:'复盘队',nickname:'教练'}),admin)).body.teamID;
  const invite = randomBytes(32).toString('base64url');
  await a.request('POST',`teams/${team}/invitations`,op({token:invite,role:'member'}),admin);
  const membership = (await b.request('POST','invitations/redeem',op({token:invite,nickname:'队员'}),member)).body;
  const document = fixture(true), game = document.payload, playerID = randomUUID();
  game.recordingLanguage = 'ja';
  document.projection.language = 'ja';
  game.state.awayTeam.players = [{id:playerID,chineseName:'甲球员',englishName:'',numbers:[7]}];
  game.state.awayBattingOrderIDs = [playerID];
  game.state.batting = [playerID, {plateAppearances:1,atBats:1,hits:1,doubles:1}];
  game.state.awayRunsByInning = [2];
  document.projection.away.runs = 2; document.projection.away.innings = [2];
  const match = (await a.request('POST',`teams/${team}/games`,op(document),admin)).body;
  const path = `game-analysis/matches/${team}/${match.id}`;
  assert.deepEqual((await a.request('GET',path,null,admin)).body, {state:'missing'});
  assert.equal((await b.request('POST',path,{input},member)).status,400);
  const started = await Promise.all([a.request('POST',path,{},admin), b.request('POST',path,{},member)]);
  assert.ok(started.every(r => r.body.state === 'pending'));
  assert.equal(count,1);
  assert.equal((await b.request('GET',path,null,outsider)).status,404);
  release();
  const original = (await b.request('GET',path,null,member)).body;
  assert.equal(original.state,'ready');
  assert.equal(original.report.overview,'先攻チームが初回に先制。');
  assert.equal(original.snapshot.input.reportLanguage,'ja');
  assert.equal(original.snapshot.names.P1,'客队 #7 甲球员');
  assert.deepEqual(original.snapshot.input.players[0].batting.slice(0,4),[1,1,1,2]);
  assert.equal(original.report.mvp.id,'P1');
  assert.ok(original.generatedAt > 0);
  const restarted = await serverTest(t, {database});
  game.state.awayTeam.players[0].chineseName = '改名';
  assert.equal((await a.request('PUT',`teams/${team}/games/${match.id}`,op({...document,baseRevision:1,writerEpoch:1}),admin)).status,200);
  assert.deepEqual((await restarted.request('POST',path,{},member)).body,original);
  assert.equal(count,1);
  const removed = await a.request('PATCH',`teams/${team}/members/${membership.memberID}`,op({baseRevision:1,role:"member",active:false}),admin);
  assert.equal(removed.status,200);
  assert.equal((await restarted.request('GET',path,null,member)).status,404);
  assert.deepEqual((await restarted.request('GET',path,null,admin)).body,original);
  const deletion = await a.request('POST',`teams/${team}/games/${match.id}/deletion`,
    op({deleted:true,baseRevision:2,writerEpoch:1}),admin);
  assert.equal(deletion.status,200);
  assert.equal((await restarted.request('GET',path,null,admin)).status,404);
  now += 30 * 86400_000 + 1;
  assert.equal(maintain(a.store).purgedGames,1);
  assert.equal(a.store.db.prepare('SELECT count(*) AS n FROM postgame_reports WHERE game_id=?').get(match.id).n,0);
});

test('private reports stay with their device and an identical published match reuses the saved analysis', async t => {
  let count = 0;
  const a = await serverTest(t, {gameAnalysis:{apiKey:'fixture',fetcher:async () => {
    count++;
    return Response.json({choices:[{message:{content:JSON.stringify({overview:'无得分记录。',situations:[],players:[],mvp:null})}}]});
  }}});
  const owner = await a.enroll(), other = await a.enroll(), game = fixture(true);
  const path = 'game-analysis/private/' + game.payload.id, snapshot = postgameSnapshot(game.payload);
  assert.equal((await a.request('POST',path,snapshot,owner)).body.state,'pending');
  const saved = (await a.request('GET',path,null,owner)).body;
  assert.equal(saved.state,'ready');
  assert.equal((await a.request('GET',path,null,other)).body.state,'missing');
  const team = (await a.request('POST','teams',{operationID:randomUUID(),name:'球队',nickname:'教练'},owner)).body.teamID;
  const official = (await a.request('POST',`teams/${team}/games`,{operationID:randomUUID(),...game},owner)).body.id;
  const shared = (await a.request('GET',`game-analysis/matches/${team}/${official}`,null,owner)).body;
  assert.deepEqual(shared,saved);
  assert.equal(count,1);
});

test('a stale worker cannot overwrite a retried postgame report', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'postgame-retry-'));
  t.after(() => rmSync(dir, { recursive:true, force:true }));
  const database = join(dir, 'matches.sqlite');
  let clock = Date.now(), unblock;
  const delay = new Promise(resolve => { unblock = resolve; });
  const response = overview => Response.json({choices:[{message:{content:JSON.stringify({overview, situations:[], players:[]})}}]});
  const old = await serverTest(t, {database, now:() => clock, gameAnalysis:{apiKey:'fixture', fetcher:async () => {
    await delay;
    return response('过期请求');
  }}});
  let attempts = 0;
  const retry = await serverTest(t, {database, now:() => clock, gameAnalysis:{apiKey:'fixture', fetcher:async () => {
    if (++attempts === 1) throw new Error('offline');
    return response('重试成功');
  }}});
  const owner = await old.enroll(), game = fixture(true);
  const path = 'game-analysis/private/' + game.payload.id, snapshot = postgameSnapshot(game.payload);
  assert.equal((await old.request('POST',path,snapshot,owner)).body.state,'pending');
  clock += 120_001;
  assert.equal((await retry.request('GET',path,null,owner)).body.state,'failed');
  assert.equal((await retry.request('POST',path,snapshot,owner)).body.state,'pending');
  assert.equal((await retry.request('GET',path,null,owner)).body.state,'failed');
  assert.equal((await retry.request('POST',path,snapshot,owner)).body.state,'pending');
  const ready = (await retry.request('GET',path,null,owner)).body;
  assert.equal(ready.report.overview,'重试成功');
  unblock();
  assert.deepEqual((await old.request('POST',path,snapshot,owner)).body,ready);
  assert.equal(attempts,2);
});
