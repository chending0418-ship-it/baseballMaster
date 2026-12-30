// Trusted local builds only. No production URLs, databases, credentials or data.
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {randomBytes,randomUUID} from 'node:crypto';
import {mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join,resolve} from 'node:path';
import {fileURLToPath,pathToFileURL} from 'node:url';
import {fixture} from '../../collaboration/test/match-fixture.mjs';
import {uiSnapshot} from '../../live/test/fixture.mjs';

const [website,rollback]=process.argv.slice(2);
assert.ok(website && rollback,'Pass website repository and isolated fallback directory');
const tool=fileURLToPath(new URL('./verify-service-bundle.py',import.meta.url));
const work=mkdtempSync(join(tmpdir(),'bm-rollback-check-'));
const current=join(work,'current');
const verify=(mode,path)=>JSON.parse(execFileSync('python3',[tool,'--website',website,mode,path],{encoding:'utf8'}));
const load=(dir,file)=>import(pathToFileURL(resolve(dir,'team','collaboration',file+'.mjs')));
const day=86400000, op=b=>({...b,operationID:randomUUID()});
let now=Date.UTC(2026,11,30),store;
const opts={database:join(work,'synthetic.sqlite'),now:()=>now};
function close(){
  assert.equal(store.db.prepare('PRAGMA integrity_check').get().integrity_check,'ok');
  assert.deepEqual(store.db.prepare('PRAGMA foreign_key_check').all(),[]);
  store.close();store=null;
}
try {
  const previous=verify('--check-rollback',rollback);
  const candidate=verify('--prepare',current);
  assert.deepEqual(verify('--check',current),candidate);
  const {CollaborationStore}=await load(current,'server');
  store=new CollaborationStore(opts);
  const d=store.register(randomBytes(32).toString('base64url'),{label:'合成设备'}).deviceID;
  const t=store.createTeam(d,op({name:'验证球队',nickname:'管理员'})).teamID;
  const create=()=>store.games.create(t,d,op(fixture(true)));
  const normal=Array.from({length:82},create);
  const g=create(),original=store.games.document(t,g.id,d);
  store.games.deleteOrRestore(t,g.id,d,op({deleted:true,baseRevision:1,writerEpoch:1}));
  store.games.access(t,normal.at(-1).id,d,op({mode:'public',baseAccessVersion:1}));
  const code=store.broadcasts.sources(t,d).code;
  now+=31*day;
  close();
  const passes=[];
  for(const dir of [current,rollback,current,rollback,current]){
    const {CollaborationStore:Service}=await load(dir,'server');
    const {maintain}=await load(dir,'maintenance');
    store=new Service(opts);
    const active=store.games.create(t,d,op(fixture()));
    // Reopened historical copies use a different Android ID. That ID
    // must never silently bind the wrong game, even on the fallback.
    const imported=fixture(true);
    const sourceID=imported.payload.id;
    imported.payload.id=imported.projection.gameID=active.id;
    imported.payload.ourTeamID=imported.payload.state.homeTeam.id;
    imported.payload.isHome=true;
    Object.assign(imported,{sourceID,sourceTeamID:imported.payload.ourTeamID,playerLinks:[]});
    const previewToken=store.imports.preview(t,d,imported).token;
    const second=store.imports.commit(t,d,op({...imported,previewToken,independent:true}));
    assert.throws(()=>store.broadcasts.publish(t,d,{snapshot:{...uiSnapshot(),gameID:active.id},writerEpoch:1}),
      err=>err.code==='broadcast_game_ambiguous');
    store.games.deleteOrRestore(t,second.id,d,op({deleted:true,baseRevision:1,writerEpoch:1}));
    const activeSource=store.games.document(t,active.id,d).payload.id;
    const result=store.broadcasts.publish(t,d,{snapshot:{...uiSnapshot(),gameID:activeSource},writerEpoch:1});
    assert.equal(result.selected,true);
    assert.equal(store.broadcasts.read(code).active,true);
    store.games.deleteOrRestore(t,active.id,d,op({deleted:true,baseRevision:1,writerEpoch:1}));
    assert.equal(store.broadcasts.read(code).active,false);
    assert.equal(maintain(store,[]).purgedGames,0);
    let cursor=0;
    const found=new Set();
    for(;;){
      const page=store.games.list(t,d,cursor);
      for(const game of page.games)if(!game.deleted)found.add(game.id);
      if(!page.hasMore)break;
      assert.ok(page.cursor>cursor);cursor=page.cursor;
    }
    assert.deepEqual(found,new Set(normal.map(r=>r.id)));
    assert.throws(()=>store.games.deleteOrRestore(t,g.id,d,op({deleted:false,baseRevision:2,writerEpoch:2})),err=>err.code==='restore_expired');
    assert.equal(store.games.document(t,g.id,d).payload,null);
    const item=store.archives.item(t,g.id,d,store.archives.manifest(t,d).snapshot);
    assert.deepEqual(item.payload,original.payload);assert.equal(item.deleted,true);
    passes.push({commit:dir===current?candidate.servicesCommit:previous.servicesCommit,visible:found.size,archiveIntact:true,feedRetired:true,ambiguousCopyBlocked:true});
    close();
  }
  assert.deepEqual(verify('--check-rollback',rollback),previous);
  console.log(JSON.stringify({passes},null,2));
} finally {
  store?.close();rmSync(work,{recursive:true,force:true});
}
