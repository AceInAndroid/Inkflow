import Database from 'better-sqlite3';

const ACCOUNT_ID = 'default';
const DAY_MS = 24 * 60 * 60 * 1000;

export function openDatabase(path, { retentionDays = 90, maxChanges = 100000, maxAccountBytes = 128 * 1024 * 1024, maxTotalBytes = 1024 * 1024 * 1024, maxAccounts = 1000, maxTransferBytes = 100_000_000, maxProgressBytes = 100_000_000, maxPositionsPerAccount = 10000, maxPositionsPerBook = 10000, maxChangesPerAccount = 5000 } = {}) {
  const db = new Database(path);
  db.pragma('journal_mode = WAL');
  db.pragma('foreign_keys = ON');
  db.pragma('busy_timeout = 5000');
  db.pragma('max_page_count = 524288'); // 2 GiB at SQLite's default 4 KiB page size.
  db.exec(`
    CREATE TABLE IF NOT EXISTS sync_sessions (
      token_hash TEXT PRIMARY KEY,
      expires_at INTEGER NOT NULL,
      created_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS reading_positions (
      account_id TEXT NOT NULL,
      book_key TEXT NOT NULL,
      device_id TEXT NOT NULL,
      locator_type TEXT NOT NULL,
      locator_value TEXT NOT NULL,
      progress REAL NOT NULL CHECK (progress >= 0 AND progress <= 1),
      chapter_href TEXT,
      chapter_title TEXT,
      updated_at INTEGER NOT NULL,
      revision INTEGER NOT NULL,
      PRIMARY KEY (account_id, book_key, device_id)
    );
    CREATE TABLE IF NOT EXISTS sync_changes (
      revision INTEGER PRIMARY KEY AUTOINCREMENT,
      account_id TEXT NOT NULL,
      book_key TEXT NOT NULL,
      device_id TEXT NOT NULL,
      updated_at INTEGER NOT NULL,
      operation TEXT NOT NULL DEFAULT 'upsert'
        CHECK (operation IN ('upsert', 'delete'))
    );
    CREATE INDEX IF NOT EXISTS idx_positions_account_book
      ON reading_positions(account_id, book_key);
    CREATE INDEX IF NOT EXISTS idx_changes_account_revision
      ON sync_changes(account_id, revision);
  `);

  // Older progress-only installations keep their existing default-account data.
  if (!db.pragma('table_info(sync_sessions)').some((column) => column.name === 'account_id')) {
    db.exec("ALTER TABLE sync_sessions ADD COLUMN account_id TEXT NOT NULL DEFAULT 'default'");
  }
  db.exec(`
    CREATE TABLE IF NOT EXISTS sync_accounts (
      account_id TEXT PRIMARY KEY,
      username TEXT NOT NULL UNIQUE COLLATE NOCASE,
      password_hash TEXT NOT NULL,
      created_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS reading_packages (
      account_id TEXT NOT NULL,
      book_key TEXT NOT NULL,
      device_id TEXT NOT NULL,
      generated_at INTEGER NOT NULL,
      payload TEXT NOT NULL,
      byte_size INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      PRIMARY KEY (account_id, book_key, device_id)
    );
    CREATE INDEX IF NOT EXISTS idx_sessions_account ON sync_sessions(account_id);
    CREATE TABLE IF NOT EXISTS sync_change_heads (account_id TEXT PRIMARY KEY, revision INTEGER NOT NULL);
    INSERT INTO sync_change_heads(account_id, revision)
      SELECT account_id, MAX(revision) FROM (
        SELECT account_id, revision FROM sync_changes UNION ALL
        SELECT account_id, revision FROM reading_positions
      ) GROUP BY account_id
      ON CONFLICT(account_id) DO UPDATE SET revision = MAX(revision, excluded.revision);

  `);

  if (!db.pragma('table_info(sync_accounts)').some((column) => column.name === 'recovery_hash')) {
    db.exec("ALTER TABLE sync_accounts ADD COLUMN recovery_hash TEXT");
  }
  if (!db.pragma('table_info(sync_accounts)').some((column) => column.name === 'credential_version')) {
    db.exec('ALTER TABLE sync_accounts ADD COLUMN credential_version INTEGER NOT NULL DEFAULT 0');
  }
  db.exec(`
    CREATE TABLE IF NOT EXISTS sync_transfer_usage (
      account_id TEXT NOT NULL, period TEXT NOT NULL, byte_count INTEGER NOT NULL DEFAULT 0,
      PRIMARY KEY (account_id, period)
    );
    CREATE TABLE IF NOT EXISTS sync_auth_attempts (
      name_hash TEXT PRIMARY KEY, window_start INTEGER NOT NULL, attempt_count INTEGER NOT NULL
    );
  `);

  // This is a logical storage quota, including bounded per-record bookkeeping.
  // Shared SQLite pages/indexes/WAL cannot be attributed exactly to one account.
  function storageBytes(accountId) {
    return Number(db.prepare(`SELECT
      COALESCE((SELECT SUM(length(CAST(book_key AS BLOB)) + length(CAST(device_id AS BLOB)) +
        length(CAST(locator_type AS BLOB)) + length(CAST(locator_value AS BLOB)) +
        COALESCE(length(CAST(chapter_href AS BLOB)),0) + COALESCE(length(CAST(chapter_title AS BLOB)),0) + 256)
        FROM reading_positions WHERE account_id = ?),0) +
      COALESCE((SELECT SUM(length(CAST(book_key AS BLOB)) + length(CAST(device_id AS BLOB)) + 128)
        FROM sync_changes WHERE account_id = ?),0) +
      COALESCE((SELECT SUM(byte_size) FROM reading_packages WHERE account_id = ?),0) AS n`)
      .get(accountId, accountId, accountId).n);
  }
  const reserveTransfer = db.transaction((accountId, period, bytes) => {
    const used = db.prepare('SELECT byte_count FROM sync_transfer_usage WHERE account_id = ? AND period = ?').get(accountId, period)?.byte_count ?? 0;
    if (!Number.isSafeInteger(bytes) || bytes < 0 || used + bytes > maxTransferBytes) return false;
    db.prepare(`INSERT INTO sync_transfer_usage VALUES (?, ?, ?)
      ON CONFLICT(account_id, period) DO UPDATE SET byte_count = byte_count + excluded.byte_count`).run(accountId, period, bytes);
    return true;
  });

  const statements = {
    insertSession: db.prepare(
      'INSERT INTO sync_sessions(token_hash, expires_at, created_at, account_id) VALUES (?, ?, ?, ?)',
    ),
    getSession: db.prepare(
      'SELECT expires_at, account_id FROM sync_sessions WHERE token_hash = ?',
    ),
    deleteSession: db.prepare('DELETE FROM sync_sessions WHERE token_hash = ?'),
    purgeSessions: db.prepare('DELETE FROM sync_sessions WHERE expires_at <= ?'),
    getPosition: db.prepare(`
      SELECT * FROM reading_positions
      WHERE account_id = ? AND book_key = ? AND device_id = ?
    `),
    insertChange: db.prepare(`
      INSERT INTO sync_changes(account_id, book_key, device_id, updated_at, operation)
      VALUES (?, ?, ?, ?, ?)
    `),
    upsertPosition: db.prepare(`
      INSERT INTO reading_positions(
        account_id, book_key, device_id, locator_type, locator_value,
        progress, chapter_href, chapter_title, updated_at, revision
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT(account_id, book_key, device_id) DO UPDATE SET
        locator_type = excluded.locator_type,
        locator_value = excluded.locator_value,
        progress = excluded.progress,
        chapter_href = excluded.chapter_href,
        chapter_title = excluded.chapter_title,
        updated_at = excluded.updated_at,
        revision = excluded.revision
    `),
    listBook: db.prepare(`
      SELECT * FROM reading_positions
      WHERE account_id = ? AND book_key = ?
      ORDER BY updated_at DESC, device_id ASC
    `),
    listAll: db.prepare(`
      SELECT * FROM reading_positions WHERE account_id = ?
      ORDER BY revision ASC
    `),
    deletePosition: db.prepare(`
      DELETE FROM reading_positions
      WHERE account_id = ? AND book_key = ? AND device_id = ?
    `),
    maxRevision: db.prepare('SELECT COALESCE((SELECT revision FROM sync_change_heads WHERE account_id = ?), 0) AS value'),
    updateHead: db.prepare(`INSERT INTO sync_change_heads VALUES (?, ?)
      ON CONFLICT(account_id) DO UPDATE SET revision = excluded.revision`),
    minRevision: db.prepare(
      'SELECT MIN(revision) AS value FROM sync_changes WHERE account_id = ?',
    ),
    changesAfter: db.prepare(`
      SELECT c.revision, c.book_key, c.device_id, c.updated_at, c.operation,
             p.locator_type, p.locator_value, p.progress,
             p.chapter_href, p.chapter_title, p.revision AS position_revision
      FROM sync_changes c
      LEFT JOIN reading_positions p
        ON p.account_id = c.account_id
       AND p.book_key = c.book_key
       AND p.device_id = c.device_id
      WHERE c.account_id = ? AND c.revision > ?
      ORDER BY c.revision ASC
    `),
    purgeByAge: db.prepare('DELETE FROM sync_changes WHERE updated_at < ?'),
    purgeByCount: db.prepare(`
      DELETE FROM sync_changes
      WHERE revision IN (
        SELECT revision FROM sync_changes
        ORDER BY revision DESC
        LIMIT -1 OFFSET ?
      )
    `),
  };

  const maintain = db.transaction((now) => {
    statements.purgeSessions.run(now);
    statements.purgeByAge.run(now - retentionDays * DAY_MS);
    statements.purgeByCount.run(maxChanges);
    db.prepare('DELETE FROM sync_transfer_usage WHERE period < ?').run(new Date(now - 400 * DAY_MS).toISOString().slice(0, 7));
    db.prepare('DELETE FROM sync_auth_attempts WHERE window_start < ?').run(now - DAY_MS);
  });

  const putPosition = db.transaction((position, now, accountId = ACCOUNT_ID) => {
    maintain(now);
    const current = statements.getPosition.get(accountId, position.bookKey, position.deviceId);
    if (!current && (db.prepare('SELECT COUNT(*) AS n FROM reading_positions WHERE account_id = ?').get(accountId).n >= maxPositionsPerAccount ||
        db.prepare('SELECT COUNT(*) AS n FROM reading_positions').get().n >= 100000)) return { quotaExceeded: true };
    if (!current && db.prepare('SELECT COUNT(*) AS n FROM reading_positions WHERE account_id = ? AND book_key = ?').get(accountId, position.bookKey).n >= maxPositionsPerBook) return { quotaExceeded: true };
    if (current && current.updated_at >= position.updatedAt) {
      return { accepted: false, revision: current.revision };
    }
    const lastChange = !current && db.prepare(`SELECT revision, operation, updated_at FROM sync_changes
      WHERE account_id = ? AND book_key = ? AND device_id = ? ORDER BY revision DESC LIMIT 1`)
      .get(accountId, position.bookKey, position.deviceId);
    if (lastChange?.operation === 'delete' && lastChange.updated_at >= position.updatedAt) {
      return { accepted: false, revision: lastChange.revision };
    }
    const rowBytes = (p) => ['bookKey', 'deviceId', 'chapterHref', 'chapterTitle'].reduce((sum, key) => sum + Buffer.byteLength(p[key] ?? ''), 0) + Buffer.byteLength(p.locator.type) + Buffer.byteLength(p.locator.value) + 256;
    const delta = rowBytes(position) - (current ? rowBytes(toPosition(current)) : 0) + Buffer.byteLength(position.bookKey) + Buffer.byteLength(position.deviceId) + 128;
    if (storageBytes(accountId) + delta > maxProgressBytes) return { quotaExceeded: true };
    const change = statements.insertChange.run(
      accountId,
      position.bookKey,
      position.deviceId,
      now,
      'upsert',
    );
    const revision = Number(change.lastInsertRowid);
    statements.updateHead.run(accountId, revision);
    statements.upsertPosition.run(
      accountId,
      position.bookKey,
      position.deviceId,
      position.locator.type,
      position.locator.value,
      position.progress,
      position.chapterHref,
      position.chapterTitle,
      position.updatedAt,
      revision,
    );
    db.prepare(`DELETE FROM sync_changes WHERE account_id = ? AND revision IN
      (SELECT revision FROM sync_changes WHERE account_id = ? ORDER BY revision DESC LIMIT -1 OFFSET ?)`)
      .run(accountId, accountId, maxChangesPerAccount);
    maintain(now);
    return { accepted: true, revision };
  });

  const removePosition = db.transaction((bookKey, deviceId, now, accountId = ACCOUNT_ID) => {
    const result = statements.deletePosition.run(accountId, bookKey, deviceId);
    if (result.changes === 0) return { accepted: false, revision: null };
    const change = statements.insertChange.run(
      accountId,
      bookKey,
      deviceId,
      now,
      'delete',
    );
    statements.updateHead.run(accountId, Number(change.lastInsertRowid));
    db.prepare(`DELETE FROM sync_changes WHERE account_id = ? AND revision IN
      (SELECT revision FROM sync_changes WHERE account_id = ? ORDER BY revision DESC LIMIT -1 OFFSET ?)`)
      .run(accountId, accountId, maxChangesPerAccount);
    maintain(now);
    return { accepted: true, revision: Number(change.lastInsertRowid) };
  });

  const createAccount = db.transaction((accountId, username, passwordHash, now) => {
    if (db.prepare('SELECT COUNT(*) AS n FROM sync_accounts').get().n >= maxAccounts) return false;
    db.prepare('INSERT INTO sync_accounts(account_id, username, password_hash, created_at) VALUES (?, ?, ?, ?)').run(accountId, username, passwordHash, now);
    return true;
  });
  const putPackage = db.transaction((accountId, payload, now) => {
    const existing = db.prepare('SELECT generated_at, byte_size FROM reading_packages WHERE account_id = ? AND book_key = ? AND device_id = ?')
      .get(accountId, payload.bookKey, payload.deviceId);
    if (existing && existing.generated_at >= payload.generatedAt) return { accepted: false };
    const encoded = JSON.stringify(payload);
    const size = Buffer.byteLength(encoded);
    const used = db.prepare('SELECT COALESCE(SUM(byte_size), 0) AS n FROM reading_packages WHERE account_id = ?').get(accountId).n;
    const total = db.prepare('SELECT COALESCE(SUM(byte_size), 0) AS n FROM reading_packages').get().n;
    const bookUsed = db.prepare('SELECT COALESCE(SUM(byte_size), 0) AS n FROM reading_packages WHERE account_id = ? AND book_key = ?').get(accountId, payload.bookKey).n;
    const delta = size - (existing?.byte_size ?? 0);
    if (bookUsed + delta > 16 * 1024 * 1024) return { quotaExceeded: true };
    if (used + delta > maxAccountBytes || total + delta > maxTotalBytes) return { quotaExceeded: true };
    if (!existing && db.prepare('SELECT COUNT(*) AS n FROM reading_packages WHERE account_id = ? AND book_key = ?')
      .get(accountId, payload.bookKey).n >= 100) return { quotaExceeded: true };
    db.prepare(`INSERT INTO reading_packages VALUES (?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT(account_id, book_key, device_id) DO UPDATE SET
      generated_at = excluded.generated_at, payload = excluded.payload,
      byte_size = excluded.byte_size, updated_at = excluded.updated_at`)
      .run(accountId, payload.bookKey, payload.deviceId, payload.generatedAt, encoded, size, now);
    return { accepted: true };
  });

  maintain(Date.now());

  return {
    close: () => db.close(),
    createAccount,
    findAccount(username) {
      return db.prepare('SELECT account_id, username, password_hash, recovery_hash, credential_version FROM sync_accounts WHERE username = ?').get(username);
    },
    accountById(accountId) {
      return db.prepare('SELECT account_id, username, password_hash, recovery_hash, credential_version FROM sync_accounts WHERE account_id = ?').get(accountId);
    },
    setRecoveryHash(accountId, encoded, expectedVersion) {
      return db.prepare('UPDATE sync_accounts SET recovery_hash = ?, credential_version = credential_version + 1 WHERE account_id = ? AND credential_version = ?').run(encoded, accountId, expectedVersion).changes === 1;
    },
    replacePassword(accountId, expectedVersion, encoded, recoveryHash) {
      return db.transaction(() => {
        const result = recoveryHash === undefined
          ? db.prepare('UPDATE sync_accounts SET password_hash = ?, credential_version = credential_version + 1 WHERE account_id = ? AND credential_version = ?').run(encoded, accountId, expectedVersion)
          : db.prepare('UPDATE sync_accounts SET password_hash = ?, recovery_hash = ?, credential_version = credential_version + 1 WHERE account_id = ? AND credential_version = ?').run(encoded, recoveryHash, accountId, expectedVersion);
        if (!result.changes) return false;
        db.prepare('DELETE FROM sync_sessions WHERE account_id = ?').run(accountId);
        return true;
      })();
    },
    allowAccountAuth(nameHash, now, limit = 10) {
      return db.transaction(() => {
        db.prepare('DELETE FROM sync_auth_attempts WHERE window_start <= ?').run(now - 15 * 60_000);
        const bucket = db.prepare('SELECT * FROM sync_auth_attempts WHERE name_hash = ?').get(nameHash);
        if ((bucket?.attempt_count ?? 0) >= limit) return false;
        if (!bucket && db.prepare('SELECT COUNT(*) AS n FROM sync_auth_attempts').get().n >= 10000) return false;
        db.prepare(`INSERT INTO sync_auth_attempts VALUES (?, ?, 1)
          ON CONFLICT(name_hash) DO UPDATE SET attempt_count = attempt_count + 1`).run(nameHash, now);
        return true;
      })();
    },
    revokeAllSessions(accountId) {
      db.transaction(() => {
        db.prepare('UPDATE sync_accounts SET credential_version = credential_version + 1 WHERE account_id = ?').run(accountId);
        db.prepare('DELETE FROM sync_sessions WHERE account_id = ?').run(accountId);
      })();
    },
    reserveTransfer,
    releaseTransfer(accountId, period, bytes) {
      if (bytes > 0) db.prepare('UPDATE sync_transfer_usage SET byte_count = MAX(0, byte_count - ?) WHERE account_id = ? AND period = ?').run(bytes, accountId, period);
    },
    usage(accountId, now) {
      const date = new Date(now);
      const period = date.toISOString().slice(0, 7);
      return {
        storageBytes: storageBytes(accountId), storageLimitBytes: maxProgressBytes,
        transferBytes: db.prepare('SELECT byte_count FROM sync_transfer_usage WHERE account_id = ? AND period = ?').get(accountId, period)?.byte_count ?? 0,
        transferLimitBytes: maxTransferBytes, period,
        resetAt: new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 1)).toISOString(),
      };
    },
    putPackage,
    listPackages(bookKey, accountId) {
      return db.prepare('SELECT payload FROM reading_packages WHERE account_id = ? AND book_key = ? ORDER BY updated_at DESC LIMIT 100')
        .all(accountId, bookKey).map((row) => JSON.parse(row.payload));
    },
    createSession(tokenHash, expiresAt, now, accountId = ACCOUNT_ID, expectedVersion) {
      if (expectedVersion !== undefined && db.prepare('SELECT credential_version FROM sync_accounts WHERE account_id = ?').get(accountId)?.credential_version !== expectedVersion) return false;
      statements.purgeSessions.run(now);
      db.prepare(`DELETE FROM sync_sessions WHERE account_id = ? AND token_hash IN
        (SELECT token_hash FROM sync_sessions WHERE account_id = ? ORDER BY created_at DESC, rowid DESC LIMIT -1 OFFSET 19)`)
        .run(accountId, accountId);
      statements.insertSession.run(tokenHash, expiresAt, now, accountId);
      return true;
    },
    sessionAccount(tokenHash, now) {
      const session = statements.getSession.get(tokenHash);
      if (!session || session.expires_at <= now) {
        if (session) statements.deleteSession.run(tokenHash);
        return null;
      }
      return session.account_id;
    },
    deleteSession(tokenHash) {
      statements.deleteSession.run(tokenHash);
    },
    putPosition,
    removePosition,
    listBook(bookKey, accountId = ACCOUNT_ID) {
      return statements.listBook.all(accountId, bookKey).map(toPosition);
    },
    getChanges(cursor, accountId = ACCOUNT_ID) {
      const maxRevision = Number(statements.maxRevision.get(accountId).value);
      if (cursor === null) {
        return {
          nextCursor: String(maxRevision),
          changes: statements.listAll.all(accountId).map(toPosition),
        };
      }
      const min = statements.minRevision.get(accountId).value;
      if (min !== null && cursor < Number(min) - 1) {
        return { expired: true, minimumCursor: String(Number(min) - 1) };
      }
      if (min === null && cursor < maxRevision) {
        return { expired: true, minimumCursor: String(maxRevision) };
      }
      const rows = statements.changesAfter.all(accountId, cursor);
      // Return only the last event for each position key. Its revision remains
      // sufficient because nextCursor advances past all events in this batch.
      const latest = new Map();
      for (const row of rows) latest.set(`${row.book_key}\0${row.device_id}`, row);
      return {
        nextCursor: String(maxRevision),
        changes: [...latest.values()].sort((a, b) => a.revision - b.revision).map((row) => {
          if (row.operation === 'delete' || row.position_revision === null) {
            return {
              bookKey: row.book_key,
              deviceId: row.device_id,
              updatedAt: row.updated_at,
              revision: row.revision,
              deleted: true,
            };
          }
          return toPosition({ ...row, revision: row.position_revision });
        }),
      };
    },
  };
}

function toPosition(row) {
  return {
    bookKey: row.book_key,
    deviceId: row.device_id,
    locator: { type: row.locator_type, value: row.locator_value },
    progress: row.progress,
    chapterHref: row.chapter_href,
    chapterTitle: row.chapter_title,
    updatedAt: row.updated_at,
    revision: row.revision,
  };
}
