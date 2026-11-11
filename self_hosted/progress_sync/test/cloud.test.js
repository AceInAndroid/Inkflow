import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import Database from 'better-sqlite3';
import { openDatabase } from '../src/database.js';
import { createApp } from '../src/app.js';
import { hashPassword } from '../src/password.js';

const password = 'a long test password for sync';
async function fixture(t, options = {}) {
  const dir = await mkdtemp(join(tmpdir(), 'anx-cloud-'));
  const path = join(dir, 'sync.sqlite');
  const database = openDatabase(path, options.database);
  let time = Date.now();
  const server = createApp({ database, registrationEnabled: true, enableReadingPackages: true,
    now: () => time, ...options.app });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  t.after(async () => { await new Promise((resolve) => server.close(resolve)); database.close(); await rm(dir, { recursive: true }); });
  const origin = `http://127.0.0.1:${server.address().port}`;
  async function request(route, { method = 'GET', body, token, headers = {} } = {}) {
    const res = await fetch(origin + route, { method,
      headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}), ...headers },
      body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    return { status: res.status, body: text ? JSON.parse(text) : null };
  }
  const register = (username) => request('/v1/account/register', { method: 'POST', body: { username, password } });
  return { request, register, database, path, advance: (ms) => { time += ms; } };
}
function packageFor(bookKey = 'md5:book', deviceId = 'phone', generatedAt = 1) {
  return { type: 'anx-reading-agent-book-delta', schemaVersion: 1, bookKey, deviceId, generatedAt,
    rows: { tb_future_unknown_kind: [{ id: 'future', kind: 'unknown.v99', value: 'preserve verbatim' }] } };
}

test('registration, case-insensitive login, hashed secrets, logout and expiry', async (t) => {
  const f = await fixture(t);
  const created = await f.register('ReaderOne');
  assert.equal(created.status, 201);
  assert.ok(Date.parse(created.body.expiresAt));
  assert.equal((await f.register('readerone')).status, 409);
  const login = await f.request('/v1/account/login', { method: 'POST', body: { username: 'readerONE', password } });
  assert.equal(login.status, 200);
  assert.equal(login.body.username, 'ReaderOne');
  const inspect = new Database(f.path, { readonly: true });
  assert.notEqual(inspect.prepare('SELECT password_hash FROM sync_accounts').get().password_hash, password);
  assert.notEqual(inspect.prepare('SELECT token_hash FROM sync_sessions LIMIT 1').get().token_hash, created.body.accessToken);
  inspect.close();
  const token = login.body.accessToken;
  assert.equal((await f.request('/v1/spaces/current', { token })).status, 200);
  assert.equal((await f.request('/v1/account/logout', { method: 'POST', token })).status, 204);
  assert.equal((await f.request('/v1/spaces/current', { token })).status, 401);
  f.advance(31 * 86400000);
  assert.equal((await f.request('/v1/spaces/current', { token: created.body.accessToken })).status, 401);
});

test('packages and progress are isolated across accounts and retain unknown kinds', async (t) => {
  const f = await fixture(t);
  const a = (await f.register('ReaderA')).body.accessToken;
  const b = (await f.register('ReaderB')).body.accessToken;
  const path = '/v1/books/md5%3Abook/packages/phone';
  const payload = packageFor();
  assert.equal((await f.request(path, { method: 'PUT', token: a, body: payload })).status, 200);
  assert.equal((await f.request('/v1/books/md5%3Abook/packages', { token: b })).body.packages.length, 0);
  assert.deepEqual((await f.request('/v1/books/md5%3Abook/packages', { token: a })).body.packages, [payload]);
  const update = { schemaVersion: 1, bookKey: 'md5:book', deviceId: 'phone', locator: { type: 'cfi', value: 'abc' }, progress: 0.4, updatedAt: 10 };
  await f.request('/v1/books/md5%3Abook/devices/phone/progress', { method: 'PUT', token: a, body: update });
  assert.equal((await f.request('/v1/changes', { token: b })).body.changes.length, 0);
  assert.equal((await f.request('/v1/books/md5%3Abook/progress', { token: b })).body.positions.length, 0);
  const repeated = await f.request(path, { method: 'PUT', token: a, body: payload });
  assert.equal(repeated.body.accepted, false);
  assert.equal((await f.request(path, { method: 'PUT', token: a, body: packageFor('other-book') })).status, 400);
  assert.equal((await f.request(path, { method: 'PUT', body: payload })).status, 401);
});

