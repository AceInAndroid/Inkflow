import { openDatabase } from './database.js';
import { createApp } from './app.js';

const port = parseInteger(process.env.PORT ?? '8080', 'PORT', 1, 65535);
const sessionTtlDays = parseInteger(process.env.SESSION_TTL_DAYS ?? '30', 'SESSION_TTL_DAYS', 1, 365);
const retentionDays = parseInteger(process.env.CHANGE_RETENTION_DAYS ?? '90', 'CHANGE_RETENTION_DAYS', 1, 3650);
const maxChanges = parseInteger(process.env.MAX_CHANGES ?? '100000', 'MAX_CHANGES', 100, 10000000);
const database = openDatabase(process.env.DATABASE_PATH ?? '/data/progress.sqlite', {
  retentionDays,
  maxChanges,
  maxProgressBytes: parseInteger(process.env.MAX_ACCOUNT_STORAGE_BYTES ?? '100000000', 'MAX_ACCOUNT_STORAGE_BYTES', 1024, 100000000),
  maxTransferBytes: parseInteger(process.env.MAX_MONTHLY_TRANSFER_BYTES ?? '100000000', 'MAX_MONTHLY_TRANSFER_BYTES', 1024, 100000000),
  maxPositionsPerAccount: process.env.PROGRESS_ONLY === 'true' ? 1000 : 10000,
  maxPositionsPerBook: process.env.PROGRESS_ONLY === 'true' ? 100 : 10000,
});
const server = createApp({
  database,
  username: process.env.SYNC_USERNAME,
  passwordHash: process.env.SYNC_PASSWORD_HASH,
  sessionTtlDays,
  registrationEnabled: process.env.REGISTRATION_ENABLED === 'true',
  enableReadingPackages: process.env.READING_PACKAGES_ENABLED === 'true',
  progressOnly: process.env.PROGRESS_ONLY === 'true',
  trustProxy: process.env.TRUST_PROXY === 'true',
  version: process.env.SERVICE_VERSION ?? 'development',
});

server.listen(port, '0.0.0.0', () => {
  console.log(`anx-progress-sync listening on port ${port}`);
});

function shutdown() {
  server.close(() => {
    database.close();
    process.exit(0);
  });
}

process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);

function parseInteger(value, name, min, max) {
  if (!/^\d+$/.test(value)) throw new Error(`${name} must be an integer`);
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < min || parsed > max) {
    throw new Error(`${name} must be between ${min} and ${max}`);
  }
  return parsed;
}
