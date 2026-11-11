import { createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import { createServer } from 'node:http';
import { hashPassword, verifyPassword } from './password.js';

const BODY_LIMIT = 64 * 1024;
const AUTH_BODY_LIMIT = 4096;
const PROTOCOL_VERSION = 1;
const MUTATION_REPLY_RESERVE = 512;
const EMERGENCY_RESPONSE_BYTES = 64 * 1024;

export function createApp({ database, username, passwordHash, registrationEnabled = false,
  enableReadingPackages = false, progressOnly = false, trustProxy = false, authRateLimit = 12,
  sessionTtlDays = 30, now = Date.now, version = 'development', maxPendingResponseBytes = 64 * 1024 * 1024 }) {
  if (!registrationEnabled && (!username || !passwordHash)) throw new Error('SYNC_USERNAME and SYNC_PASSWORD_HASH are required');
  if (progressOnly && enableReadingPackages) throw new Error('Progress-only mode cannot enable reading packages');
  if (!Number.isSafeInteger(maxPendingResponseBytes) || maxPendingResponseBytes < 1) throw new Error('Invalid pending response limit');
  let pendingResponseBytes = 0;
  let pendingEmergencyBytes = 0;
  const attempts = new Map();
  const requests = new Map();
  let activeAuth = 0;
  let globalAttempts = { start: 0, count: 0 };
  const dummyHash = hashPassword(randomBytes(32).toString('hex'));
  function addressFor(request) {
    return trustProxy ? String(request.headers['x-forwarded-for'] ?? request.socket.remoteAddress).split(',')[0].trim() : request.socket.remoteAddress;
  }
  function allowAuth(request) {
    const current = now();
    for (const [key, value] of attempts) if (current - value.start >= 60_000) attempts.delete(key);
    if (current - globalAttempts.start >= 60_000) globalAttempts = { start: current, count: 0 };
    const address = addressFor(request);
    const bucket = attempts.get(address) ?? { start: current, count: 0 };
    if (attempts.size >= 10000 || bucket.count >= authRateLimit || globalAttempts.count >= 120 || activeAuth >= 2) return false;
    attempts.set(address, { start: bucket.start, count: bucket.count + 1 });
    globalAttempts.count++;
    return true;
  }
  function accountAuth(name) {
    if (!database.allowAccountAuth(tokenHash(name.toLowerCase()), now())) throw new ApiError(429, 'rate_limited', 'Please try again later');
  }
  function session(account, recoveryCode) {
    const token = randomBytes(32).toString('base64url');
    const current = now();
    const expiresAt = current + sessionTtlDays * 86400000;
    if (!database.createSession(tokenHash(token), expiresAt, current, account.account_id, account.credential_version)) {
      throw new ApiError(409, 'credentials_changed', 'Credentials changed; sign in again');
    }
    return { username: account.username, accessToken: token, expiresAt: new Date(expiresAt).toISOString(), ...(recoveryCode ? { recoveryCode } : {}) };
  }
  async function passwordMatches(password, encoded) {
    return typeof password === 'string' && password.length <= 128 && await verifyPassword(password, encoded);
  }
  const server = createServer({ maxHeaderSize: 16 * 1024 }, async (request, response) => {
    setCommonHeaders(response);
    response.reserveJsonBytes = (bytes) => {
      const emergency = response.emergencyReply === true;
      if (emergency ? pendingEmergencyBytes + bytes > EMERGENCY_RESPONSE_BYTES : pendingResponseBytes + bytes > maxPendingResponseBytes) {
        if (emergency) return null;
        throw new ApiError(503, 'server_busy', 'Server is busy; retry later');
      }
      if (emergency) pendingEmergencyBytes += bytes;
      else pendingResponseBytes += bytes;
      let released = false;
      const release = () => {
        if (released) return;
        released = true;
        if (emergency) pendingEmergencyBytes -= bytes;
        else pendingResponseBytes -= bytes;
        response.removeListener('finish', release);
        response.removeListener('close', release);
      };
      response.once('finish', release);
      response.once('close', release);
      return release;
    };
    try {
      const url = new URL(request.url, 'http://localhost');
      if (request.method === 'GET' && url.pathname === '/health') {
        return json(response, 200, { ok: true,
          service: registrationEnabled ? 'anx-reading-cloud' : 'anx-progress-sync',
          version, protocolVersion: PROTOCOL_VERSION, syncScope: progressOnly ? 'progress' : (enableReadingPackages ? 'materials' : 'progress'),
        });
      }
      const currentTime = now();
      for (const [key, value] of requests) if (currentTime - value.start >= 60_000) requests.delete(key);
      const address = addressFor(request);
      const bucket = requests.get(address) ?? { start: currentTime, count: 0 };
      if (requests.size >= 10000 || bucket.count >= 600) throw new ApiError(429, 'rate_limited', 'Please try again later');
      requests.set(address, { start: bucket.start, count: bucket.count + 1 });
      const isRegister = ['/v1/account/register', '/v1/auth/register'].includes(url.pathname);
      const isLogin = ['/v1/account/login', '/v1/auth/login'].includes(url.pathname);
      const isRecovery = url.pathname === '/v1/account/recover';
      if (request.method === 'POST' && (isRegister || isLogin || isRecovery)) {
        if (!allowAuth(request)) throw new ApiError(429, 'rate_limited', 'Please try again later');
        activeAuth++;
        try {
          const body = await readJson(request, AUTH_BODY_LIMIT);
          const rawName = typeof body?.username === 'string' ? body.username : '';
          const name = rawName.trim();
          const password = body?.password;
          const legacy = isLogin && username && safeStringEqual(rawName, username);
          if ((!legacy && !/^[A-Za-z0-9][A-Za-z0-9._-]{1,47}$/.test(name)) ||
              (!isRecovery && (typeof password !== 'string' || (!legacy && password.length > 128)))) {
            throw invalid('invalid_credentials', 'Check username and password');
          }
          accountAuth(legacy ? rawName : name);
          if (isRecovery) {
            validateNewPassword(body.newPassword);
            const account = database.findAccount(name);
            const recovery = typeof body.recoveryCode === 'string' && body.recoveryCode.length <= 128 ? body.recoveryCode : '';
            // Identical public response and digest work for missing accounts/codes.
            const matches = safeStringEqual(recoveryDigest(recovery), account?.recovery_hash ?? tokenHash('no-recovery-code'));
            if (!account || !matches) throw new ApiError(401, 'invalid_credentials', 'Invalid username or recovery code');
            const encoded = await hashPassword(body.newPassword);
            const replacement = newRecoveryCode();
            if (!database.replacePassword(account.account_id, account.credential_version, encoded, recoveryDigest(replacement))) {
              throw new ApiError(401, 'invalid_credentials', 'Invalid username or recovery code');
            }
            return json(response, 200, session(database.accountById(account.account_id), replacement));
          }
          if (isRegister) {
            if (!registrationEnabled) throw new ApiError(403, 'registration_disabled', 'Registration is disabled');
            validateNewPassword(password);
            if ((username && name.toLowerCase() === username.toLowerCase()) || database.findAccount(name)) {
              throw new ApiError(409, 'account_unavailable', 'Username is unavailable');
            }
            const encoded = await hashPassword(password);
            const accountId = randomBytes(24).toString('base64url');
            try {
              if (!database.createAccount(accountId, name, encoded, now())) throw new ApiError(503, 'registration_full', 'Registration is currently unavailable');
            } catch (caught) {
              if (caught.code?.startsWith('SQLITE_CONSTRAINT')) throw new ApiError(409, 'account_unavailable', 'Username is unavailable');
              throw caught;
            }
            const recoveryCode = newRecoveryCode();
            database.setRecoveryHash(accountId, recoveryDigest(recoveryCode), 0);
            return json(response, 201, session(database.accountById(accountId), recoveryCode));
          }
          const account = database.findAccount(name);
          const encoded = account?.password_hash ?? (legacy ? passwordHash : await dummyHash);
          const matches = await verifyPassword(password, encoded);
          if (!matches || (!account && !legacy)) throw new ApiError(401, 'invalid_credentials', 'Invalid username or password');
          return json(response, 200, session(account ?? { account_id: 'default', username }));
        } finally { activeAuth--; }
      }

      const auth = authenticate(request, database, now());
      if (!auth) throw new ApiError(401, 'unauthorized', 'A valid bearer token is required');
      const accountId = auth.accountId;
      if (request.method === 'POST' && ['/v1/auth/logout', '/v1/account/logout'].includes(url.pathname)) {
        database.deleteSession(auth.hash);
        response.writeHead(204);
        return response.end();
      }
      if (request.method === 'POST' && url.pathname === '/v1/account/logout-all') {
        database.revokeAllSessions(accountId);
        response.writeHead(204);
        return response.end();
      }
      if (request.method === 'GET' && url.pathname === '/v1/account/usage') return json(response, 200, database.usage(accountId, now()));
      if (request.method === 'POST' && ['/v1/account/password', '/v1/account/recovery-code'].includes(url.pathname)) {
        if (!allowAuth(request)) throw new ApiError(429, 'rate_limited', 'Please try again later');
        activeAuth++;
        try {
          const body = await readJson(request, AUTH_BODY_LIMIT);
          const account = database.accountById(accountId);
          accountAuth(account?.username ?? 'default');
          if (!account || !await passwordMatches(body.currentPassword, account.password_hash)) throw new ApiError(401, 'invalid_credentials', 'Invalid password');
          // A reset/revocation during the asynchronous hash check cannot authorize a mutation.
          if (!database.sessionAccount(auth.hash, now())) throw new ApiError(401, 'unauthorized', 'Session revoked');
          if (url.pathname === '/v1/account/recovery-code') {
            const recoveryCode = newRecoveryCode();
            if (!database.setRecoveryHash(accountId, recoveryDigest(recoveryCode), account.credential_version)) throw new ApiError(409, 'credentials_changed', 'Credentials changed; retry');
            return json(response, 200, { recoveryCode });
          }
          validateNewPassword(body.newPassword);
          const encoded = await hashPassword(body.newPassword);
          if (!database.sessionAccount(auth.hash, now()) || !database.replacePassword(accountId, account.credential_version, encoded)) {
            throw new ApiError(409, 'credentials_changed', 'Credentials changed; sign in again');
          }
          return json(response, 200, session(database.accountById(accountId)));
        } finally { activeAuth--; }
      }
      if (request.method === 'GET' && url.pathname === '/v1/spaces/current') return json(response, 200, { ok: true });

      // Security controls remain available after sync quota exhaustion. Their
      // 4KiB bodies, IP/global/account rates are independent from sync payloads.
      if (progressOnly) {
        const period = new Date(now()).toISOString().slice(0, 7);
        const contentLength = request.headers['content-length'];
        if (contentLength !== undefined && !/^\d+$/.test(contentLength)) throw invalid('invalid_length', 'Invalid Content-Length');
        if (!['PUT', 'POST', 'PATCH'].includes(request.method) && (Number(contentLength ?? 0) > 0 || request.headers['transfer-encoding'])) throw invalid('unexpected_body', 'This route does not accept a request body');
        const incoming = ['PUT', 'POST', 'PATCH'].includes(request.method)
          ? (contentLength === undefined ? BODY_LIMIT : Number(contentLength)) : 0;
        if (!Number.isSafeInteger(incoming) || incoming > BODY_LIMIT) throw new ApiError(413, 'body_too_large', 'Request body exceeds the route limit');
        const reserved = incoming + (request.method === 'GET' ? 0 : MUTATION_REPLY_RESERVE);
        if (!database.reserveTransfer(accountId, period, reserved)) throw new ApiError(429, 'transfer_quota_exceeded', 'Monthly progress transfer quota exceeded');
        const meter = { database, accountId, period, reserved, used: 0, incoming };
        request.syncMeter = meter;
        response.syncMeter = meter;
      }
      const packageMatch = enableReadingPackages && url.pathname.match(/^\/v1\/books\/([^/]+)\/packages(?:\/([^/]+))?$/);
      if (packageMatch) {
        const bookKey = decodePathPart(packageMatch[1]);
        const deviceId = packageMatch[2] ? decodePathPart(packageMatch[2]) : null;
        if (!validString(bookKey, 1, 256) || (packageMatch[2] && !validString(deviceId, 1, 128))) throw invalid('invalid_path', 'Invalid book or device');
        if (request.method === 'GET' && !packageMatch[2]) return json(response, 200, { packages: database.listPackages(bookKey, accountId) });
        if (request.method === 'PUT' && deviceId) {
          const body = await readJson(request, 2 * 1024 * 1024);
          if (!validPackage(body, bookKey, deviceId, now())) throw invalid('invalid_package', 'Invalid reading package');
          const result = database.putPackage(accountId, body, now());
          if (result.quotaExceeded) throw new ApiError(413, 'quota_exceeded', 'Sync storage quota exceeded');
          return json(response, 200, result);
        }
      }
      if (request.method === 'GET' && url.pathname === '/v1/changes') {
        const cursor = parseCursor(url.searchParams.get('cursor'));
        if (cursor === undefined) throw invalid('invalid_cursor', 'cursor must be a non-negative integer');
        const result = database.getChanges(cursor, accountId);
        if (result.expired) return json(response, 409, { error: { code: 'cursor_expired', message: 'The cursor is outside the retention window' }, minimumCursor: result.minimumCursor });
        return json(response, 200, result);
      }
      const match = url.pathname.match(/^\/v1\/books\/([^/]+)\/devices\/([^/]+)\/progress$/);
      if (match) {
        const bookKey = decodePathPart(match[1]);
        const deviceId = decodePathPart(match[2]);
        if (!validString(bookKey, 1, 256) || !validString(deviceId, 1, 128)) throw invalid('invalid_path', 'Invalid book or device');
        if (request.method === 'PUT') {
          const body = await readJson(request);
          const position = validatePosition(body, bookKey, deviceId, progressOnly, now());
          const result = database.putPosition(position, now(), accountId);
          if (result.quotaExceeded) throw new ApiError(413, 'quota_exceeded', 'Sync storage quota exceeded');
          return json(response, 200, { ...result, serverTime: now() });
        }
        if (request.method === 'DELETE') return json(response, 200, { ...database.removePosition(bookKey, deviceId, now(), accountId), serverTime: now() });
      }
      const bookMatch = url.pathname.match(/^\/v1\/books\/([^/]+)\/progress$/);
      if (request.method === 'GET' && bookMatch) {
        const bookKey = decodePathPart(bookMatch[1]);
        if (!validString(bookKey, 1, 256)) throw invalid('invalid_book_key', 'bookKey is invalid');
        const positions = database.listBook(bookKey, accountId);
        return json(response, 200, { bookKey, positions, farthestProgress: positions.reduce((max, item) => Math.max(max, item.progress), 0) });
      }
      throw new ApiError(404, 'not_found', 'Route not found');
    } catch (caught) {
      response.emergencyReply = true;
      if (caught instanceof ApiError) {
        if (caught.status === 429 || caught.status === 503) response.setHeader('Retry-After', caught.code === 'transfer_quota_exceeded' ? '3600' : '60');
        // Quota refusal/error traffic is not synchronized user payload. Never
        // recursively try to bill an exhausted budget for its own refusal.
        if (response.syncMeter) response.syncMeter.exemptReply = true;
        return error(response, caught.status, caught.code, caught.message);
      }
      console.error('Request failed', caught?.code ?? 'internal_error');
      if (response.syncMeter) response.syncMeter.exemptReply = true;
      return error(response, 500, 'internal_error', 'Internal server error');
    } finally {
      const meter = response.syncMeter;
      if (meter) meter.database.releaseTransfer(meter.accountId, meter.period, meter.reserved - meter.used);
    }
  });
  server.requestTimeout = 20_000;
  server.headersTimeout = 15_000;
  server.maxRequestsPerSocket = 100;
  return server;
}
function newRecoveryCode() { return randomBytes(32).toString('base64url'); }
function recoveryDigest(code) { return tokenHash(`anx-account-recovery-v1:${code}`); }
function validateNewPassword(password) {
  if (typeof password !== 'string' || password.length < 12 || password.length > 128) throw invalid('invalid_password', 'Password must contain 12 to 128 characters');
}

function validPackage(body, bookKey, deviceId, now) {
  return body?.type === 'anx-reading-agent-book-delta' && body.schemaVersion === 1 &&
    body.bookKey === bookKey && body.deviceId === deviceId &&
    Number.isSafeInteger(body.generatedAt) && body.generatedAt >= 0 && body.generatedAt <= now + 300_000 &&
    body.rows && typeof body.rows === 'object' && !Array.isArray(body.rows) &&
    Object.keys(body.rows).length <= 200 && Object.values(body.rows).every((rows) =>
      Array.isArray(rows) && rows.every((row) => row && typeof row === 'object' && !Array.isArray(row)));
}

function validatePosition(body, pathBookKey, pathDeviceId, strict = false, currentTime = Date.now()) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) throw invalid('invalid_body', 'Body must be a JSON object');
  if (strict && (Object.keys(body).some((key) => !['schemaVersion', 'bookKey', 'deviceId', 'locator', 'progress', 'chapterHref', 'chapterTitle', 'updatedAt'].includes(key)) ||
      (body.locator && Object.keys(body.locator).some((key) => !['type', 'value'].includes(key))))) throw invalid('progress_only', 'Only reading progress fields are accepted');
  if (body.schemaVersion !== PROTOCOL_VERSION) throw invalid('unsupported_schema', 'Only schemaVersion 1 is supported');
  if (body.bookKey !== pathBookKey || body.deviceId !== pathDeviceId) throw invalid('path_mismatch', 'bookKey and deviceId must match the URL');
  if (!validString(body.bookKey, 1, 256)) throw invalid('invalid_book_key', 'bookKey is invalid');
  if (!validString(body.deviceId, 1, 128)) throw invalid('invalid_device_id', 'deviceId is invalid');
  if (!body.locator || typeof body.locator !== 'object' || Array.isArray(body.locator)) throw invalid('invalid_locator', 'locator is invalid');
  if (!validString(body.locator.type, 1, 32) || !validString(body.locator.value, 1, 8192)) throw invalid('invalid_locator', 'locator is invalid');
  if (typeof body.progress !== 'number' || !Number.isFinite(body.progress) || body.progress < 0 || body.progress > 1) throw invalid('invalid_progress', 'progress must be between 0 and 1');
  if (!Number.isSafeInteger(body.updatedAt) || body.updatedAt < 0 || (strict && body.updatedAt > currentTime + 300000)) throw invalid('invalid_updated_at', 'updatedAt must be a non-negative integer');
  if (!optionalString(body.chapterHref, 2048) || !optionalString(body.chapterTitle, 512)) throw invalid('invalid_chapter', 'chapter fields are invalid');
  return {
    bookKey: body.bookKey,
    deviceId: body.deviceId,
    locator: { type: body.locator.type, value: body.locator.value },
    progress: body.progress,
    chapterHref: body.chapterHref ?? null,
    chapterTitle: body.chapterTitle ?? null,
    updatedAt: body.updatedAt,
  };
}

