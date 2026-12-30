import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash,randomBytes,randomUUID } from 'node:crypto';
import { mkdtempSync,rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { CollaborationStore } from '../server.mjs';
import { maintain } from '../maintenance.mjs';
import { fixture } from './match-fixture.mjs';

const op = fields => ({operationID:randomUUID(),...fields});
function history(t,n,disk=false) {
  let now = Date.UTC(2026,11,30);
  const opts = {now:()=>now};
  if (disk) {
    const dir = mkdtempSync(join(tmpdir(),'bm-history-'));
    opts.database=join(dir,'history.sqlite');
    t.after(()=>rmSync(dir,{recursive:true,force:true}));
  }
  let store = new CollaborationStore(opts);
  t.after(()=>store.close());
  const device = store.register(randomBytes(32).toString('base64url'),{label:'历史同步测试'}).deviceID;
  const team = store.createTeam(device,op({name:'测试球队',nickname:'管理员'})).teamID;
  const originals = Array.from({length:n},(_,i)=>{
    const doc=fixture(true);
    doc.payload.seasonID=String(1990+i%35);
    doc.payload.createdAt=(Date.UTC(1990+i%35,4,12)-Date.UTC(2001,0,1))/1000;
    return store.games.create(team,device,op(doc)).id;
  });
  return {device,team,originals,get store(){return store;},
    advance(){now+=3650*86400000;maintain(store,[]);},
    restart(){store.close();store=new CollaborationStore(opts);},
    change(id){store.games.access(team,id,device,op({mode:'public',baseAccessVersion:1}));},
    page(cursor=0){return store.games.list(team,device,cursor);}
  };
}
function loadAll(h,first=0) {
  const seen = new Map();
  let cursor=first;
  for (;;) {
    const p=h.page(cursor);
    assert.ok(p.games.length<=40);
    for (const row of p.games) {
      assert.equal(row.teamID,h.team);
      assert.ok(!seen.has(row.id));
      seen.set(row.id,row);
    }
    assert.ok(p.games.length ? p.cursor>cursor : p.cursor===cursor);
    cursor=p.cursor;
    if (!p.hasMore) break;
    assert.equal(p.games.length,40);
  }
  assert.deepEqual(h.page(cursor).games,[]);
  return seen;
}
test('full history survives compaction, exact page boundaries and a decade of inactivity',t=>{
  for (const count of [0,1,39,40,41,43,80,81,82,161]) {
    const h=history(t,count);
    if (count) h.change(h.originals.at(-1));
    h.advance();
    const all=loadAll(h);
    assert.deepEqual([...all.keys()],h.originals);
    for (const game of all.values()) {
      assert.equal(game.status,'completed'); assert.equal(game.deleted,false);
      assert.equal(game.title,'客队 vs 主队');
      assert.ok(Number.isFinite(game.playedAt));assert.equal(game.timeZone,null);
      assert.ok(h.store.games.document(h.team,game.id,h.device).payload);
    }
  }
});
test('compaction between pages, restart, repeated sync and tombstones converge without dropping newer versions',t=>{
  const h=history(t,83,true);
  const first=h.page();
  h.change(h.originals[0]);
  h.change(h.originals[52]);
  h.store.games.deleteOrRestore(h.team,h.originals[71],h.device,op({deleted:true,baseRevision:1,writerEpoch:1}));
  h.advance();h.restart();
  const rest=loadAll(h,first.cursor);
  const merged=new Map([...first.games.map(g=>[g.id,g]),...rest]);
  assert.deepEqual(merged,loadAll(h));
  assert.equal(merged.size,83);
  assert.equal(merged.get(h.originals[0]).accessMode,'public');
  assert.equal(merged.get(h.originals[71]).deleted,true);
  assert.equal(merged.get(h.originals[71]).title,'');
  assert.equal(merged.get(h.originals[71]).playedAt,null);
  assert.equal(rest.size,44);
});
test('shared sequence numbers can exceed ten million; invalid or future cursors cannot hide the current history',t=>{
  const h=history(t,41);
  h.store.db.prepare("UPDATE sqlite_sequence SET seq=10000001 WHERE name='game_changes'").run();
  h.change(h.originals[1]);h.advance();
  assert.equal(loadAll(h).size,41);
  assert.throws(()=>h.page(10000003),e=>e.status===410 && e.code==='cursor_expired');
  for (const bad of [-1,0.5,Infinity,NaN,Number.MAX_SAFE_INTEGER+1]) assert.throws(()=>h.page(bad),e=>e.status===400);
});
test('large existing database: 5,201 distinct games, mixed years, no page cap and unchanged access rules',t=>{
  const h=history(t,1);
  // Seed already-stored rows in one transaction. Normal uploads keep their own
  // write quotas; reads must remain complete when an installation changes quotas.
  const db=h.store.db,source=db.prepare('SELECT * FROM shared_games WHERE id=?').get(h.originals[0]);
  const columns=Object.keys(source);
  const add=db.prepare('INSERT INTO shared_games('+columns.join(',')+') VALUES('+columns.map(()=>'?').join(',')+')');
  const change=db.prepare('INSERT INTO game_changes(team_id,game_id) VALUES(?,?)');
  h.store.transaction(()=>{
    for(let i=0;i<5200;i++){
      const id=randomUUID(),sourceID=randomUUID();
      const row={...source,id,source_id:sourceID,view_code:randomUUID(),
        payload:source.payload.replaceAll(source.source_id,sourceID).replace('"1990"','"'+(1990+i%30)+'"'),
        projection:source.projection.replaceAll(source.source_id,sourceID)};
      row.digest=createHash('sha256').update(row.payload).digest('hex');
      add.run(...columns.map(c=>row[c]));
      change.run(h.team,id);h.originals.push(id);
    }
  });
  h.change(h.originals.at(-1));h.advance();
  const all=loadAll(h);
  assert.deepEqual([...all.keys()],h.originals);
  assert.equal(all.get(h.originals.at(-1)).accessMode,'public');
  const other=h.store.register(randomBytes(32).toString('base64url'),{label:'非成员'}).deviceID;
  assert.throws(()=>h.store.games.list(h.team,other),e=>e.status===404 || e.status===403);
});

test('each history page rechecks membership once, and stops after revocation', t => {
  const h = history(t,41);
  const membership = h.store.membership.bind(h.store);
  let checks = 0;
  h.store.membership = (...args) => { checks++; return membership(...args); };
  const page = h.page();
  assert.equal(page.games.length,40);
  assert.equal(checks,1);
  assert.ok(page.games.every(row => row.canManageAccess && row.canWrite));
  h.store.db.prepare('UPDATE member_devices SET active=0 WHERE team_id=? AND device_id=?').run(h.team,h.device);
  assert.throws(() => h.page(page.cursor), err => err.status===404);
  assert.equal(checks,2);
});

test('legacy cache upgrade is discoverable on empty pages and uses original match date, never change time', t => {
  const empty = history(t,0).page();
  assert.equal(empty.historyMetadataVersion,1);
  const h=history(t,1), id=h.originals[0];
  h.store.db.prepare(`UPDATE shared_games SET
    projection=json_remove(projection,'$.playedAt','$.timeZone','$.snapshot.home.name'),
    payload=json_set(payload,'$.playedTimeZoneID','Asia/Shanghai','$.playedAt',?) WHERE id=?`)
    .run((Date.UTC(1992,6,8)-Date.UTC(2001,0,1))/1000,id);
  const first=h.page();
  assert.equal(first.historyMetadataVersion,1);
  assert.equal(first.games[0].title,'客队 vs 主队');
  assert.equal(first.games[0].playedAt, Date.UTC(1992,6,8));
  assert.equal(first.games[0].timeZone,'Asia/Shanghai');
  assert.equal(h.page(first.cursor).historyMetadataVersion,1);
  assert.deepEqual(h.page(first.cursor).games,[]);
  h.store.games.deleteOrRestore(h.team,id,h.device,op({deleted:true,baseRevision:1,writerEpoch:1}));
  const tombstone=h.page(first.cursor).games[0];
  assert.equal(tombstone.title,'');
  assert.equal(tombstone.playedAt,null);
  assert.equal(tombstone.timeZone,null);
});
