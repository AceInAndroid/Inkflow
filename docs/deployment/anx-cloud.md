# Anx 云服务（AgentWeb）

Anx Cloud deploys the existing `self_hosted/progress_sync` service on Tencent
Cloud Lighthouse. It adds multi-account authentication and a strictly
progress-only synchronization API. CloudBase remains an independent
setting, endpoint, account and storage destination; no existing cloud data or
credentials are moved automatically.

## Client

Settings → Sync → Anx Cloud → Register / Sign in. Registration enables this
transport after showing its data scope. The existing progress transport and
`ReadingAgentSyncService` progress-only projection own per-device positions and
merge. Only book fingerprint, device ID, locator, percentage, chapter metadata
and timestamp are sent. Book files, book text, notes, goals, Wiki, AI materials and the
full database are never sent to Anx Cloud. Sync never invokes a model. CloudBase
and WebDAV retain their independent capabilities; enabling Anx Cloud does not
enable either destination.

The built-in URL is `https://www.zhangbing.tech`, the domain selected by the owner,
with its origin A record pointing to AgentWeb (`43.142.250.231`). If DNS is proxied,
verify both the public HTTPS route and the origin certificate; use Full (strict)
TLS between the proxy and origin.
Override `ANX_CLOUD_ENDPOINT` at build time or set the HTTPS service URL on the
account page before signing in. A logged-in endpoint cannot be edited; sign out
before switching servers. Credentials are never sent to a newly typed test host.

Sessions last 30 days; each account retains at most 20 active sessions. Passwords and recovery codes
are never persisted in Flutter. The bearer is stored in the platform credential
vault (`flutter_secure_storage`), with a memory-only preferences cache. Startup
migrates the previous plaintext token once, removes it, and fails closed if the
vault is unavailable. Endpoint, enabled state, username, cursor and expiry remain
installation-local and are excluded from preferences backup/import.
Expired/revoked sessions disable only Anx Cloud, not reading or CloudBase. Offline
sign-out clears the local session and reports if server revocation could not run.
Passwords require 12–128 characters; usernames use 2–48 ASCII letters, numbers,
dots, underscores or hyphens and start with a letter or number. Usernames are
case-insensitive. Registration returns a 256-bit recovery code once. Keep it
outside the app: recovery consumes it, changes the password, revokes all sessions
and returns a new code. Signed-in users can change passwords (revokes old
sessions), rotate recovery codes after password verification, or explicitly sign
out all devices. Existing accounts can sign in and create a code. No email/SMS
service, automatic CloudBase migration or MFA is configured.

The vault uses Android Keystore-backed encrypted preferences, device-only Apple
Keychain items, Windows credentials or Linux libsecret. Android backup is already
disabled; macOS runners include Keychain capability. Linux builds need
`libsecret-1-dev` and `libjsoncpp-dev`, and a working runtime secret service.
Unavailable keyrings disable only cloud sign-in/sync; reading stays available.

## Deployment

- Host: AgentWeb `43.142.250.231`, user `ubuntu`; use the agentweb-deploy skill's
  local SSH key without copying it to the repository or server.
- Docker Compose project: `anx-reader-cloud`.
- Releases: `/opt/anx-reader-cloud/releases/<SERVICE_VERSION>`.
- SQLite: `/opt/anx-reader-cloud/data/progress.sqlite` (UID 1000; WAL enabled).
- TLS state: `/opt/anx-reader-cloud/caddy_data`, `caddy_config`.
- Caddy is the only public entry, ports 80/443. The API has no public port mapping.
- API: 384 MiB / 1.25 CPU, Node heap 256 MiB, non-root/read-only container.
- HTTPS proxy: 128 MiB / 0.5 CPU. Both restart unless stopped and cap logs at
  3 × 5 MiB. Steady combined memory is expected to be below 256 MiB; a first image
  build may temporarily use around 1 GiB and requires additional image-cache disk.
- Logs omit bodies, passwords, Authorization and source text. Caddy access logging
  is intentionally disabled. TLS certificates renew automatically.

Prepare a new release directory, copy the service sources, `package*.json`,
Dockerfile, Caddyfile and `docker-compose.cloud.yml`. Put only deployment options
in a mode-600 `.env` outside Git:

```dotenv
SERVICE_VERSION=cloud-YYYYMMDD-contenthash
CLOUD_DOMAIN=your-domain.example
# Optional for hosts with slow access to Alpine's default CDN:
APK_MIRROR=https://mirrors.aliyun.com/alpine
```

