import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { connect } from 'node:net';
import Database from 'better-sqlite3';
import { openDatabase } from '../src/database.js';
import { createApp } from '../src/app.js';

const password = 'a long test password for sync';
const newPassword = 'a different strong test password';
async function fixture(t, options = {}) {
  const dir = await mkdtemp(join(tmpdir(), 'anx-secure-cloud-'));
  const path = join(dir, 'sync.sqlite');
  let database;
  let server;
  let origin;
  let time = Date.now();
  function open() {
    database = openDatabase(path, { maxPositionsPerAccount: 1000, maxPositionsPerBook: 100, ...options.database });
    server = createApp({ database, registrationEnabled: true, progressOnly: true, now: () => time, ...options.app });
  }
  async function start() {
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    origin = `http://127.0.0.1:${server.address().port}`;
  }
  open(); await start();
  t.after(async () => { await new Promise((resolve) => server.close(resolve)); database.close(); await rm(dir, { recursive: true }); });
  async function request(route, { method = 'GET', body, token } = {}) {
    const encoded = body === undefined ? undefined : JSON.stringify(body);
    const res = await fetch(origin + route, { method, headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) }, body: encoded });
    const text = await res.text();
    return { status: res.status, body: text ? JSON.parse(text) : null, requestBytes: Buffer.byteLength(encoded ?? ''), responseBytes: Buffer.byteLength(text) };
  }
  return {
    request, path, get origin() { return origin; }, get database() { return database; },
    register: (username = 'ReaderA') => request('/v1/account/register', { method: 'POST', body: { username, password } }),
    setTime: (value) => { time = value; }, advance: (value) => { time += value; },
    restart: async () => { await new Promise((resolve) => server.close(resolve)); database.close(); open(); await start(); },
  };
}
function progress(bookKey = 'book', deviceId = 'phone', updatedAt = 1, extra = {}) {
  return { schemaVersion: 1, bookKey, deviceId, locator: { type: 'cfi', value: 'epubcfi(/6/2!/4/2:0)' }, progress: .4, updatedAt, ...extra };
}
const progressPath = '/v1/books/book/devices/phone/progress';

test('cloud is progress-only and refuses packages, files and extra content fields', async (t) => {
  const f = await fixture(t);
  assert.equal((await f.request('/health')).body.syncScope, 'progress');
  const token = (await f.register()).body.accessToken;
  for (const route of ['/v1/books/book/packages', '/v1/books/book/packages/phone', '/v1/books/book/file']) {
    assert.equal((await f.request(route, { method: 'PUT', token, body: { book: 'not allowed' } })).status, 404);
  }
  for (const extra of [{ text: 'book text' }, { notes: [] }, { locator: { type: 'cfi', value: 'cfi', text: 'secret' } }]) {
    const result = await f.request(progressPath, { method: 'PUT', token, body: progress('book', 'phone', 1, extra) });
    assert.equal(result.status, 400);
    assert.equal(result.body.error.code, 'progress_only');
  }
  assert.equal((await f.request(progressPath, { method: 'PUT', token, body: progress() })).status, 200);
  assert.equal((await f.request('/v1/books/book/progress', { token })).body.positions[0].progress, .4);
});

test('registration recovery code is hashed, one-time, rotated and revokes every prior session', async (t) => {
  const f = await fixture(t);
  const created = (await f.register()).body;
  assert.match(created.recoveryCode, /^[A-Za-z0-9_-]{43}$/);
  const db = new Database(f.path, { readonly: true });
  const stored = db.prepare('SELECT recovery_hash FROM sync_accounts').get().recovery_hash;
  db.close();
  assert.notEqual(stored, created.recoveryCode);
  assert.equal(stored.length, 64);
  const second = await f.request('/v1/account/login', { method: 'POST', body: { username: 'readera', password } });
  const reset = await f.request('/v1/account/recover', { method: 'POST', body: { username: 'ReaderA', recoveryCode: created.recoveryCode, newPassword } });
  assert.equal(reset.status, 200);
  assert.notEqual(reset.body.recoveryCode, created.recoveryCode);
  for (const token of [created.accessToken, second.body.accessToken]) assert.equal((await f.request('/v1/spaces/current', { token })).status, 401);
  assert.equal((await f.request('/v1/account/recover', { method: 'POST', body: { username: 'ReaderA', recoveryCode: created.recoveryCode, newPassword } })).status, 401);
  assert.equal((await f.request('/v1/account/login', { method: 'POST', body: { username: 'ReaderA', password } })).status, 401);
  assert.equal((await f.request('/v1/account/login', { method: 'POST', body: { username: 'ReaderA', password: newPassword } })).status, 200);
  assert.equal((await f.request('/v1/spaces/current', { token: reset.body.accessToken })).status, 200);
});

