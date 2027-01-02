// Called only by the synthetic Compose test. Never use a developer's .env or volume.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

export async function verifyDockerBackup({ project, image, serverId }) {
  assert.match(project, /^simlink-check-[0-9a-f-]{36}$/);
  const restored = project + '-restore';
  const cwd = mkdtempSync(join(tmpdir(), 'simlink-compose-'));
  const env = { ...process.env, COMPOSE_PROJECT_NAME: restored, SIMLINK_PORT: '0', SIMLINK_PULL_POLICY: 'never' };
  for (const key of ['PUBLIC_ORIGIN', 'SIMLINK_IMAGE', 'COMPOSE_FILE', 'COMPOSE_ENV_FILES', 'COMPOSE_DISABLE_ENV_FILE']) delete env[key];
  function command(args, expectedError, target = restored) {
    const result = spawnSync(args[0], args.slice(1), {
      cwd, env: { ...env, COMPOSE_PROJECT_NAME: target }, encoding: 'utf8', timeout: 120000,
    });
    assert.ifError(result.error);
    if (expectedError) {
      assert.notEqual(result.status, 0);
      assert.match(result.stderr, expectedError);
    } else {
      assert.equal(result.status, 0, result.stderr);
    }
    return result.stdout.trim();
  }
  const docker = (...args) => command(['docker', 'compose', '-f', 'compose.prebuilt.yaml', ...args]);
  const cli = (args, error, target) => command(['bash', 'scripts/docker.sh', '--prebuilt', ...args], error, target);
  mkdirSync(join(cwd, 'scripts'));
  for (const file of ['compose.prebuilt.yaml', 'scripts/docker.sh', 'scripts/docker-database.mjs']) {
    copyFileSync(new URL('../' + file, import.meta.url), join(cwd, file));
  }
  try {
    cli(['init', 'https://simlink.example.test', image]);
    cli(['init', 'https://other.example.test', image], /Existing .env/);
    assert.equal(statSync(join(cwd, '.env')).mode & 0o777, 0o600);
    assert.match(readFileSync(join(cwd, '.env'), 'utf8'), /^PUBLIC_ORIGIN=https:\/\/simlink\.example\.test\n/);
    const backup = cli(['backup'], undefined, project);
    const file = join(backup, 'simlink.sqlite');
    assert.equal(statSync(backup).mode & 0o777, 0o700);
    assert.equal(statSync(file).mode & 0o777, 0o600);
    const bad = join(cwd, 'bad');
    mkdirSync(bad);
    writeFileSync(join(bad, 'simlink.sqlite'), 'not a database');
    const checksum = join(bad, 'SHA256SUMS');
    copyFileSync(join(backup, 'SHA256SUMS'), checksum);
    cli(['restore', bad], /checksum mismatch/);
    writeFileSync(checksum, createHash('sha256').update('not a database').digest('hex') + '  simlink.sqlite\n');
    cli(['restore', bad], /not a database|consistency check failed|Incompatible database version/);
    cli(['restore', backup]);
    cli(['restore', backup], /non-empty/);
    cli(['up']);
    cli(['restore', backup], /API is running/);
    const address = docker('port', 'api', '8787');
    assert.match(address, /^127\.0\.0\.1:\d+$/);
    const identity = await fetch('http://' + address + '/.well-known/sim-gateway');
    assert.equal((await identity.json()).serverId, serverId);
    docker('exec', '-T', 'api', 'node', '-e', [
      "const db = require('better-sqlite3')(process.env.DATABASE_PATH, {readonly:true});",
      "for (const table of ['admin', 'sessions', 'devices', 'messages', 'commands'])",
      "if (db.prepare('SELECT COUNT(*) n FROM '+table).get().n !== 1) throw Error(table);",
      "if (db.prepare('SELECT state FROM commands').get().state !== 'sent') throw Error('state');",
    ].join('\n'));
    console.info('Compose passed: online snapshot, corrupt input rejection, empty-volume restore, overwrite protection, prebuilt startup and restored identity.');
  } finally {
    try {
      if (statSync(join(cwd, '.env'), { throwIfNoEntry: false })) docker('down', '-v');
    } finally {
      rmSync(cwd, { recursive: true, force: true });
    }
  }
}
