// Reconstruct the anonymous analysis from the stored match, independently of the device opening it.
const sum = numbers => numbers.reduce((a, b) => a + b, 0);
const lower = value => typeof value === 'string' ? value.toLowerCase() : undefined;
const columns = (line, keys) => keys.map(key => line[key] ?? 0);
function statMap(value) {
  const entries = Array.isArray(value) ? value.reduce((pairs, v, i) => {
    if (i % 2 === 0) pairs.push([v, value[i + 1]]);
    return pairs;
  }, []) : Object.entries(value ?? {});
  return new Map(entries.map(([id, line]) => [lower(id), line]));
}
const resolved = new Map(Object.entries({
  '一垒安打':'1B','二垒安打':'2B','三垒安打':'3B','本垒打':'HR','滚地出局':'GO','飞球出局':'FO',
  '平飞接杀':'LO','界外飞球接杀':'FF','内野高飞必死':'IF','对方失误':'E','野手选择':'FC','触杀其他跑者':'TAG',
  '牺牲触击':'SH','牺牲高飞':'SF','双杀':'DP','三杀':'TP'
}));
const kinds = new Set([...resolved.values(), 'BB','IBB','HBP','K','K-BUNT','SB','CS','WP','PB','E-ADV','BALK','HALF-END','END']);
const categories = new Set(['battedBall','runner','out','substitution','violation','tiebreak','correction','game']);
function situation(event, aliases) {
  const notation = resolved.get(event.resolvedOutcome) ?? event.notation;
  const kind = ['ꓘ','K-F'].includes(notation) ? 'K' : kinds.has(notation) ? notation : event.category;
  const result = { inning: event.inning, top: event.isTop, kind: kinds.has(kind) || categories.has(kind) ? kind : 'game',
    pending: event.needsReview === true, batter: aliases.get(lower(event.plateAppearanceBatterID)) };
  if (kind === 'E-ADV') result.fielder = aliases.get(lower(event.secondaryPlayerID));
  for (const phase of ['before','after']) {
    const state = event[phase + 'Situation'];
    if (!state) continue;
    if (Array.isArray(state.baseRunners)) {
      const bases = state.baseRunners.reduce((mask, runner) => mask | (1 << (runner.base - 1)), 0);
      result[phase] = [state.inning, Number(state.isTop), state.outs, bases, state.balls, state.strikes];
    }
    if (Array.isArray(state.awayRunsByInning) && Array.isArray(state.homeRunsByInning))
      result[phase + 'Score'] = [sum(state.awayRunsByInning), sum(state.homeRunsByInning)];
  }
  return result;
}
function importance(e) {
  if (e.pending) return -1;
  const homer = e.kind === 'HR' ? 7 : 0;
  if (!e.beforeScore || !e.afterScore) return homer;
  const lead = e.beforeScore[0] - e.beforeScore[1], after = e.afterScore[0] - e.afterScore[1];
  const runs = sum(e.afterScore) - sum(e.beforeScore);
  const stop = runs === 0 && (e.before?.[3] & 6) && Math.abs(lead) <= 2 &&
    ['K','K-BUNT','GO','FO','LO','FF','IF','DP','TP','CS','TAG'].includes(e.kind);
  return homer + Math.max(0, runs) * 5 + (Math.sign(lead) !== Math.sign(after) ? 12 : 0) +
    (stop ? 6 : 0) + (['DP','TP'].includes(e.kind) ? 5 : 0);
}
function gameDate(game) {
  const date = new Date((game.playedAt ?? game.startedAt ?? game.scheduledAt ?? game.createdAt) * 1000 + 978307200000);
  if (!Number.isFinite(date.getTime())) return '';
  const format = timeZone => new Intl.DateTimeFormat('sv-SE', { timeZone, year:'numeric', month:'2-digit', day:'2-digit',
    hour:'2-digit', minute:'2-digit', hourCycle:'h23' }).format(date);
  try { return format(game.playedTimeZoneID ?? 'Asia/Shanghai'); } catch { return format('UTC'); }
}
export function postgameSnapshot(game) {
  const s = game.state, mode = game.rules.mode ?? 'standard';
  const batting = statMap(s.batting), pitching = statMap(s.pitching), fielding = statMap(s.fielding);
  const aliases = new Map(), names = {}, players = [], teamNames = [];
  for (const [side, prefix] of ['away','home'].entries()) {
    const team = s[prefix + 'Team'];
    teamNames.push(team.shortName || team.name);
    const primary = game.isSpectator ? side === 0 : (side === 1) === game.isHome;
    const lineup = primary ? game.lineup : game.secondaryLineup;
    const ids = new Set([...(Array.isArray(lineup) ? lineup.map(p => p?.playerID) : []), ...s[prefix + 'BattingOrderIDs'],
      ...(Array.isArray(s[prefix + 'ExitedPlayerIDs']) ? s[prefix + 'ExitedPlayerIDs'] : []), ...(s[prefix + 'FieldingPlayerIDs'] ?? [])].map(lower));
    for (const player of team.players) {
      const key = lower(player.id), b = batting.get(key), p = pitching.get(key), f = fielding.get(key);
      if (aliases.has(key) || (!ids.has(key) && !b && !p && !f)) continue;
      const id = 'P' + (players.length + 1);
      aliases.set(key, id);
      const numbers = player.jerseyNumbers ?? player.numbers ?? [];
      const label = numbers.length ? numbers.map(n => '#' + n).join(' / ') : '暂无背号';
      names[id] = (side ? '主队 ' : '客队 ') + label + ' ' + (player.chineseName || player.englishName || '#' + (numbers[0] ?? '—'));
      const [hits, doubles, triples, hr] = columns(b ?? {}, ['hits','doubles','triples','homeRuns']);
      const tb = Math.max(0, hits - doubles - triples - hr) + doubles * 2 + triples * 3 + hr * 4;
      players.push({ id, side, games: 1, batting: [...columns(b ?? {}, ['plateAppearances','atBats','hits']), tb,
        ...columns(b ?? {}, ['runs','runsBattedIn','walks','hitByPitch','strikeouts','stolenBases','caughtStealing'])],
        pitching: p && mode !== 'coachPitch' ? columns(p, ['outsRecorded','battersFaced','hits','runs','earnedRuns','walks','strikeouts','pitches','strikes']) : undefined,
        fielding: columns(f ?? {}, ['putouts','assists','errors','doublePlays']) });
    }
  }
  const records = s.scoringEvents ?? [];
  const events = records.filter(e => e && e.notation !== 'PREGAME-LINEUP' && !['clock','pitch'].includes(e.category))
    .map((e, index) => ({ event: situation(e, aliases), index }))
    .sort((a,b) => importance(b.event) - importance(a.event)).slice(0,18).sort((a,b) => a.index - b.index).map(e => e.event);
  const match = { mode, ownHome: game.isSpectator || !game.ourTeamID ? undefined : game.isHome,
    away: s.awayRunsByInning.slice(0,s.inning), home: s.homeRunsByInning.slice(0,s.inning),
    totals: [sum(s.awayRunsByInning), s.awayHits, s.awayErrors, sum(s.homeRunsByInning), s.homeHits, s.homeErrors],
    incomplete: !records.length || s.statisticsIncomplete === true || records.some(e => e?.needsReview), events };
  return { input: { scope: 'single', games: [match], players, ...(game.recordingLanguage === 'ja' ? { reportLanguage: 'ja' } : {}) }, names, teamNames, subtitle: [gameDate(game), '已结束'].filter(Boolean).join(' · ') };
}