test('password change requires current password, returns replacement session and logout-all revokes it', async (t) => {
  const f = await fixture(t);
  const created = (await f.register()).body;
  const wrong = await f.request('/v1/account/password', { method: 'POST', token: created.accessToken, body: { currentPassword: 'wrong', newPassword } });
  assert.equal(wrong.status, 401);
  const changed = await f.request('/v1/account/password', { method: 'POST', token: created.accessToken, body: { currentPassword: password, newPassword } });
  assert.equal(changed.status, 200);
  assert.equal((await f.request('/v1/spaces/current', { token: created.accessToken })).status, 401);
  assert.equal((await f.request('/v1/spaces/current', { token: changed.body.accessToken })).status, 200);
  assert.equal((await f.request('/v1/account/logout-all', { method: 'POST', token: changed.body.accessToken })).status, 204);
  assert.equal((await f.request('/v1/spaces/current', { token: changed.body.accessToken })).status, 401);
});

test('recovery-code rotation invalidates the old code without exposing stored secrets', async (t) => {
  const f = await fixture(t);
  const created = (await f.register()).body;
  const rotated = await f.request('/v1/account/recovery-code', { method: 'POST', token: created.accessToken, body: { currentPassword: password } });
  assert.equal(rotated.status, 200);
  assert.notEqual(rotated.body.recoveryCode, created.recoveryCode);
  assert.equal((await f.request('/v1/account/recover', { method: 'POST', body: { username: 'ReaderA', recoveryCode: created.recoveryCode, newPassword } })).status, 401);
  const recovered = await f.request('/v1/account/recover', { method: 'POST', body: { username: 'ReaderA', recoveryCode: rotated.body.recoveryCode, newPassword } });
  assert.equal(recovered.status, 200);
});

test('nonexistent accounts and wrong recovery codes have the same public failure', async (t) => {
  const f = await fixture(t);
  await f.register();
  const wrong = await f.request('/v1/account/recover', { method: 'POST', body: { username: 'ReaderA', recoveryCode: 'wrong', newPassword } });
  const missing = await f.request('/v1/account/recover', { method: 'POST', body: { username: 'NoSuchReader', recoveryCode: 'wrong', newPassword } });
  assert.equal(wrong.status, 401);
  assert.equal(missing.status, wrong.status);
  assert.deepEqual(missing.body, wrong.body);
});

test('persistent account throttling survives restart and expires after its window', async (t) => {
  const f = await fixture(t, { app: { authRateLimit: 100 } });
  await f.register();
  for (let n = 0; n < 9; n++) assert.equal((await f.request('/v1/account/login', { method: 'POST', body: { username: n % 2 ? 'readera' : 'ReaderA', password: 'wrong' } })).status, 401);
  await f.restart();
  assert.equal((await f.request('/v1/account/login', { method: 'POST', body: { username: 'ReaderA', password } })).status, 429);
  f.advance(15 * 60000 + 1);
  assert.equal((await f.request('/v1/account/login', { method: 'POST', body: { username: 'ReaderA', password } })).status, 200);
});