The domain must resolve to the server and Tencent Cloud firewall must permit
TCP 80/443 for **both IPv4 and IPv6 when both A and AAAA origins are present**.
IPv6-only firewall rules do not open the IPv4 listener. A proxied dual-stack
hostname can appear intermittently healthy while waiting about 20 seconds for
origin fallback; verify a direct IPv4 TLS connection as well as the proxy route.
Inspect existing port ownership before starting. Initialize persistent
storage once (`mkdir -p /opt/anx-reader-cloud/data; chown 1000:1000 ...; chmod 750 ...`),
then from the release directory:

```sh
sudo docker compose -f docker-compose.cloud.yml up -d --build
sudo docker compose -f docker-compose.cloud.yml ps
curl --fail https://your-domain.example/health
```

Only mark the release current after HTTPS, registration, cross-account isolation,
package round-trip, login/logout and container restart checks pass. Record the
source hash and actual image digests. To roll back, run compose from the previous
release against the **same data directory**; never delete volumes. Server schema
extensions are additive; old progress-only data and sessions remain on the
`default` account. Back up the live database using SQLite's backup API, not by
copying the main file while WAL writes are active. Keep backups outside the image
and encrypt copies that leave the server. No automatic off-host backup is configured.

## API and limits

Hosted compose sets `REGISTRATION_ENABLED=true`, `PROGRESS_ONLY=true`,
`READING_PACKAGES_ENABLED=false`, `MAX_ACCOUNT_STORAGE_BYTES=100000000` and
`MAX_MONTHLY_TRANSFER_BYTES=100000000`. Reading-package, book-file and database
upload routes are unavailable even to old clients. Progress payloads use a
strict field allowlist. Legacy NAS and explicitly enabled package deployments
remain compatible, but package mode and progress-only mode cannot coexist.

- `GET /health`: health/version/protocol and `syncScope: "progress"`.
- `POST /v1/account/register`, `/login`, `/logout`: bearer account auth;
  `/v1/auth/*` aliases retain progress-client compatibility.
- `POST /v1/account/recover`: username, recovery code, new password.
- `POST /v1/account/password`: current password, new password; replaces session.
- `POST /v1/account/recovery-code`: current password; rotates recovery code.
- `POST /v1/account/logout-all`: revokes every current account session.
- `GET /v1/account/usage`: logical storage, current-month transfer, limits and
  next UTC month reset time. The account page refreshes this explicitly.
- Existing `/v1/changes` and `/v1/books/.../progress` endpoints isolate accounts;
  stale progress uploads do not overwrite newer records.

Each account has a **100 MB = 100,000,000 byte** logical storage cap, counting
progress data, retained change bookkeeping and any inaccessible legacy packages.
The hosted server additionally caps positions at 1,000/account, 100/book, and
retained changes at 5,000/account. Total positions are bounded at 100,000; SQLite
is capped at 2 GiB and registrations at 1,000 accounts. Shared index/page/WAL
allocation cannot be exactly attributed to one user; these are logical storage
limits, not per-user physical filesystem partitions.

Each account also has a separate **100,000,000 byte per UTC calendar month**
combined upload/download **progress-sync JSON payload** cap. Atomic durable byte
reservations prevent concurrent requests from overspending, counters survive
restart, and a new UTC month has a fresh allowance. Interrupted requests may
conservatively retain reserved bytes. Failed sync does not advance the device's
cursor. Quota rejection is explicit and leaves existing progress intact.

The transfer allowance does not include HTTP/TLS overhead, security/usage
operations or rejected/unauthenticated traffic. Those operations remain bounded
by request sizes and rate/concurrency limits, so exhausted sync allowance cannot
prevent logout or recovery. This application-level cap is not a hard cap on
Tencent/Cloudflare billed traffic during abuse; provider-wide traffic protection
and monitoring are separate operational controls.

Passwords use scrypt; bearer and recovery codes are hashed at rest. Credential
version checks reject stale password/recovery operations after async verification.
Account auth is persistently limited to 10 attempts/15 minutes, plus
12/IP/minute, 120 globally/minute and two concurrent expensive auth operations.
Other API requests are limited to 600/IP/minute. Auth bodies are limited to
4 KiB; progress and proxy bodies to 64 KiB. No credential-bearing redirects are
followed by the client. The API has no public port mapping; only Caddy is trusted
to forward client IPs. Logs omit credentials and reading text.

The host has 50 GiB disk, 5 Mbps outbound bandwidth and 400 GB/month traffic;
monitor aggregate storage and traffic independently from individual allowances.

## Verification

