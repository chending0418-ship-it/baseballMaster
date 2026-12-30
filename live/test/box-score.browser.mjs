import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import { BASE, createLiveServer } from '../server.mjs';
import { uiSnapshot } from './fixture.mjs';
import { boxScoreFor } from './box-score-fixture.mjs';

const require = createRequire(import.meta.url);
const pw = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const local = process.env.LIVE_BROWSER_ORIGIN ? null : createLiveServer();
if (local) await new Promise(resolve => local.server.listen(0, '127.0.0.1', resolve));
const origin = process.env.LIVE_BROWSER_ORIGIN || 'http://127.0.0.1:' + local.server.address().port;
const output = process.env.LIVE_QA_OUTPUT;
if (output) mkdirSync(output, { recursive: true });
try {
  for (const engine of ['webkit', 'chromium']) {
    const browser = await pw[engine].launch(engine === 'chromium' && process.env.CHROME_PATH
      ? { executablePath: process.env.CHROME_PATH } : {});
    const token = randomBytes(32).toString('hex');
    const state = uiSnapshot(); let code;
    const publish = async (method, body) => {
      const response = await fetch(origin + BASE + '/api/sessions' + (code ? '/' + code : ''), { method,
        headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' }, body: body && JSON.stringify(body) });
      assert.ok(response.ok, 'HTTP ' + response.status);
      return response.json();
    };
    try {
      code = (await publish('POST', { requestID: randomUUID(), createdAt: Date.now(), snapshot: state })).code;
      const page = await browser.newPage({ viewport: { width: engine === 'webkit' ? 320 : 390, height: 844 },
        colorScheme: engine === 'webkit' ? 'light' : 'dark' });
      const errors = []; page.on('pageerror', error => errors.push(error.message));
      await page.clock.install();
      await page.goto(origin + BASE + '/' + code);
      await page.getByRole('button', { name: '本场技术统计' }).click();
      const notice = page.locator('#stats-notice'), batting = page.locator('#batting-table tbody tr');
      assert.match(await notice.innerText(), /尚未提供完整/);
      const cells = row => row.locator('td').allTextContents();
      assert.deepEqual((await cells(batting.nth(3))).slice(0, 3), ['—', '1', '.500']);
      async function update() {
        state.revision++;
        await publish('PUT', state);
        await page.clock.runFor(10100);
        await page.waitForFunction(r => revision === r && !inFlight, state.revision);
      }
      state.boxScore = boxScoreFor(state); await update();
      assert.deepEqual((await cells(batting.nth(3))).slice(0, 5), ['3', '1', '.500', '.667', '.500']);
      assert.equal(await notice.isVisible(), false);
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
      const scroller = page.locator('#batting-table').locator('..');
      assert.equal(await scroller.evaluate(el => el.scrollWidth > el.clientWidth), true);
      if (output) await page.screenshot({ path: output + '/' + engine + '.png' });
      assert.deepEqual(await page.locator('#batting-table thead th').allTextContents(), ['Player', 'PA', 'H', 'AVG', 'OBP', 'SLG', 'OPS', 'BB', 'SO']);
      await page.locator('#stats-home').click();
      await page.locator('#stat-pitching').click();
      const pitching = page.locator('#pitching-table tbody tr');
      assert.deepEqual(await cells(pitching.first()), ['8', '2', '28', '16', '57.1%', '1', '1', '2', '0', '0.00', '1.80']);
      const relief = state.boxScore.home[1];
      relief.pitching = { ...state.boxScore.home[0].pitching, outsRecorded: 0, pitches: 1, strikes: 1 };
      state.home.pitcherID = relief.player.id; state.pitcher = relief.player; state.pitchCount = 1;
      state.boxScore.home[1].errors = 1; state.boxScore.away[3].batting.hits = 2; await update();
      assert.equal(await pitching.count(), 2);
      assert.equal((await cells(pitching.nth(1)))[2], '1');
      await page.locator('#stat-fielding').click();
      assert.equal(await page.locator('#fielding-table tbody tr').nth(1).locator('td').innerText(), '1');
      await page.locator('#stats-away').click(); await page.locator('#stat-batting').click();
      assert.equal((await cells(batting.nth(3)))[1], '2');
      state.boxScore.away[3].batting.hits = 1; state.boxScore.isComplete = false; await update();
      assert.equal((await cells(batting.nth(3)))[1], '1'); assert.match(await notice.innerText(), /待确认/);
      state.isFinal = true; state.endedAt = Date.now(); state.batterOrder = null; await update();
      assert.equal(await batting.count(), 9);
      await page.locator('#close-stats').click(); await page.locator('#open-lineups').click();
      assert.equal(await page.locator('#lineup-view').isVisible(), true);
      assert.deepEqual(errors, []); console.log(engine + ' passed');
    } finally {
      try { if (code) await publish('DELETE'); } finally { await browser.close(); }
    }
  }
} finally { if (local) await new Promise(resolve => local.server.close(resolve)); }