test('monthly transfer meters exact UTF-8 sync JSON bytes and persists independently per account', async (t) => {
  const f = await fixture(t);
  const a = (await f.register()).body.accessToken;
  const b = (await f.register('ReaderB')).body.accessToken;
  const put = await f.request(progressPath, { method: 'PUT', token: a, body: progress('book', 'phone', 1, { chapterTitle: '第一章' }) });
  assert.equal(put.status, 200);
  const get = await f.request('/v1/changes', { token: a });
  const expected = put.requestBytes + put.responseBytes + get.responseBytes;
  const before = (await f.request('/v1/account/usage', { token: a })).body;
  assert.equal(before.transferBytes, expected);
  assert.equal(before.transferLimitBytes, 100000000);
  assert.ok(before.storageBytes > 0 && before.storageBytes <= before.storageLimitBytes);
  assert.equal((await f.request('/v1/account/usage', { token: b })).body.transferBytes, 0);
  await f.restart();
  assert.equal((await f.request('/v1/account/usage', { token: a })).body.transferBytes, expected);
  const date = new Date();
  f.setTime(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 1));
  const nextMonth = (await f.request('/v1/account/usage', { token: a })).body;
  assert.equal(nextMonth.transferBytes, 0);
  assert.notEqual(nextMonth.period, before.period);
});

test('concurrent requests cannot overspend the monthly quota; logout/usage remain accessible', async (t) => {
  const f = await fixture(t, { database: { maxTransferBytes: 1600 } });
  const token = (await f.register()).body.accessToken;
  const writes = await Promise.all(Array.from({ length: 10 }, (_, n) => f.request(`/v1/books/book/devices/d${n}/progress`, { method: 'PUT', token, body: progress('book', `d${n}`, n + 1) })));
  assert.ok(writes.some((r) => r.status === 200));
  assert.ok(writes.some((r) => r.status === 429));
  let usage = (await f.request('/v1/account/usage', { token })).body;
  assert.ok(usage.transferBytes <= 1600);
  const account = f.database.findAccount('ReaderA');
  assert.ok(f.database.reserveTransfer(account.account_id, usage.period, 1600 - usage.transferBytes));
  const rejected = await f.request('/v1/changes', { token });
  assert.equal(rejected.status, 429);
  assert.equal(rejected.body.error.code, 'transfer_quota_exceeded');
  usage = (await f.request('/v1/account/usage', { token })).body;
  assert.equal(usage.transferBytes, 1600);
  assert.equal((await f.request('/v1/account/logout', { method: 'POST', token })).status, 204);
});

test('logical storage quota, position count and per-book limits reject without modifying saved progress', async (t) => {
  const f = await fixture(t, { database: { maxProgressBytes: 1000, maxPositionsPerAccount: 2, maxPositionsPerBook: 1 } });
  const token = (await f.register()).body.accessToken;
  assert.equal((await f.request(progressPath, { method: 'PUT', token, body: progress() })).status, 200);
  assert.equal((await f.request('/v1/books/book/devices/other/progress', { method: 'PUT', token, body: progress('book', 'other') })).status, 413);
  assert.equal((await f.request(progressPath, { method: 'PUT', token, body: progress('book', 'phone', 2, { locator: { type: 'cfi', value: 'x'.repeat(1024) } }) })).status, 413);
  assert.equal((await f.request('/v1/books/book/progress', { token })).body.positions[0].locator.value, progress().locator.value);
  const usage = (await f.request('/v1/account/usage', { token })).body;
  assert.ok(usage.storageBytes <= 1000);
});

test('credential versions reject stale concurrent password mutations and token creation', async (t) => {
  const f = await fixture(t);
  const created = (await f.register()).body;
  const original = f.database.findAccount('ReaderA');
  assert.equal(f.database.replacePassword(original.account_id, original.credential_version, original.password_hash), true);
  assert.equal(f.database.replacePassword(original.account_id, original.credential_version, 'stale'), false);
  assert.equal(f.database.createSession('stale-token-hash', Date.now() + 1000, Date.now(), original.account_id, original.credential_version), false);
  assert.equal((await f.request('/v1/spaces/current', { token: created.accessToken })).status, 401);
});

test('legacy cloud accounts gain recovery fields without deleting accounts, sessions or progress', async (t) => {
  const f = await fixture(t);
  const created = (await f.register()).body;
  await f.request(progressPath, { method: 'PUT', token: created.accessToken, body: progress() });
  await f.restart();
  assert.equal((await f.request('/v1/spaces/current', { token: created.accessToken })).status, 200);
  assert.equal((await f.request('/v1/books/book/progress', { token: created.accessToken })).body.positions.length, 1);
  assert.ok(f.database.findAccount('ReaderA').recovery_hash);
});

