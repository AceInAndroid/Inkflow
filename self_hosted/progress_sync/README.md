# Anx Reader 自托管进度同步

这是一个只同步阅读位置的轻量 API。它不接收小说文件、SQLite 数据库、笔记、书签、AI 成果或用户设置；单次 JSON 请求限制为 64 KiB。

## 本地运行

```sh
npm ci
SYNC_USERNAME=reader \
SYNC_PASSWORD_HASH="$(node scripts/hash-password.js '至少12个字符的密码')" \
node src/server.js
```

密码哈希也可以交互式生成：`npm run hash-password`。不要把明文密码或哈希提交到 Git。

## Docker / NAS

复制 `.env.example` 为 `.env`，生成 `SYNC_PASSWORD_HASH` 和 Cloudflare Tunnel token。首次启动前创建可由容器内 UID 1000 写入的数据目录，然后运行：

```sh
mkdir -p data
chown 1000:1000 data
docker compose up -d --build
```

服务只通过 Docker 内部网络暴露 `8080`，compose 不做公网端口映射。`./data` 是 SQLite 持久化目录，请定期备份（备份前停止容器或复制 WAL 一致快照）。容器以 `node` 非 root 用户运行。

## Cloudflare Tunnel

在 Cloudflare Zero Trust 创建 Tunnel，将 `sync.example.com` 指向：

```text
http://anx-progress-sync:8080
```

将 `cloudflared` 与 API 加入同一 Docker 网络。只发布这个独立子域名；不要在 API 前放 Cloudflare Access 的浏览器登录页，Anx Reader 使用 API 返回的 Bearer token。API 已设置 no-store、noindex、安全内容类型响应头；在 Cloudflare 侧为 `/v1/*` 配置速率限制和禁用缓存。

## API

- `GET /health`
- `POST /v1/auth/login`：单账号登录（无注册）
- `POST /v1/auth/logout`
- `PUT /v1/books/:bookKey/devices/:deviceId/progress`
- `DELETE /v1/books/:bookKey/devices/:deviceId/progress`
- `GET /v1/books/:bookKey/progress`
- `GET /v1/changes?cursor=<revision>`

首次增量同步省略 cursor，返回当前全量快照；之后保存 `nextCursor`。变更保留 90 天/最多 100,000 条，过期游标返回 `409 cursor_expired`，客户端应重新全量同步。

## 运维

SQLite 启用 WAL、外键和 5 秒 busy timeout。日志只包含错误摘要，不记录请求体、定位文本、密码或 Authorization。环境变量：`PORT`、`DATABASE_PATH`、`SESSION_TTL_DAYS`、`CHANGE_RETENTION_DAYS`、`MAX_CHANGES`。

```sh
npm test
```

## 腾讯云多账号模式（独立可选）

NAS 的默认 compose 和单账号进度接口保持原有行为。只有使用
`docker-compose.cloud.yml` 明确启用 `REGISTRATION_ENABLED=true` 与
`PROGRESS_ONLY=true` 时，服务开放多账号注册且只同步阅读进度；
`READING_PACKAGES_ENABLED=false` 禁止访问旧资料包接口。资料包能力仅保留为显式兼容模式，
不能与 `PROGRESS_ONLY` 同时启用。
多账号模式不需要设置 NAS 的 `SYNC_USERNAME`/`SYNC_PASSWORD_HASH`，仍复用
同一个 SQLite 服务和进度 API；旧数据库的会话与进度保留在 default 账号。

腾讯云部署、HTTPS、账号隔离、限额、回滚和客户端入口见
[Anx 云服务部署说明](../../docs/deployment/anx-cloud.md)。

### 云账号安全与用量

云模式新增以下账号接口，均通过同一 HTTPS 服务提供：

- `POST /v1/account/register`、`/login`：用户名大小写不敏感；密码 12–128 字符，
  使用 scrypt；会话 token 和恢复码只保存 SHA-256 摘要。注册时返回一次恢复码。
- `POST /v1/account/recover`：提交 `username`、`recoveryCode`、`newPassword`；
  成功后旧恢复码与所有旧会话失效，返回替代会话及新的恢复码。
- `POST /v1/account/password`：Bearer + `currentPassword`、`newPassword`；
  撤销所有旧会话并返回本机替代会话。已保存的恢复码保持有效。
- `POST /v1/account/recovery-code`：Bearer + `currentPassword`；旋转恢复码。
- `POST /v1/account/logout-all`：撤销全部设备会话，返回 204。
- `GET /v1/account/usage`：返回存储用量、当月同步传输用量、限额、UTC 月份及重置时间。

每用户逻辑存储最多 **100,000,000 字节**；每 UTC 自然月的进度同步请求/响应
JSON 正文合计最多 **100,000,000 字节**。请求预留和响应计费在 SQLite 内原子执行，
并发或重启不重置用量；中途宕机可能保守保留尚未完成的预留。额度耗尽返回
`429 transfer_quota_exceeded`，存储/数量超限返回 `413 quota_exceeded`，原进度不被覆盖。
通过 `MAX_ACCOUNT_STORAGE_BYTES`、`MAX_MONTHLY_TRANSFER_BYTES` 可下调限额，不能超过 100 MB。

这里的流量是**同步 API 正文**，不等于云厂商网络账单：HTTP/TLS 开销、拒绝请求和
未登录流量不能可靠归属到账号。账号管理、安全控制与额度拒绝响应不计入同步额度，
避免额度耗尽阻止退出与密码恢复；它们受独立的 IP/全局速率、4 KiB 正文及持久化
账号限速约束（10 次/15 分钟，重启仍生效）。公网滥用仍应使用代理/WAF 与主机流量监控。
逻辑存储包括位置、变更记录的 UTF-8 字段与固定记录开销，以及历史资料包；SQLite 的
共享页、索引和 WAL 是服务器整体开销，不能精确分摊到单一用户。

云模式同时限制每用户 1,000 个位置、每书 100 台设备、每用户保留 5,000 条变更，
另有全局条数及 2 GiB SQLite 大小上限。旧资料包不再可读写，但不会在升级时擅自删除；
如有历史资料包超限，须由管理员确认备份和处理。只接受进度字段的白名单，不接受
文件、正文、笔记或 AI 成果字段；书籍仍由用户在各设备自行导入。

服务全局还限制待写出的 JSON 响应合计为 64 MiB（在 finish/close 时释放），
避免慢客户端累积大进度快照。容量不足返回 `503 server_busy`，未发出的正文不扣同步额度。
错误响应使用独立且有界的 64 KiB 预留；该预留也耗尽时直接关闭连接。
