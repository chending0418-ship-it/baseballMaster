import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';

export function maintain(store, testGameIDs = process.env.BM_TEAM_PURGE_TEST_GAME_IDS?.split(',') ?? []) {
  const db=store.db,cutoff=store.now()-30*86400000;
  // A bad list must never broaden the scope or interrupt normal maintenance.
  const ids = Array.isArray(testGameIDs) ? testGameIDs.map(v => typeof v === 'string' ? v.trim() : '') : [];
  const validIDs = ids.length > 0 && ids.every(id => /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/.test(id));
  const result=store.transaction(()=>{
    // Deleted official games remain archived even after self-service recovery expires.
    const games = validIDs ? db.prepare(`SELECT id,team_id FROM shared_games
      WHERE id IN (SELECT value FROM json_each(?)) AND deleted=1 AND purged=0 AND updated_at<=?`)
      .all(JSON.stringify(ids),cutoff) : [];
    for(const g of games) {
      db.prepare("UPDATE operations SET result='{}',retired=1 WHERE json_extract(result,'$.id')=?").run(g.id);
      db.prepare("UPDATE shared_games SET payload='{}',projection='{}',digest=?,purged=1,revision=revision+1 WHERE id=?").run(createHash('sha256').update('{}').digest('hex'),g.id);
      for(const table of ['conflict_drafts','player_link_changes','game_player_links','history_imports']) db.prepare(`DELETE FROM ${table} WHERE game_id=?`).run(g.id);
      db.prepare('DELETE FROM team_cup_games WHERE team_id=? AND game_id=?').run(g.team_id,g.id);
      db.prepare("DELETE FROM postgame_reports WHERE owner=? AND game_id=?").run("team:" + g.team_id, g.id);
      store.games.revokeAll(g.id);
      db.prepare('INSERT INTO game_changes(team_id,game_id) VALUES(?,?)').run(g.team_id,g.id);
    }
    const teams=db.prepare('SELECT team_id FROM team_deletions WHERE restored_at IS NULL AND deleted_at<=?').all(cutoff);
    for(const {team_id:team} of teams) {
      db.prepare("UPDATE operations SET result='{}',retired=1 WHERE json_extract(result,'$.teamID')=? OR json_extract(result,'$.team.id')=?").run(team,team);
      db.prepare("UPDATE teams SET name='已清除球队' WHERE id=?").run(team);
      db.prepare("UPDATE team_profiles SET profile=? WHERE team_id=?").run(JSON.stringify({shortName:'已清除球队',city:'',players:[]}),team);
      db.prepare("UPDATE members SET nickname='已清除成员' WHERE team_id=?").run(team);
      // Submitted conflict drafts contain their own display-label copies.
      // Preserve the evidence, notes, durable IDs and all other teams' drafts.
      db.prepare(`UPDATE conflict_drafts SET nickname='已清除成员',device_name='已清除设备'
        WHERE game_id IN (SELECT id FROM shared_games WHERE team_id=?)
          AND (nickname<>'已清除成员' OR device_name<>'已清除设备')`).run(team);
      db.prepare('UPDATE audit SET actor_nickname=NULL,actor_device_label=NULL WHERE team_id=?').run(team);
      db.prepare('DELETE FROM team_schedules WHERE team_id=?').run(team);
      db.prepare('DELETE FROM team_cups WHERE team_id=?').run(team);
      db.prepare('DELETE FROM team_restore_devices WHERE team_id=?').run(team);
    }
    // Keep small operation tombstones, so a very old client cannot repeat an expired side effect.
    db.prepare("UPDATE operations SET result='{}',retired=1 WHERE retired=0 AND created_at<=?").run(cutoff);
    return {purgedGames:games.length,expiredTeams:teams.length};
  });
  let compactedChanges=0;
  for(const {team_id:team} of db.prepare('SELECT DISTINCT team_id FROM game_changes').all()) compactedChanges+=store.games.compactChanges(team);
  return {...result,compactedChanges};
}

if(process.argv[1] && import.meta.url===pathToFileURL(resolve(process.argv[1])).href) {
  const {CollaborationStore}=await import('./server.mjs');
  if(!process.env.BM_TEAM_DATABASE)throw new Error('BM_TEAM_DATABASE is required');
  const store=new CollaborationStore({database:process.env.BM_TEAM_DATABASE});
  try{process.stdout.write(JSON.stringify(maintain(store))+'\n');}finally{store.close();}
}