test('a stale device upload cannot resurrect a deleted position during tombstone retention', async (t) => {
  const f = await fixture(t);
  const token = (await f.register()).body.accessToken;
  await f.request(progressPath, { method: 'PUT', token, body: progress() });
  assert.equal((await f.request(progressPath, { method: 'DELETE', token })).body.accepted, true);
  const stale = await f.request(progressPath, { method: 'PUT', token, body: progress() });
  assert.equal(stale.body.accepted, false);
  assert.equal((await f.request('/v1/books/book/progress', { token })).body.positions.length, 0);
});

test('upgrading the old cloud account schema preserves its password and adds optional recovery safely', async (t) => {
  const dir = await mkdtemp(join(tmpdir(), 'anx-account-migrate-'));
  t.after(() => rm(dir, { recursive: true }));
  const path = join(dir, 'old.sqlite');
  const old = new Database(path);
  old.exec(`CREATE TABLE sync_accounts (
    account_id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE COLLATE NOCASE,
    password_hash TEXT NOT NULL, created_at INTEGER NOT NULL)`);
  old.prepare('INSERT INTO sync_accounts VALUES (?, ?, ?, ?)').run('existing-account', 'ExistingReader', 'existing-hash', Date.now());
  old.close();
  const upgraded = openDatabase(path);
  t.after(() => upgraded.close());
  const account = upgraded.findAccount('existingreader');
  assert.equal(account.password_hash, 'existing-hash');
  assert.equal(account.recovery_hash, null);
  assert.equal(account.credential_version, 0);
  assert.equal(upgraded.setRecoveryHash(account.account_id, 'recovery-hash', 0), true);
  assert.equal(upgraded.findAccount('existingreader').credential_version, 1);
});


test('oversized outstanding replies return server_busy without charging unsent payload and release their budget', async (t) => {
  const f = await fixture(t, { app: { maxPendingResponseBytes: 512 } });
  const token = (await f.register()).body.accessToken;
  const account = f.database.findAccount('ReaderA');
  const saved = progress('book', 'phone', 1, { locator: { type: 'cfi', value: 'x'.repeat(1024) }, chapterHref: null, chapterTitle: null });
  f.database.putPosition(saved, Date.now(), account.account_id);
  const rejected = await f.request('/v1/changes', { token });
  assert.equal(rejected.status, 503);
  assert.equal(rejected.body.error.code, 'server_busy');
  assert.equal((await f.request('/v1/account/usage', { token })).body.transferBytes, 0);
  assert.equal((await f.request('/health')).status, 200);
  assert.equal((await f.request('/v1/changes', { token })).status, 503);
  // Replies rejected for account quota also release the global reservation.
  const usage = f.database.usage(account.account_id, Date.now());
  f.database.reserveTransfer(account.account_id, usage.period, usage.transferLimitBytes);
  assert.equal((await f.request('/v1/books/empty/progress', { token })).status, 429);
  assert.equal((await f.request('/health')).status, 200);
});

test('pipelined pending responses share one bounded budget and release it after writing', async (t) => {
  const f = await fixture(t, { app: { maxPendingResponseBytes: 1600 } });
  const token = (await f.register()).body.accessToken;
  const account = f.database.findAccount('ReaderA');
  const saved = progress('book', 'phone', 1, { locator: { type: 'cfi', value: 'x'.repeat(1024) }, chapterHref: null, chapterTitle: null });
  f.database.putPosition(saved, Date.now(), account.account_id);
  const url = new URL(f.origin);
  const raw = await new Promise((resolve, reject) => {
    const socket = connect({ host: url.hostname, port: Number(url.port) });
    let data = '';
    socket.setEncoding('utf8');
    socket.setTimeout(3000, () => socket.destroy(new Error('Pipelined response timed out')));
    socket.on('error', reject);
    socket.on('data', (chunk) => { data += chunk; });
    socket.on('end', () => resolve(data));
    socket.on('connect', () => socket.write(
      `GET /v1/changes HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer ${token}\r\n\r\n` +
      `GET /v1/changes HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer ${token}\r\nConnection: close\r\n\r\n`));
  });
  assert.match(raw, /HTTP\/1.1 200 OK/);
  assert.match(raw, /HTTP\/1.1 503 Service Unavailable/);
  assert.match(raw, /server_busy/);
  assert.equal((await f.request('/v1/changes', { token })).status, 200);
});