async function readJson(request, limit = BODY_LIMIT) {
  const declared = Number.parseInt(request.headers['content-length'] ?? '0', 10);
  if (Number.isFinite(declared) && declared > limit) throw new ApiError(413, 'body_too_large', 'Request body exceeds the route limit');
  let size = 0;
  const chunks = [];
  for await (const chunk of request) {
    size += chunk.length;
    if (request.syncMeter) {
      const meter = request.syncMeter;
      const billable = Math.min(chunk.length, Math.max(0, meter.incoming - meter.used));
      meter.used += billable;
      if (size > meter.incoming) throw new ApiError(413, 'body_too_large', 'Request body exceeds its reserved quota');
    }
    if (size > limit) throw new ApiError(413, 'body_too_large', 'Request body exceeds the route limit');
    chunks.push(chunk);
  }
  try {
    const value = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Expected object');
    return value;
  } catch {
    throw new ApiError(400, 'invalid_json', 'Request body must be valid JSON');
  }
}

function authenticate(request, database, currentTime) {
  const authorization = request.headers.authorization;
  if (typeof authorization !== 'string' || !authorization.startsWith('Bearer ')) return null;
  const token = authorization.slice(7);
  if (!token || token.length > 256) return null;
  const hash = tokenHash(token);
  const accountId = database.sessionAccount(hash, currentTime);
  return accountId ? { hash, accountId } : null;
}

