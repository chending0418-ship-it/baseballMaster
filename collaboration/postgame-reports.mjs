import { randomUUID } from 'node:crypto';
import { isDeepStrictEqual } from 'node:util';
import { gameAnalysisMaxBytes, validInput } from './game-analysis.mjs';
import { postgameSnapshot } from './postgame-source.mjs';

const lease = 120_000; // Longer than the provider timeout. A crashed worker cannot hold the match indefinitely.
const boundedText = (v, max) => typeof v === 'string' && v.length <= max;
function validSnapshot(s) {
  return s && Object.keys(s).every(k => ['input','names','teamNames','subtitle'].includes(k)) &&
    validInput(s.input) && s.input.scope === 'single' && s.input.players.every(p => p.side < 2) &&
    Array.isArray(s.teamNames) && s.teamNames.length === 2 && s.teamNames.every(n => boundedText(n, 200)) &&
    boundedText(s.subtitle, 150) && s.names && typeof s.names === 'object' && !Array.isArray(s.names) &&
    Object.keys(s.names).length === s.input.players.length && s.input.players.every(p => boundedText(s.names[p.id], 400)) &&
    Buffer.byteLength(JSON.stringify(s)) <= gameAnalysisMaxBytes;
}
export function installPostgameReports(db) {
  db.exec(`CREATE TABLE IF NOT EXISTS postgame_reports(
    owner TEXT NOT NULL, game_id TEXT NOT NULL, attempt TEXT NOT NULL, started_at INTEGER NOT NULL,
    state TEXT NOT NULL, snapshot TEXT NOT NULL, report TEXT, generated_at INTEGER,
    PRIMARY KEY(owner,game_id))`);
}
export function postgameReport(store, generator, check, device, scope, team, id, create, body) {
  const { db } = store;
  const shared = scope === 'matches';
  const owner = shared ? 'team:' + team : scope + ':' + device;
  const rowFor = (owner, id) => db.prepare('SELECT * FROM postgame_reports WHERE owner=? AND game_id=?').get(owner, id);
  const status = row => {
    if (!row) return { state: 'missing' };
    if (row.state === 'ready') return { state:'ready', report:JSON.parse(row.report),
      snapshot:JSON.parse(row.snapshot), generatedAt:row.generated_at };
    return { state: row.state === 'pending' && store.now() - row.started_at < lease ? 'pending' : 'failed' };
  };
  // A shared lookup (including every poll) uses the same membership and lifecycle checks as the match.
  const match = shared ? store.games.row(team, id, device) : null;
  let game;
  if (shared) {
    check(!match.deleted && !match.purged, 404, 'not_found', '比赛已移除。');
    game = JSON.parse(match.payload);
    check(game.status === 1, 409, 'game_not_final', '比赛尚未结束。');
    check(!Object.keys(body).length);
  }
  const prior = status(rowFor(owner, id));
  if (prior.state === 'ready' || prior.state === 'pending') return prior;

  // When the recorder publishes an already analyzed match, reuse that work only for an identical
  // anonymous input and player mapping. The official report always carries the official labels.
  const personal = shared && rowFor('private:' + match.origin_device, match.source_id);
  if (!create && !personal) return prior;
  const snapshot = shared ? postgameSnapshot(game) : body;
  if (personal) {
    const candidate = status(personal);
    const frozen = JSON.parse(personal.snapshot);
    if (['pending','ready'].includes(candidate.state) &&
        isDeepStrictEqual(frozen.input, JSON.parse(JSON.stringify(snapshot.input))) && isDeepStrictEqual(frozen.names, snapshot.names)) {
      if (candidate.state === 'pending') return { state:'pending' };
      db.prepare(`INSERT INTO postgame_reports(owner,game_id,attempt,started_at,state,snapshot,report,generated_at)
        VALUES(?,?,?,?,'ready',?,?,?) ON CONFLICT(owner,game_id) DO UPDATE SET
        attempt=excluded.attempt, started_at=excluded.started_at, state='ready', snapshot=excluded.snapshot,
        report=excluded.report, generated_at=excluded.generated_at
        WHERE state='failed' OR (state='pending' AND started_at<=?)`)
        .run(owner, id, randomUUID(), personal.started_at, JSON.stringify(snapshot), personal.report, personal.generated_at, store.now() - lease);
      const adopted = status(rowFor(owner,id));
      if (adopted.state === 'pending' || adopted.state === 'ready') return adopted;
    }
  }
  if (!create) return prior;
  check(validSnapshot(snapshot), 400, 'analysis_invalid', '比赛分析资料不完整或超过处理上限。');
  const attempt = randomUUID();
  const existing = store.transaction(() => {
    const current = status(rowFor(owner, id));
    if (current.state === 'ready' || current.state === 'pending') return current;
    generator.checkBudget(device);
    db.prepare(`INSERT INTO postgame_reports(owner,game_id,attempt,started_at,state,snapshot)
      VALUES(?,?,?,?,'pending',?) ON CONFLICT(owner,game_id) DO UPDATE SET attempt=excluded.attempt,
      started_at=excluded.started_at,state='pending',snapshot=excluded.snapshot,report=NULL,generated_at=NULL`)
      .run(owner,id,attempt,store.now(),JSON.stringify(snapshot));
    return null;
  });
  if (existing) return existing;
  const finish = (state, report) => db.prepare(`UPDATE postgame_reports SET state=?, report=?, generated_at=?
    WHERE owner=? AND game_id=? AND attempt=? AND state='pending'`)
    .run(state,report && JSON.stringify(report),report ? store.now() : null,owner,id,attempt);
  void generator.run(device,snapshot.input).then(report => finish('ready',report))
    .catch(() => { try { finish('failed',null); } catch { /* Lease expiry permits a retry if storage is unavailable. */ } });
  return { state:'pending' };
}
