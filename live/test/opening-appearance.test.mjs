import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';

const source = readFileSync(new URL('../public/app.js', import.meta.url), 'utf8');
const placeholder = { addEventListener() {} };
const context = {
  document: { getElementById: () => placeholder, querySelectorAll: () => [], addEventListener() {} },
  location: { pathname: '/livestreaming/novideo/' }, window: { addEventListener() {} }, setInterval() {}
};
const shouldHide = runInNewContext(source + '\nisAbandonedOpeningAppearance;', context);
const ghost = { kind: 'appearance', inning: 1, isTop: true, status: 'current',
  appearanceID: 'old-opening', player: { id: 'home-leadoff', number: 12 }, details: [] };
const snapshot = { currentAppearanceID: 'actual-appearance',
  home: { lineup: [{ player: ghost.player }] },
  away: { lineup: [{ player: { id: 'away-leadoff', number: 12 } }] } };
test('hide the abandoned opening appearance without dropping a same-number visiting hitter', () => {
  assert.equal(shouldHide(ghost, snapshot), true);
  assert.equal(shouldHide({ ...ghost, player: snapshot.away.lineup[0].player }, snapshot), false);
});
test('preserve the actual appearance and genuine records', () => {
  for (const entry of [
    { ...ghost, appearanceID: snapshot.currentAppearanceID },
    { ...ghost, status: 'completed' }, { ...ghost, status: 'interrupted' },
    { ...ghost, status: 'review' }, { ...ghost, details: [{ text: 'ball' }] },
    { ...ghost, order: 1 }, { ...ghost, situation: { outs: 0 } },
    { ...ghost, isTop: false }, { ...ghost, inning: 2 }, { ...ghost, kind: 'event' }
  ]) assert.equal(shouldHide(entry, snapshot), false);
  assert.equal(shouldHide(ghost, { ...snapshot, away: {} }), false);
});
