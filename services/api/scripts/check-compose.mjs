import { spawnSync } from 'node:child_process';
import { randomBytes, randomUUID } from 'node:crypto';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { verifyDockerBackup } from './check-docker.mjs';

const cwd = fileURLToPath(new URL('..', import.meta.url));
const project = `simlink-check-${randomUUID()}`;
const image = process.env.SIMLINK_TEST_IMAGE || `simlink-api-check:${project}`;
const port = process.env.SIMLINK_TEST_PORT ?? '18788';
const origin = `http://localhost:${port}`;
const env = { ...process.env, PUBLIC_ORIGIN: origin, ALLOW_INSECURE_LOCAL: '1', ALLOW_INSECURE_HTTP: '0', SIMLINK_BIND: '127.0.0.1', SIMLINK_PORT: port, SIMLINK_BUILD_IMAGE: image };
function compose(args, input) {
  const result = spawnSync('docker', ['compose', '--env-file', '/dev/null', '-p', project, '-f', 'compose.yaml', ...args], { cwd, env, input, encoding: 'utf8', timeout: 300000 });
  if (result.status !== 0) throw new Error(`Compose ${args[0]} failed: ${result.stderr ?? result.error}`);
  return result;
}
let headers;
async function request(path, method = 'GET', body, requestHeaders = headers) {
  const response = await fetch(`${origin}${path}`, { method, headers: { connection: 'close', ...requestHeaders, ...(body ? { 'content-type': 'application/json' } : {}) }, body: body ? JSON.stringify(body) : undefined });
  assert.equal(response.status, 200, `${method} ${path}`);
  return { response, body: await response.json() };
}
try {
  compose(process.env.SIMLINK_TEST_IMAGE
    ? ['up', '-d', '--no-build', '--pull', 'never', '--wait']
    : ['up', '-d', '--build', '--wait']);
  const page = await fetch(`${origin}/`, { headers: { connection: 'close' } });
  assert.equal(page.status, 200);
  assert.match(page.headers.get('content-type'), /text\/html/);
  const html = await page.text();
  const assets = [...html.matchAll(/(?:src|href)="(\/assets\/[^"]+)"/g)].map(match => match[1]);
  assert.ok(assets.length >= 2, 'bundled JS and CSS');
  for (const asset of assets) assert.equal((await fetch(`${origin}${asset}`, { headers: { connection: 'close' } })).status, 200);
  assert.equal((await fetch(`${origin}/api/v1/messages`, { headers: { connection: 'close' } })).status, 401);
  const password = randomBytes(24).toString('base64url');
  compose(['exec', '-T', 'api', 'node', 'src/admin.mjs'], password);
  const login = await request('/api/v1/auth/login', 'POST', { password }, { origin });
  headers = { origin, cookie: login.response.headers.get('set-cookie').split(';')[0], 'x-csrf-token': login.body.csrfToken };
  const invitation = (await request('/api/v1/pairings', 'POST')).body;
  const device = (await request('/api/v1/device/pair', 'POST', { pairingToken: invitation.pairingToken, name: 'Compose smoke test', apiVersion: 1 }, {})).body;
  const event = { eventId: 'compose-fictional-1', sender: 'Example', body: 'Fictional compose test', subscriptionId: null, receivedAt: Date.now() };
  const deviceHeaders = { authorization: `Bearer ${device.deviceToken}` };
  const installationId = '00000000-0000-4000-8000-000000000011';
  const identity = (await request('/api/v1/device/identity', 'POST', { installationId, deviceId: device.deviceId }, deviceHeaders)).body;
  await request('/api/v1/device/heartbeat', 'POST', {}, deviceHeaders);
  assert.equal((await request('/api/v1/devices')).body.devices[0].presence, 'online');
  const mapping = { key: '00000000-0000-4000-8000-000000000001', subscriptionId: 1, slotIndex: 0, carrier: 'Test' };
  await request('/api/v1/device/sims', 'POST', { status: 'available', sims: [mapping] }, deviceHeaders);
  const sim = (await request('/api/v1/sims')).body.sims[0];
  await request(`/api/v1/sims/${sim.id}`, 'PATCH', { name: 'Backup', phoneNumber: '+12025550100' });
  await request('/api/v1/device/messages', 'POST', event, deviceHeaders);
  await request('/api/v1/device/send-capability', 'POST', { enabled: true }, deviceHeaders);
  const sendRequest = { requestId: randomUUID(), simId: sim.id, recipient: '+15555550123', body: 'Fictional remote command', waitOffline: false };
  const command = (await request('/api/v1/commands', 'POST', sendRequest)).body;
  const claimRequestId = randomUUID();
  assert.equal((await request('/api/v1/device/commands/claim', 'POST', { requestId: claimRequestId }, deviceHeaders)).body.command.id, command.id);
  compose(['up', '-d', '--force-recreate', '--no-build', '--pull', 'never', '--wait']);
  assert.equal((await request('/api/v1/commands', 'POST', sendRequest)).body.id, command.id);
  assert.equal((await request('/api/v1/device/commands/claim', 'POST', { requestId: randomUUID() }, deviceHeaders)).body.command, null);
  await request(`/api/v1/device/commands/${command.id}/result`, 'POST', { claimRequestId, rejection: null, parts: [-1], interrupted: false }, deviceHeaders);
  assert.equal((await request(`/api/v1/commands/request/${sendRequest.requestId}`)).body.state, 'sent');
  await request('/api/v1/auth/session');
  assert.equal((await request('/.well-known/sim-gateway')).body.serverId, identity.serverId);
  assert.equal((await request('/api/v1/device/identity', 'POST', { installationId, deviceId: device.deviceId, serverId: identity.serverId }, deviceHeaders)).body.deviceId, device.deviceId);
  assert.equal((await request('/api/v1/sims')).body.sims[0].phoneNumber, '+12025550100');
  const replay = await request('/api/v1/device/messages', 'POST', event, deviceHeaders);
  assert.equal(replay.body.duplicate, true);
  assert.equal((await request('/api/v1/messages')).body.messages.length, 1);
  assert.equal((await request('/api/v1/devices')).body.devices[0].presence, 'online');
  await verifyDockerBackup({ project, image, serverId: identity.serverId });
  await request('/api/v1/device/unpair', 'POST', {}, deviceHeaders);
  assert.deepEqual((await request('/api/v1/devices')).body.devices, []);
  assert.equal((await request('/api/v1/messages')).body.messages.length, 1);
  assert.equal((await fetch(`${origin}/api/v1/device/heartbeat`, { method: 'POST', headers: { ...deviceHeaders, 'content-type':'application/json', connection:'close' }, body:'{}' })).status,401);
  console.info('Compose passed: command persistence, no re-claim, idempotency, mock sent report; heartbeat, unpair removes credentials but retains SMS; bundled UI/assets, private API, initialize, authenticate, pair, ingest, recreate, persist session, deduplicate.');
} finally {
  // This unique project contains only test-created credentials and fictional messages.
  compose(['down', '-v']);
  if (!process.env.SIMLINK_TEST_IMAGE) spawnSync('docker', ['image', 'rm', image]);
}
