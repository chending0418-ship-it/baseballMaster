import { can } from './permissions.mjs';

const fields = new Set(['operationID', 'id', 'name', 'gameIDs', 'expectedRevision', 'deleted']);
const mayAdd = (actor, game) => can(actor.role, 'addGameToCup', { responsible: game.responsible_member === actor.id });

export class TeamCups {
  constructor(store, check, uuid, label) {
    this.store = store;
    this.db = store.db;
    this.check = check;
    this.uuid = uuid;
    this.label = label;
    this.db.exec(`
      CREATE TABLE IF NOT EXISTS team_cups(
        team_id TEXT NOT NULL REFERENCES teams(id), id TEXT NOT NULL, name TEXT NOT NULL,
        revision INTEGER NOT NULL CHECK(revision > 0), deleted INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL, PRIMARY KEY(team_id,id));
      CREATE INDEX IF NOT EXISTS deleted_cups ON team_cups(team_id,id,revision) WHERE deleted=1;
      CREATE UNIQUE INDEX IF NOT EXISTS shared_game_identity ON shared_games(team_id,id);
      CREATE TABLE IF NOT EXISTS team_cup_games(
        team_id TEXT NOT NULL, cup_id TEXT NOT NULL, game_id TEXT NOT NULL,
        PRIMARY KEY(team_id,game_id),
        FOREIGN KEY(team_id,cup_id) REFERENCES team_cups(team_id,id) ON DELETE CASCADE,
        FOREIGN KEY(team_id,game_id) REFERENCES shared_games(team_id,id) ON DELETE CASCADE);
      CREATE INDEX IF NOT EXISTS cup_membership ON team_cup_games(team_id,cup_id);
      CREATE INDEX IF NOT EXISTS cup_candidates ON shared_games(team_id,id,responsible_member)
        WHERE deleted=0 AND purged=0 AND scheduled=0;
      CREATE TRIGGER IF NOT EXISTS cup_game_visibility AFTER UPDATE OF deleted,scheduled ON shared_games
        WHEN (OLD.deleted=0 AND OLD.scheduled=0) != (NEW.deleted=0 AND NEW.scheduled=0)
        BEGIN
          UPDATE team_cups SET revision=revision+1
          WHERE team_id=NEW.team_id AND id=(
            SELECT cup_id FROM team_cup_games WHERE team_id=NEW.team_id AND game_id=NEW.id);
        END;
    `);
  }

  games(team) {
    // The foreign-key index also starts with (team_id,id), but would fetch every large game row.
    return this.db.prepare(`SELECT g.id,g.responsible_member,m.cup_id
      FROM shared_games g INDEXED BY cup_candidates
      LEFT JOIN team_cup_games m ON m.team_id=g.team_id AND m.game_id=g.id
      WHERE g.team_id=? AND g.deleted=0 AND g.purged=0 AND g.scheduled=0 ORDER BY g.id`).all(team);
  }

  list(team, device, receipt) {
    const actor = this.store.membership(team, device, 'readCups');
    const games = this.games(team);
    if (receipt) {
      // A retry must not expose a former administrator's list, or succeed as a new
      // member of the same team after a handoff, role change or team restoration.
      this.check(receipt.memberID === actor.id, 403, 'forbidden', '球队身份已变化，请刷新赛会。');
      if (!can(actor.role, 'manageCups')) {
        this.check(receipt.addedGameIDs?.length, 403, 'forbidden', '管理权限已变化，请刷新赛会。');
        const pending = new Set(receipt.addedGameIDs);
        for (const game of games) {
          if (pending.has(game.id) && mayAdd(actor, game)) pending.delete(game.id);
        }
        this.check(!pending.size, 403, 'forbidden', '记分权限已变化，请刷新赛会。');
      }
    }
    const cups = new Map();
    for (const { id, name, revision } of this.db.prepare(`SELECT id,name,revision FROM team_cups
      WHERE team_id=? AND deleted=0 ORDER BY created_at,id`).all(team)) {
      cups.set(id, { id, name, gameIDs: [], revision });
    }
    const addableGameIDs = [];
    for (const game of games) {
      if (game.cup_id) cups.get(game.cup_id).gameIDs.push(game.id);
      else if (mayAdd(actor, game)) addableGameIDs.push(game.id);
    }
    return { teamID: team, cups: [...cups.values()], addableGameIDs };
  }

