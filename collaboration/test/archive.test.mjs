import test from 'node:test';
import assert from 'node:assert/strict';
import {randomBytes,randomUUID} from 'node:crypto';
import {mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {CollaborationStore} from '../server.mjs';
import {fixture} from './match-fixture.mjs';
import {maintain} from '../maintenance.mjs';
const secret=()=>randomBytes(32).toString('base64url'),op=b=>({operationID:randomUUID(),...b});
test('portable archive exports complete formal records and tombstones without granting access',t=>{
 let now=Date.now();const s=new CollaborationStore({now:()=>now});t.after(()=>s.close());
 const credential=secret(),admin=s.register(credential,{label:'iPhone'}).deviceID,recovery=secret();
 const team=s.createTeam(admin,op({name:'海浪',nickname:'教练',recoveryToken:recovery})).teamID;
 const body=fixture(true),a=s.games.create(team,admin,op(body)),b=s.games.create(team,admin,op(fixture(true)));
 s.games.access(team,a.id,admin,op({mode:'public',baseAccessVersion:1}));
 s.games.deleteOrRestore(team,b.id,admin,op({deleted:true,baseRevision:1,writerEpoch:1}));
 const manifest=s.archives.manifest(team,admin);assert.equal(manifest.games.length,2);
 const item=s.archives.item(team,a.id,admin,manifest.snapshot);assert.deepEqual(item.payload,body.payload);assert.deepEqual(item.projection,JSON.parse(s.db.prepare('SELECT projection FROM shared_games WHERE id=?').get(a.id).projection));
 const all=JSON.stringify([manifest,item]);for(const privateValue of [credential,recovery,a.viewCode])assert.equal(all.includes(privateValue),false);
 assert.equal('writerDeviceID' in item,false);assert.equal('accessMode' in item,false);
 assert.equal(s.archives.item(team,b.id,admin,manifest.snapshot).deleted,true);
 assert.equal(s.archives.finish(team,admin,op({snapshot:manifest.snapshot})).verified,true);
 const deleted=s.archives.item(team,b.id,admin,manifest.snapshot);
 now+=31*86400000;assert.equal(maintain(s).purgedGames,0);
 const after=s.archives.manifest(team,admin),archived=s.archives.item(team,b.id,admin,after.snapshot);
 assert.deepEqual(archived,deleted);
 const row=s.db.prepare('SELECT revision,epoch,updated_at FROM shared_games WHERE id=?').get(b.id);
 const repeated=s.games.deleteOrRestore(team,b.id,admin,op({deleted:true,baseRevision:row.revision,writerEpoch:row.epoch}));
 assert.equal(repeated.updatedAt,row.updated_at);
 assert.equal(repeated.serverRevision,row.revision);
 assert.throws(()=>s.games.deleteOrRestore(team,b.id,admin,op({deleted:false,baseRevision:row.revision,writerEpoch:row.epoch})),e=>e.code==='restore_expired');
});
test('archive export is admin-only and rejects mixed revisions, removal, wrong team and old snapshots',t=>{
 const s=new CollaborationStore();t.after(()=>s.close());const admin=s.register(secret(),{label:'iPhone'}).deviceID,team=s.createTeam(admin,op({name:'海浪',nickname:'教练'})).teamID;
 const body=fixture(),game=s.games.create(team,admin,op(body)),start=s.archives.manifest(team,admin);
 for(const role of ['scorer','member']) {const device=s.register(secret(),{label:role}).deviceID,token=secret();s.invite(team,admin,op({role,token}));s.redeem(device,op({token,nickname:role}));assert.throws(()=>s.archives.manifest(team,device),e=>e.code==='forbidden');assert.throws(()=>s.archives.item(team,game.id,device,start.snapshot));}
 s.games.update(team,game.id,admin,op({...body,baseRevision:1,writerEpoch:1}));
 assert.throws(()=>s.archives.item(team,game.id,admin,start.snapshot),e=>e.code==='archive_changed');
 assert.throws(()=>s.archives.finish(team,admin,op({snapshot:start.snapshot})),e=>e.code==='archive_changed');
 const other=s.createTeam(admin,op({name:'飞鹰',nickname:'教练'})).teamID;
 assert.throws(()=>s.archives.item(other,game.id,admin,s.archives.manifest(other,admin).snapshot),e=>e.code==='not_found');
});

test('self-service includes day 30, then closes without purging or restoring earlier sharing', t => {
  const day = 86400000, start = Date.now();
  let now = start;
  const s = new CollaborationStore({now: () => now});
  t.after(() => s.close());
  const admin = s.register(secret(),{label:'管理员'}).deviceID;
  const team = s.createTeam(admin,op({name:'海浪',nickname:'教练'})).teamID;
  const archived = [];
  for (const elapsed of [29 * day, 30 * day, 30 * day + 1]) {
    const g = s.games.create(team,admin,op(fixture(true)));
    s.games.access(team,g.id,admin,op({mode:'public',baseAccessVersion:1}));
    s.games.deleteOrRestore(team,g.id,admin,op({deleted:true,baseRevision:1,writerEpoch:1}));
    archived.push({g,elapsed});
  }
  for (const {g,elapsed} of archived) {
    now = start + elapsed;
    assert.equal(maintain(s).purgedGames,0);
    const restore = () => s.games.deleteOrRestore(team,g.id,admin,op({deleted:false,baseRevision:2,writerEpoch:2}));
    if (elapsed <= 30 * day) {
      const result = restore();
      assert.equal(result.deleted,false);
      assert.equal(result.accessMode,'closed');
      assert.equal(result.liveEnabled,false);
      assert.ok(s.games.document(team,g.id,admin).payload);
    } else {
      assert.throws(restore, e => e.status === 410 && e.code === 'restore_expired');
      assert.equal(s.games.document(team,g.id,admin).payload,null);
      const {snapshot} = s.archives.manifest(team,admin);
      assert.ok(s.archives.item(team,g.id,admin,snapshot).payload);
    }
    assert.throws(() => s.games.publicRead(g.viewCode),e => e.code === 'not_found');
  }
});

test('restart and hourly maintenance retain formal archives and reject malformed purge lists', t => {
  const dir = mkdtempSync(join(tmpdir(),'bm-archive-'));
  let now = Date.now();
  const options = {database:join(dir,'test.sqlite'), now:() => now};
  let s = new CollaborationStore(options);
  const key = 'BM_TEAM_PURGE_TEST_GAME_IDS', saved = process.env[key];
  t.after(() => {
    if (saved === undefined) delete process.env[key]; else process.env[key] = saved;
    s.close();
    rmSync(dir,{recursive:true,force:true});
  });
  const admin = s.register(secret(),{label:'管理员'}).deviceID;
  const team = s.createTeam(admin,op({name:'海浪',nickname:'教练'})).teamID;
  const viewers = ['scorer','member'].map(role => {
    const device = s.register(secret(),{label:role}).deviceID, token = secret();
    s.invite(team,admin,op({role,token}));
    s.redeem(device,op({token,nickname:role}));
    return device;
  });
  const formal = s.games.create(team,admin,op(fixture(true)));
  const testGame = s.games.create(team,admin,op(fixture(true)));
  const active = s.games.create(team,admin,op(fixture(true)));
  for (const {id} of [formal,testGame]) {
    s.games.deleteOrRestore(team,id,admin,op({deleted:true,baseRevision:1,writerEpoch:1}));
  }
  const read = () => s.db.prepare('SELECT * FROM shared_games WHERE id=?').get(formal.id);
  const before = read();
  s.close();
  now += 31 * 86400000;
  s = new CollaborationStore(options);
  delete process.env[key];
  assert.equal(maintain(s).purgedGames,0);
  for (const ids of ['', '  ', '*', randomUUID(), formal.id + ',bad', testGame.id + ',']) {
    process.env[key] = ids;
    assert.equal(maintain(s).purgedGames,0);
  }
  process.env[key] = [active.id,'  ' + testGame.id + ' ',testGame.id].join(',');
  now += 3600000;
  assert.equal(maintain(s).purgedGames,1);
  now += 3600000;
  assert.equal(maintain(s).purgedGames,0);
  assert.deepEqual(read(),before);
  assert.ok(s.games.document(team,active.id,admin).payload);
  const manifest = s.archives.manifest(team,admin);
  assert.equal(s.archives.item(team,testGame.id,admin,manifest.snapshot).payload,null);
  assert.ok(s.archives.item(team,formal.id,admin,manifest.snapshot).payload);
  for (const device of viewers) {
    assert.equal(s.games.document(team,formal.id,device).payload,null);
    assert.throws(() => s.archives.item(team,formal.id,device,manifest.snapshot), e => e.code === 'forbidden');
    assert.throws(() => s.games.deleteOrRestore(team,formal.id,device,
      op({deleted:false,baseRevision:2,writerEpoch:2})), e => e.code === 'forbidden');
  }
});