test('signup validates passwords and username, rejects oversized packages and future timestamps', async (t) => {
  const f = await fixture(t);
  for (const body of [{ username: 'ok', password: 'short' }, { username: '../bad', password }, { username: 'ok', password: 'x'.repeat(129) }]) {
    assert.equal((await f.request('/v1/account/register', { method: 'POST', body })).status, 400);
  }
  const token = (await f.register('ReaderA')).body.accessToken;
  const path = '/v1/books/md5%3Abook/packages/phone';
  const payload = packageFor();
  payload.rows.data = [{ text: 'x'.repeat(2 * 1024 * 1024) }];
  assert.equal((await f.request(path, { method: 'PUT', token, body: payload })).status, 413);
  assert.equal((await f.request(path, { method: 'PUT', token, body: packageFor('md5:book', 'phone', Date.now() + 86400000) })).status, 400);
});

test('authentication is rate limited without trusting spoofed forwarded IPs', async (t) => {
  const f = await fixture(t, { app: { authRateLimit: 1 } });
  assert.equal((await f.request('/v1/account/register', { method: 'POST', body: { username: 'ReaderA', password },
    headers: { 'x-forwarded-for': '192.0.2.1' } })).status, 201);
  assert.equal((await f.request('/v1/account/register', { method: 'POST', body: { username: 'ReaderB', password },
    headers: { 'x-forwarded-for': '192.0.2.2' } })).status, 429);
  f.advance(60001);
  assert.equal((await f.register('ReaderB')).status, 201);
});

test('registration and packages remain opt-in for legacy progress deployments', async (t) => {
  const f = await fixture(t, { app: { registrationEnabled: false, enableReadingPackages: false, username: 'legacy', passwordHash: 'unused' } });
  assert.equal((await f.register('ReaderA')).status, 403);
});

test('legacy configured usernames retain their original login semantics', async (t) => {
  const username = ' 阅读用户 ';
  const f = await fixture(t, { app: { registrationEnabled: false, enableReadingPackages: false,
    username, passwordHash: await hashPassword(password) } });
  const login = await f.request('/v1/auth/login', { method: 'POST', body: { username, password } });
  assert.equal(login.status, 200);
  assert.equal((await f.request('/v1/spaces/current', { token: login.body.accessToken })).status, 200);
});

test('accounts and packages survive reopening without sharing change cursors', async (t) => {
  const dir = await mkdtemp(join(tmpdir(), 'anx-cloud-persist-'));
  t.after(() => rm(dir, { recursive: true }));
  const path = join(dir, 'sync.sqlite');
  let db = openDatabase(path);
  db.createAccount('account-a', 'ReaderA', 'hash', Date.now());
  db.putPackage('account-a', packageFor(), Date.now());
  db.putPosition({ bookKey: 'book', deviceId: 'phone', locator: { type: 'cfi', value: 'cfi' },
    progress: .2, chapterHref: null, chapterTitle: null, updatedAt: 1 }, Date.now(), 'account-a');
  db.close();
  db = openDatabase(path);
  assert.equal(db.findAccount('readera').account_id, 'account-a');
  assert.deepEqual(db.listPackages('md5:book', 'account-a'), [packageFor()]);
  assert.deepEqual(db.getChanges(0, 'account-b'), { nextCursor: '0', changes: [] });
  assert.equal(db.getChanges(null, 'account-a').changes.length, 1);
  db.close();
});

test('account and package quotas stop unbounded writes', async (t) => {
  const f = await fixture(t, { database: { maxAccounts: 1, maxAccountBytes: 200 } });
  const token = (await f.register('ReaderA')).body.accessToken;
  assert.equal((await f.register('ReaderB')).status, 503);
  const result = await f.request('/v1/books/md5%3Abook/packages/phone', { method: 'PUT', token, body: packageFor() });
  assert.equal(result.status, 413);
  assert.equal(result.body.error.code, 'quota_exceeded');
});

test('legacy session migration preserves default-account progress', async (t) => {
  const dir = await mkdtemp(join(tmpdir(), 'anx-legacy-'));
  t.after(() => rm(dir, { recursive: true }));
  const path = join(dir, 'old.sqlite');
  const old = new Database(path);
  old.exec('CREATE TABLE sync_sessions (token_hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL, created_at INTEGER NOT NULL)');
  old.prepare('INSERT INTO sync_sessions VALUES (?, ?, ?)').run('legacy-hash', Date.now() + 86400000, Date.now());
  old.close();
  const db = openDatabase(path);
  assert.equal(db.sessionAccount('legacy-hash', Date.now()), 'default');
  db.putPosition({ bookKey: 'old-book', deviceId: 'old-device', locator: { type: 'cfi', value: 'old-cfi' }, progress: 0.2,
    chapterHref: null, chapterTitle: null, updatedAt: 1 }, Date.now());
  db.close();
  const reopened = openDatabase(path);
  assert.equal(reopened.listBook('old-book')[0].progress, 0.2);
  assert.deepEqual(reopened.listBook('old-book', 'new-account'), []);
  reopened.close();
});
