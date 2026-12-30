// Synthetic clubs. The same uniform number on opposite teams must stay team-scoped.
export function boxScoreFor(s) {
  function side(team) {
    return s[team].lineup.map(({ player }) => {
      const batting = { plateAppearances: 0, atBats: 0, runs: 0, hits: 0, doubles: 0, triples: 0, homeRuns: 0,
        runsBattedIn: 0, walks: 0, hitByPitch: 0, strikeouts: 0, stolenBases: 0, caughtStealing: 0, sacrifices: 0 };
      const row = { player, batting, errors: 0, sacrificeFlies: 0 };
      if (player.id === s.batter.id) Object.assign(batting, { plateAppearances: 3, atBats: 2, hits: 1, walks: 1 });
      if (s[team].pitcherID === player.id) row.pitching = { outsRecorded: 5, battersFaced: 8, hits: 2, runs: 1,
        earnedRuns: 0, walks: 1, hitByPitch: 0, strikeouts: 2, wildPitches: 0, pitches: 28, strikes: 16 };
      return row;
    });
  }
  return { away: side('away'), home: side('home'), isComplete: true };
}
