// Use only a fresh build from the two local HEADs. No production paths, accounts or credentials.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const website = process.argv[2];
assert.ok(website, 'Pass the website repository root');
const script = fileURLToPath(new URL('./verify-service-bundle.py', import.meta.url));
const scratch = mkdtempSync(join(tmpdir(), 'bm-bundle-'));
const dir = join(scratch, 'candidate');
const endpoints = [];
const servers = [];
const hex = length => randomBytes(length).toString('hex');

async function start(app) {
  servers.push(app);
  app.server.listen(0, '127.0.0.1');
  await once(app.server, 'listening');
  return 'http://127.0.0.1:' + app.server.address().port;
}

try {
  const run = action => execFileSync('python3', [script, '--website', website, action, dir], {encoding:'utf8'});
  const plan = run('--prepare');
  assert.equal(run('--check'), plan);
  const manifest = JSON.parse(plan);
  const load = path => import(pathToFileURL(join(dir, path)));
  const {createLiveServer, BASE} = await load('live/server.mjs');
  const {createCollaborationServer} = await load('team/collaboration/server.mjs');
  const live = await start(createLiveServer());
  const team = await start(createCollaborationServer({ admin: {
    salt:hex(16), passwordHash:hex(64), legacyToken:hex(32), legacyBase:live, allowLocal:true
  }}));
  async function get(origin, path, file) {
    const response = await fetch(origin + path, {redirect:'error', signal:AbortSignal.timeout(5000)});
    assert.equal(response.status, 200, path);
    const bytes = Buffer.from(await response.arrayBuffer());
    if (file) assert.equal(createHash('sha256').update(bytes).digest('hex'), manifest.files[file], path);
    endpoints.push(path);
    if (!file) return JSON.parse(bytes);
  }
  assert.equal((await get(live, BASE + '/health')).ok, true);
  assert.equal((await get(team, '/api/v3/health')).status, 'ok');
  for (const name of ['', 'drill-buddy/']) {
    const config = await get(team, '/api/v3/app/' + name + 'launch-screen');
    assert.equal(config.revision, 0);
    assert.equal(config.backgroundImage, null);
  }
  for (const file of Object.keys(manifest.files)) {
    if (file.startsWith('live/public/')) {
      const name = file.slice('live/public/'.length);
      await get(live, BASE + '/' + (name === 'index.html' ? '' : name.replace(/\.html$/, '')), file);
    } else if (file.startsWith('team/website/public/watch/')) {
      await get(team, file.slice('team/website/public'.length).replace(/index\.html$/, ''), file);
    } else if (file.startsWith('team/collaboration/admin/public/')) {
      await get(team, '/admin/' + file.slice('team/collaboration/admin/public/'.length), file);
    }
  }
  assert.equal(run('--check'), plan);
  console.log(JSON.stringify({ ...manifest, endpoints }, null, 2));
} finally {
  for (const {server, store} of servers.reverse()) {
    if (server.listening) await new Promise(resolve => server.close(resolve));
    store?.close();
  }
  rmSync(scratch, {recursive:true, force:true});
}