function tokenHash(token) {
  return createHash('sha256').update(token).digest('hex');
}

function parseCursor(value) {
  if (value === null || value === '') return null;
  if (!/^\d+$/.test(value)) return undefined;
  const parsed = Number(value);
  return Number.isSafeInteger(parsed) ? parsed : undefined;
}

function decodePathPart(value) {
  try { return decodeURIComponent(value); } catch { return null; }
}

function validString(value, min, max) {
  return typeof value === 'string' && value.length >= min && value.length <= max && !value.includes('\0');
}

function optionalString(value, max) {
  return value === undefined || value === null || validString(value, 0, max);
}

function safeStringEqual(left, right) {
  const leftHash = createHash('sha256').update(typeof left === 'string' ? left : '').digest();
  const rightHash = createHash('sha256').update(right).digest();
  return timingSafeEqual(leftHash, rightHash);
}

function setCommonHeaders(response) {
  response.setHeader('Content-Type', 'application/json; charset=utf-8');
  response.setHeader('Cache-Control', 'no-store');
  response.setHeader('X-Content-Type-Options', 'nosniff');
  response.setHeader('X-Robots-Tag', 'noindex, nofollow');
}

function json(response, status, body) {
  const encoded = JSON.stringify(body);
  const bytes = Buffer.byteLength(encoded);
  // Reserve before quota billing or writing. Slow receivers keep their share
  // until finish/close; error replies use a separate, also bounded reserve.
  const release = response.reserveJsonBytes(bytes);
  if (!release) return response.destroy();
  try {
    const meter = response.syncMeter;
    if (meter && !meter.exemptReply) {
      const extra = Math.max(0, meter.used + bytes - meter.reserved);
      if (extra && !meter.database.reserveTransfer(meter.accountId, meter.period, extra)) throw new ApiError(429, 'transfer_quota_exceeded', 'Monthly progress transfer quota exceeded');
      meter.reserved += extra;
      meter.used += bytes;
    }
    response.writeHead(status);
    response.end(encoded);
  } catch (caught) {
    release();
    throw caught;
  }
}

function error(response, status, code, message) {
  return json(response, status, { error: { code, message } });
}

function invalid(code, message) {
  return new ApiError(400, code, message);
}

class ApiError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}