```sh
npm --prefix self_hosted/progress_sync ci
npm --prefix self_hosted/progress_sync test
flutter test test/service/sync test/service/ai/reading_device_identity_test.dart \
  test/widgets/settings_page/anx_cloud_page_test.dart
flutter analyze
```

The service's `test/cloud.test.js` exercises registration, expiry, revoke,
cross-account isolation, quotas, malformed payloads, unknown-kind preservation,
legacy data and session migration. Existing progress tests remain unchanged.

## Deployment record — 2026-11-11

- Original deployed source version: `cloud-20261111-d41e7b974c92`.
  Superseded by the progress-only/security rollout below.
- API image ID: `sha256:353437ccafbe7b657e363c92ad3cb79200c608e7343a562365f7b431cff68d24`.
- Proxy image: `caddy@sha256:78bd35025c7ba85961dd149ae670315129954e77abe2383ac47c89106b35ade9`.
- Let's Encrypt certificate for `www.zhangbing.tech` expires 2027-02-09; Caddy
  manages renewal. Both containers use `unless-stopped`; API is healthy.
- Measured idle memory after final restart: API 15.35 MiB, HTTPS 11.79 MiB; host disk
  6.3 GiB used, 41 GiB free. These are point-in-time readings, not capacity guarantees.
- Passed: 17 server tests, 31 Flutter sync/account/widget tests and 25 AI-boundary
  tests. Full Flutter analysis has zero errors/warnings and 37 existing infos;
  `git diff --check` passes. Formal-domain default also passed nine focused tests.
- Deployed origin HTTPS passed registration, hashed-session authorization,
  cross-account package/progress isolation, unknown-kind round-trip, logout,
  login and persistence after API restart. The two origin test accounts and their
  data were removed using their exact IDs.
- With the owner's explicit approval, added TCP 80 and 443 allow rules for all
  IPv4 addresses; the other eight firewall rules remain unchanged. Direct IPv4
  HTTPS health returned 200 in 0.106 seconds; public proxy health returned 200 in
  1.669 seconds. HTTP redirects to HTTPS with status 308.
- Public HTTPS passed registration, login/logout and session revocation,
  cross-account package/progress isolation, unauthorized-access rejection,
  unknown-kind round-trip and data persistence after an API container restart.
  Both public verification accounts and only their data were removed using their
  exact account IDs. Container health and restart policies were checked again;
  API startup logs contain no errors.
- No real-device UI acceptance or new APK build was performed for this change.

## Progress-only/security rollout — 2026-11-11

- Current source version: `cloud-20261111-a5d1e8156181`; release path and
  `/opt/anx-reader-cloud/current` point to this version.
- API image: `sha256:7ea9819179a1450cb873d48c7768748edcfa733e24a83daaf46e857a91727f29`.
  Caddy image is unchanged from the original record above.
- Before upgrade, made a consistent SQLite backup with the database backup API:
  `/opt/anx-reader-cloud/data/backups/pre-security-20261111.sqlite` (mode 600).
  Existing accounts and data were not deleted or migrated to another destination.
- Public trusted HTTPS passed registration, one-time recovery and code rotation,
  password change, old-session rejection, logout-all, account isolation,
  strict non-progress/package refusal and 100 MB limit reporting. Login,
  progress and quota counters survived both container recreation and restart.
  Both exact verification accounts, their records and test counters were removed.
- Fresh health reports `syncScope: "progress"`. Host-side direct IPv4 and IPv6
  HTTPS checks validate the origin certificate. This Mac's direct-origin IPv4
  TLS probe failed, while the public Cloudflare route and server-side probes
  succeeded; no firewall/DNS changes were made in this rollout.
- API is healthy; both containers restart `unless-stopped`; startup logs show no
  errors. Measured idle memory: API 15.41 MiB, Caddy 10.36 MiB. Disk 6.4 GiB used,
  41 GiB free. Global pending JSON responses are bounded at 64 MiB, with a
  separate 64 KiB emergency refusal buffer; unavailable capacity returns 503.
- Local validation: 32 server tests, 53 Flutter sync/account/widget tests and
  25 AI architecture tests pass. Full `flutter analyze`: zero errors/warnings,
  37 existing infos. `git diff --check` passes. ARM64 Android debug build passes
  with JDK 17 (the machine's default JDK 25 was incompatible with Gradle).
- Widget coverage includes phone, 1.8× text, wide high-contrast layout, recovery,
  vault migration/failure, concurrent sign-out/sign-in, stale network responses,
  progress-only capture and merge rollback. Platform vault runtime has not been
  accepted on a physical device; no new release APK or off-host backup configured.
