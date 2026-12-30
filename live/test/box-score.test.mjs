import assert from 'node:assert/strict';
import test from 'node:test';
import { validateSnapshot } from '../server.mjs';
import { uiSnapshot } from './fixture.mjs';
import { boxScoreFor } from './box-score-fixture.mjs';

test('accept complete and older publications, reject ambiguous players or non-public statistics', () => {
  const s = uiSnapshot();
  validateSnapshot(s);
  s.boxScore = boxScoreFor(s);
  validateSnapshot(s);
  for (const change of [
    b => { b.away.push(b.away[0]); },
    b => { b.away[0].batting.walks = -1; },
    b => { delete b.home[0].pitching.strikes; },
    b => { b.home[0].player.privateNotes = 'private'; },
    b => { b.home[0].pitching.other = 1; },
    b => { delete b.isComplete; },
  ]) {
    const copy = structuredClone(s); change(copy.boxScore);
    assert.throws(() => validateSnapshot(copy));
  }
  s.mode = 'coachPitch';
  assert.throws(() => validateSnapshot(s));
  for (const row of [...s.boxScore.away, ...s.boxScore.home]) delete row.pitching;
  validateSnapshot(s);
});

test('rates distinguish sacrifice flies and bunts, strike percentage uses all pitches, and an undefined rate stays blank', async () => {
  const { readFileSync } = await import('node:fs');
  const { runInNewContext } = await import('node:vm');
  const source = readFileSync(new URL('../public/app.js', import.meta.url), 'utf8');
  const stub = { addEventListener() {} };
  const context = { document: { getElementById: () => stub, querySelectorAll: () => [], addEventListener() {} },
    window: stub, location: { pathname: '/livestreaming/novideo/' }, setInterval() {} };
  const { battingMetrics, pitchingMetrics } = runInNewContext(source + '\n;({battingMetrics,pitchingMetrics})', context);
  const row = boxScoreFor(uiSnapshot()).away[3];
  Object.assign(row.batting, { atBats: 4, hits: 2, doubles: 1, walks: 1, sacrifices: 2 });
  row.sacrificeFlies = 1;
  const b = battingMetrics(row);
  assert.deepEqual([b.AVG, b.OBP, b.SLG, b.OPS], ['.500', '.500', '.750', '1.250']);
  delete row.sacrificeFlies;
  assert.equal(battingMetrics(row).OBP, null);
  const p = { pitching: { outsRecorded: 1, hits: 2, walks: 1, pitches: 20, strikes: 12, earnedRuns: 1 } };
  assert.equal(pitchingMetrics(p)['S%'], '60.0%');
  assert.equal(pitchingMetrics(p).ERA, '21.00'); assert.equal(pitchingMetrics(p).WHIP, '9.00');
  Object.assign(p.pitching, { outsRecorded: 0, pitches: 0, strikes: 0 });
  for (const key of ['S%', 'ERA', 'WHIP']) assert.equal(pitchingMetrics(p)[key], null);
});