  save(team, device, body) {
    this.check(Object.keys(body).every(key => fields.has(key)) &&
      this.uuid(body.operationID) && this.uuid(body.id) && this.label(body.name) &&
      typeof body.deleted === 'boolean' && Number.isSafeInteger(body.expectedRevision) && body.expectedRevision >= 0 &&
      Array.isArray(body.gameIDs) && body.gameIDs.length <= this.store.maxGamesPerTeam && body.gameIDs.every(this.uuid));
    const id = body.id.toLowerCase(), name = body.name.trim(), { deleted, expectedRevision } = body;
    const gameIDs = body.gameIDs.map(game => game.toLowerCase()).sort();
    const requested = new Set(gameIDs);
    this.check(requested.size === gameIDs.length);
    const request = { ...body, operationID: body.operationID.toLowerCase(), id, gameIDs };
    let actor;
    const receipt = this.store.operation(device, request, 'teamCup:' + team, () => {
      actor = this.store.membership(team, device, deleted || !expectedRevision ? 'manageCups' : 'editCup');
    }, () => {
      const current = this.db.prepare('SELECT name,revision,deleted FROM team_cups WHERE team_id=? AND id=?').get(team, id);
      this.check(!current?.deleted && (current?.revision ?? 0) === expectedRevision && (!deleted || current),
        409, 'cup_changed', '赛会已更新或删除，请刷新核对。');
      const games = new Map(this.games(team).map(game => [game.id, game]));
      const added = [];
      for (const gameID of gameIDs) {
        const game = games.get(gameID);
        this.check(game, 404, 'not_found', '比赛不存在或无法加入本队赛会。');
        if (game.cup_id === id) continue;
        this.check(!game.cup_id, 409, 'cup_game_conflict', '比赛已加入其他赛会，请刷新核对。');
        this.check(!deleted);
        this.check(mayAdd(actor, game), 403, 'forbidden', '只能加入自己负责的比赛。');
        added.push(gameID);
      }
      const removed = [];
      for (const game of games.values()) {
        if (game.cup_id === id && !requested.has(game.id)) removed.push(game.id);
      }
      const admin = can(actor.role, 'manageCups');
      this.check(admin || (current && !deleted && current.name === name && !removed.length && added.length),
        403, 'forbidden', '记分员只能向已有赛会添加自己负责的比赛。');

      if (!current) {
        this.db.prepare('INSERT INTO team_cups(team_id,id,name,revision,created_at) VALUES(?,?,?,1,?)')
          .run(team, id, name, this.store.now());
      } else {
        this.db.prepare('UPDATE team_cups SET name=?,revision=revision+1,deleted=? WHERE team_id=? AND id=?')
          .run(deleted ? '' : name, Number(deleted), team, id);
      }
      if (deleted) {
        this.db.prepare('DELETE FROM team_cup_games WHERE team_id=? AND cup_id=?').run(team, id);
      } else {
        // Apply only visible deltas. Restore a soft-deleted game to its original cup, if still present.
        const remove = this.db.prepare('DELETE FROM team_cup_games WHERE team_id=? AND cup_id=? AND game_id=?');
        const add = this.db.prepare('INSERT INTO team_cup_games(team_id,cup_id,game_id) VALUES(?,?,?)');
        for (const gameID of removed) remove.run(team, id, gameID);
        for (const gameID of added) add.run(team, id, gameID);
      }
      this.store.audit(team, device, deleted ? 'cupDeleted' : current ? 'cupUpdated' : 'cupCreated', id);
      // Keep only reauthorization data in the operation log. Never cache a whole team response.
      return { teamID: team, memberID: actor.id, addedGameIDs: admin ? null : added };
    });
    return this.list(team, device, receipt);
  }
}
