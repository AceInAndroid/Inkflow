# Inkflow implementation and validation — December 3, 2026

M0–M7 remains an active implementation goal. These are bounded results, not milestone completion. Previous integration/build/device evidence is in the [December 1 report](IMPLEMENTATION_2026-12-01.md).

## Real-book Anthropic recovery

The specified EPUB completed the explicitly resumed Anthropic whole-book task on the physical API 29 device: 63/63 checkpoints with integrity verified; 109 completed requests/transport attempts in this recovery attempt; 134 explicitly full-view materials and nine safe-view materials. The instrumentation test passed in 4,939.127 seconds and cleaned up its recovery fixture. The prior failures at 3/63 and 4/63 remain in the historical record. This proves recovery of a frozen authorized task; it does not establish first-attempt reliability, output quality, or accurate provider token accounting. Provider-reported inputTokens=109 is suspiciously small and is not an independently verified input count. [Safe report](validation/2026-12-03/book-generation/anthropic-resume-completed.json); [test log](validation/2026-12-03/book-generation/anthropic-resume-completed.log).

## Reader interaction regression

A new actual-touch test enables E-INK mode, long-presses a word, extends across two pages, retracts exactly to the original word, extends again, saves a highlight and reopens the database and reader. The API 34 standard test against baseline 87f53dba passed (1 test, 9.303 seconds). Exact quote/CFI are checked, along with zero AI HTTP calls, transport attempts and usage. The first test attempt failed because Android accessibility omitted canvas offsets; the revised test reads public Compose semantics as the existing harness does. This baseline result is distinct from validation of the pending M5 changes; physical E-INK and FullOcr remain unverified by that baseline run.

## M5 mystery lifecycle increment

ATLAS uses optional response-local IDs and explicit clue/event references to mysteries in the same response. Exact Evidence and the existing same-provider, one-correction rule remain mandatory. The action boundary maps references to stable artifact IDs and validates scopes, rather than inferring associations from names. Legacy arrays remain supported.

Reader decisions are separate versioned payload metadata: a narrative revelation never resolves a mystery automatically. Explicit confirmation resolves or reopens a read-visible mystery. The action revalidates the displayed material, actual persisted reading cursor and exact book quotation, preserves unknown payload fields, and rejects unknown decision/schema versions. Actions use the existing transaction/journal and 30-day conflict-safe undo. Undo writes a newer artifact timestamp so its restored state can supersede the already-synced abandoned state. Decision display is gated by both the captured progress and character position. The existing v22 table and ordinary artifact sync/ZIP path are reused.

Remaining M5 scope includes cross-response/cross-chapter generated associations and complete live-fiction quality acceptance. M6 native preference ingestion/context/UI and iOS/iPadOS parity remain open. Hardware narration/Bluetooth, physical E-INK/foldable, complete real WebDAV restore/multi-device acceptance, and other roadmap gates must not be counted as passed.

## Integrated validation and APKs

The final ID-mapping build passed shared core JVM **352/352**, and each Android flavor's JVM suite reported **303 passed, one opt-in skipped**, zero failures. Both app/test APK pairs built. Both strict lint XML reports contain zero errors and zero missing translations.

On API 31 FullOcr and API 34 Standard, **57/57** targeted instrumentation tests passed per device: 13 mystery action/codec/persistence/sync/ZIP contracts, 13 ATLAS parser/routing/correction tests, 16 existing generation tests, 14 completion regressions and the E-INK touch selection test. The four-language compact UI opt-in then passed **4/4** per device, at 360dp and 1.3 font scale. It exercises cancellation, explicit confirmation, reopen and the existing history undo buttons; exact saved position/source, unrelated artifacts and opaque payload remain unchanged, and the calibrated network canary/usage/session/task checks detect no model activity. [Safe counts](validation/2026-12-03/mystery/results.json) and per-device logs are retained alongside the earlier failed attempt.

The first integrated pass of the expanded 57-test set had one failure per device: a new guard incorrectly collapsed two distinct response-local mystery IDs with matching titles/quotes. The fix namespaces explicit response-local identities in the stable hash, preserves the legacy no-ID identity/dedup behavior, and checks persisted reference targets against their book/source/scope/schema before linking. The final 57-test runs passed. Earlier 53-test runs also passed before this added guard; they are not the final acceptance evidence.

APKs are installed on the test devices and copied outside Git to `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/mystery-reader/`, with `SHA256SUMS` and both test APKs:

- Standard app: `a056f4072bc99affcb2f9d34bf057ed25b52d934fe716d1915676908bea0628b`.
- FullOcr app: `bffa3b702700fcce51981ffce73d5357bf8eee014a92dcbb551321d576630072`.

The full default instrumentation suites are running separately; no result is claimed yet. A real Pixel 8 (API 37) two-hour reading run has started with this fixed Standard app/test pair and the specified private EPUB, using isolated storage, hardware page turns, exact source/anchor verification, background restores, a planned process boundary and model-call monitoring. Its run ID is `5fe05170-bb07-4762-9467-73e4bfb2c344`; completion has not yet been verified. The [post-build source/hash inventory](validation/2026-12-03/reader-stability-pixel8-2h/provenance.json) is retained; it is not an independently signed Gradle input manifest. Do not update this physical device's APK during the run.


## M6 preference foundations and reading regression follow-up

The native preference feature remains disabled for observation, candidate prompts, decision/reset writers, UI and prompt adoption. This batch establishes closed vocabulary, portable reset fences and a versioned operation register before those integration points can be enabled.

The shared vocabulary contains five keys and fourteen finite choices; arbitrary/instruction-bearing maps cannot become prompt hints. Four keys have fixed rendering hints; interruption tolerance grants no request or interruption authority. The pure versioned register separates operation revision from the decision's original timestamps and rejection expiry. Reset acknowledgement travels with a winning decision, preventing an old unacknowledged operation from resurrecting preferences. Undo proposals retain exact effective timestamps, including an already expired rejection. Unknown records remain opaque. The strict Android raw JSON bridge rejects duplicate keys, permissive literals/escapes, invalid Unicode, int64 overflow, excessive input and trailing tokens; it has no persistence or gateway caller.

Portable full snapshots now preserve exact versioned reset fences using the existing v22 tombstone table. They block all legacy rows for the same key, including future clocks, retain unknown entities, and fail transactionally when imported constraints/collation cannot represent the union safely. Explicit binary identity comparison and conflict-abort insertion prevent imported REPLACE/IGNORE rules from discarding barriers or future opaque records. Real SQLite tests cover bounds, rollback, source immutability and case-distinct retained decisions. Native atomic register/projection binding, durable observed revision ceilings, authenticated three-session collection, shared restore/writer serialization, global authorized actions/hash-safe undo, global delta sync and UI remain pending.

Fresh final verification:

- Shared core JVM: **379 passed**, zero failures/skips.
- Standard and FullOcr JVM suites: **303 passed, 1 opt-in skipped each**, zero failures.
- Both app/test APK pairs built; both strict lint reports contain **zero errors and zero MissingTranslation issues**.
- API 31 FullOcr and API 34 Standard: **88 passed, 1 opt-in skipped each** in the final 89-test SQLite/backup/register/lifecycle targetset. The skipped case requires explicitly supplied private EPUB input.
- Independent static review found no remaining actionable defect in the pure register and strict JSON bridge; it did not rerun device tests.

[Final counts and limitations](validation/2026-12-03/profile-reset/results.json), exact device logs, the build gate and [post-build source/APK hash inventory](validation/2026-12-03/profile-reset/provenance.json) are retained. The inventory is not an independently signed Gradle input manifest. Installable final APKs and SHA256SUMS are outside Git at `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/reader-preference-foundation/`:

- Standard: `ffded48d965254f172dc4e80ed1bb54474f3edfadd23f2fc49d4280408f9441e`.
- FullOcr: `c8921326226bbd44e44d9d4d03a9ad474a736cbf36443f91d5a3269b41339f4b`.

The initial full default suite on c5743a49 reported API 31 **390 passed/64 skipped/0 failed**, API 34 **389 passed/64 skipped/1 failed** (454 runner cases each). The API 34 failure timed out waiting for initial TXT middle-page restoration, before background transitions. Its isolated lifecycle rerun passed 4/1 skipped. Privacy-safe synthetic-fixture diagnostics were added while preserving the original predicate and timeout; a full intermediate diagnostic build rerun passed **400/64 skipped/0 failed per API** (464 cases). That intermediate APK was not hash-inventoried; later refinements are covered by the separate final 89-case set. The original failure is retained and **not claimed fixed**: see [full-suite evidence](validation/2026-12-03/default-instrumentation/results.json).

A preexisting four-second megabyte CSS identifier test also failed once during a gate. The preview policy now rejects impossible overlong function identifiers before allocating/lowercasing/hashing them; supported CSS functions and time limits are unchanged. Both 29-case preview policy suites and subsequent complete JVM gates passed; original failure XML/log are retained with the profile evidence.

The physical Pixel 8 two-hour run continues on the earlier frozen mystery-reader APK pair; this new APK was not installed on that device. Its completion remains pending, separate from the emulator and targeted results above.


## Native reading-session identity and restore serialization

The reader now owns one local saveable session UUID per explicit book opening, alongside the existing duration tracker. Background/resume, language changes and Activity recreation retain it; closing and reopening the same book produces a different identity without changing the saved EPUB CFI. Only a resumed runtime handle for the exact book is available to future authorized actions. A delayed old handle cannot revoke its replacement. This identity is not a chat ID or model-provided signal, never enters portable data, and does not collect preference evidence or grant write/request authority. The three-session test demonstrates that repeated foreground/restoration cycles cannot satisfy the candidate rule, while three distinct openings can; a ready candidate still supplies no confirmed value.

Whole-library export/restore/interrupted recovery now expose their existing process-wide reentrant monitor through `NativeLibraryMutationGate`. The critical-section bodies remain unchanged. A deterministic real SQLite/ZIP test stops restore after local profile capture and before live database replacement, proves a concurrent writer is blocked, then verifies it observes the replacement and its later preference write survives. Separate checks cover cross-manager exclusion, nesting and release after exceptions. Future profile writers must acquire this same gate; unrelated writers are not automatically covered.

The final 110-case device set passed on both emulators: API 31 FullOcr **107 passed/3 skipped**, API 34 Standard **109 passed/1 skipped**, zero failures. Skips are the explicitly supplied private-EPUB case and, on API 31, two API 33 LocaleManager cases. It includes the new eight session tests, four concurrency tests, reading statistics, exact-position EPUB/TXT/background/recreation and four-language/no-model regressions, alongside the prior portable/backup/register tests. Shared core remains **379 passed**; each flavor JVM suite **303 passed/1 skipped**; app/test APKs built and strict lint reports contain zero errors/missing translations. Independent static review found no actionable lifecycle/concurrency issue; it did not independently execute tests.

The first 110-case run failed one newly extended test on each API: after returning to the already-open Library, the test helper selected the same-named nonclickable page heading rather than navigation. The correction reuses the observed Library state for reopening, preserves initial navigation and timeout predicates, and adds explicit language-session identity assertions. The entire same targetset passed afterward. Both original failures and final results are retained in [session/gate evidence](validation/2026-12-03/reader-session-gate/results.json).

The final frozen APK pair and test APKs are at `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/reader-session-gate/`, with SHA256SUMS and a [post-build source/hash inventory](validation/2026-12-03/reader-session-gate/provenance.json):

- Standard app: `49f1915f6f36715ceb69b9434bd651d1b469c48ae650420d727ed3369c70077b`.
- FullOcr app: `ef446f70b8928d0c0dab9814e8da8c66076d10853d057f2d22777c73c870c059`.

Actual Android process-death restoration of the new session identity is not yet exercised; SavedState Activity recreation is the current device evidence. Native profile collection/writers, register-to-projection persistence, global actions/undo/sync and prompt adoption/UI remain disabled or pending. Pixel8 continues the separate two-hour run on the earlier frozen mystery-reader batch: stage 0 passed with **3,600,735 ms active reading, 2,671 turns, 143 forward/139 backward chapter crossings, 59 background restores, zero requests**, and unchanged usage. Stage 1 is running after the process boundary; no two-hour completion is claimed.


## M7 real Files picker acceptance and remaining hardware coverage

The isolated iPad(A16) and iPhone17 simulators on iOS26.4(23E244) each passed **2/2** real local Files picker tests: the original single-page TXT and a new 30,500-byte deterministic multipage TXT. The latter uses two actual Next actions, closes the reader, terminates/relaunches the app and reopens the library book. Exact page text and position restore at **3/14, UTF-16 offset4656** on iPad and **3/40, offset1565** on iPhone. Read-only index/source inspection independently verifies the nonzero offset and exact visible source slice. This is source-only native UI acceptance and does not prove SharedCore linkage or full M7 parity. [Complete report, failures, hashes and uncovered scope](../ios-native/validation/2026-12-03/picker-multipage/acceptance.md) are retained in the independent iOS commit `4221935c`.

The first two-destination invocation stopped before iPhone execution because its fresh Files provider had no storage directory. Only the isolated Files app was launched to initialize it, then the identical compiled tests passed on iPhone. The final script adds a missing-directory diagnostic, verified through six control-flow/cleanup probes; this guard-only final revision was not rerun through a full two-device UI invocation. Owned provider fixtures were removed and both isolated simulators shut down. Earlier iPad single-page failures also remain recorded.

A fresh physical Vivo TTS attempt did not run: the device was already occupied by an unrelated installation awaiting system identity verification. Our pending host upgrade was canceled, without operating that other installation or changing verification settings. Real TTS playback/lockscreen/Bluetooth acceptance remains open. The Pixel8 reading run is reserved and was not interrupted for narration tests.


## M6 atomic preference state and portable transport increment

The native v22 row now has a bounded atomic binding for the complete operation register, durable observed counter, optional local candidate and every derived SQLite column. Whole-database ZIP/full-WebDAV snapshot paths reconstruct evidence-free committed/reset state; candidate-only state and local witnesses are removed. Staged restore merges complete registers without lowering losing counters, upgrading opaque legacy values or renewing original rejection expiry. Deterministic legacy reset acknowledgement prevents stale decisions from reviving a reset. No schema, backup version, dependency, provider pipeline or production reader interaction changed.

Shared core now passes **393/393**; Standard and FullOcr JVM each **303 passed/1 skipped**. API 31 FullOcr and API 34 Standard each pass the **59-case** state/transport target (44 new Android tests plus 15 existing bridge tests), with zero skips/failures. Both app/test APK pairs build; both strict lint reports have zero errors and missing translations. The iOS simulator framework also compiles/links successfully; no fresh iOS runtime tests are implied.

The complete default suite is **not fully green**: API 31 has **477 passed/64 conditional skips/one failure** in 456.890 seconds, while API 34 has **478 passed/64 skips/zero failures** in 472.026 seconds. API 31 timed out waiting for the library search field in `epubBackwardBodyEdgeTapOpensPreviousChapterLastPageAndRestoresCfi`; the preceding TXT background restore and the API 34 EPUB counterpart passed. No production fix or cause is claimed. Original failure logs remain; follow-up diagnosis cannot erase this result. Initial compile/assertion failures and the fixed witness JSON suffix bypass are also retained.

[Complete acceptance, limitations and reproduction](validation/2026-12-03/preference-state/acceptance.md), [scalar results and exact skipped tests](validation/2026-12-03/preference-state/results.json) and [post-build source/APK inventory](validation/2026-12-03/preference-state/provenance.json). Frozen APKs: `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/preference-state/`. Standard hash `abc1acbd7318de3945c1affb4b88014419d216dfec6e5bb7cdf615dde2259104`; FullOcr hash `39ce53d87dbf7e08fc1074b19e5ebd774feff50e93dafa4493c688b1aa013df0`.

Native collection, authorized profile writers/global history/30-day undo, incremental global delta, gateway adoption/audit and UI remain pending. The independent Pixel8 long-read run remains on the earlier c5743a49 pair and has not been interrupted or counted as this build's evidence. M0–M7 overall release gates remain open.


## API31 阅读入口超时诊断跟进（2026-12-03）

在同一生产 FullOcr APK 上，只给阅读生命周期测试增加失败时的有界、白名单可访问性与 Activity 状态快照；导航、断言、超时和正常路径保持不变。TXT 后台恢复→EPUB 反向跨章顺序复现 **2/2 通过（56.362s）**，完整默认重跑 **478 通过/64 条件跳过/零失败（447.196s，共542项）**。两个 flavor 测试 APK 与严格 lint 通过，API31 实装哈希与冻结包一致。API34 本轮只编译/lint，未重跑诊断包。

原失败没有复现，**根因仍未查明，不能称为修复，也不关闭原回归放行门禁**。初始失败日志保留；缓存节点假说仍待新现场证据。详见 [诊断验收](validation/2026-12-03/reader-navigation-diagnostics/acceptance.md)。


## Pixel8 真机两小时连续阅读完成（2026-12-03）

冻结 **c5743a49 Standard** 在 Pixel8 / Android17 / API37 上完成两段有效阅读 **7,200,925ms、5,353次翻页、284次正向/282次反向跨章、118次前后台恢复及1次真实进程终止后的精确锚点恢复**。校准的模型请求探针为零、用量不变，退出历史中崩溃/ANR均为零。236份内存样本的峰值PSS为 **336.25MiB**，native heap为38.60MiB；既定门槛1024MiB，不作无泄漏或前后性能改善结论。

范围是指定《纳瓦尔宝典》的7章区域及实际阅读键导航，不代表66章遍历、人工触摸或TTS验证。主机最终验证再次通过；605项冻结源码哈希均与c5743a49对应。完成后已核验并清理测试专有目录和私有输入副本，保留用户原书、书库和偏好。**该门禁只归属c5743a49，后续偏好/会话构建不继承结果**；M0–M7整阶段仍未放行。详见 [完整验收](validation/2026-12-03/reader-stability-pixel8-2h/acceptance.md)。


## M6 全局偏好动作与真机语音跟进（2026-12-03）

内部偏好确认/拒绝/重置、全局历史与30天冲突安全撤销已接入既有 NativeReadingActions 日志、事务与恢复锁。使用v22表、null book_id和闭合值域；显式授权与完整状态/重置屏障 expectation 缺一不可。撤销生成更高版本，保留原拒绝到期时间，不删除状态或回退counter；未知/旧不透明数据拒绝隐式升级。22项新增SQLite及85项相关回归在API31 FullOcr、API34 Standard均 **107/107** 通过。core393、两个flavor JVM各303通过/1跳过，四APK及严格lint通过、零缺译。完整默认套件仍在执行，结果另列；已有API31阅读入口超时不由定向通过解释。详见[动作验收](validation/2026-12-03/preference-actions/acceptance.md)。

Pixel8真实系统TTS原始回调3/3通过。原媒体套件4通过/1条件跳过/1失败，冻结源行号确认失败发生在首次等待PAUSED，尚未发Resume；此前进度描述已更正。启动PREPARING通知第一个按钮是Stop，原测试只等标题便按索引点击，存在明确测试就绪缺陷；原失败实际动作未记录，不能作确定归因。原包单项及6项重跑通过；增加失败时的有界状态/动作诊断后，新组合包 **8通过/1条件跳过/零失败**，未放宽断言或超时。原失败保留，锁屏/实体Bluetooth仍未验证。详见[真机语音验收](validation/2026-12-03/tts-pixel8/acceptance.md)。

偏好采集/Beta开关、UI授权接线、global delta及gateway采用审计仍待实现；本批后端分项通过不代表M6或M0–M7整体交付。


## 媒体通知测试就绪语义修正（2026-12-03）

测试现在等待预期通知状态及完整按钮布局，并从同一快照发命令，避免把PREPARING的Stop误当Pause。新增真机回归实际验证“准备中仅Stop→显式播放出现Pause/Stop→旧准备中按钮确实停止播放”。Pixel8/API37 Standard **9通过/1条件跳过/零失败（16.746s）**；两个flavor测试APK及严格lint通过，生产APK、Narrator与Service字节未改。播放状态10s等待不变，初始通知仍5s，暂停/恢复的异步通知发布各新增5s就绪检查。原始失败及其未知实际动作保留，确定修正的是测试假设，不能据此宣称播放器根因已修复；锁屏和实体蓝牙仍缺。详见[就绪回归](validation/2026-12-03/tts-readiness/acceptance.md)。


## 偏好动作批次完整564项回归完成（2026-12-03）

冻结d88a1f61组合包的API31 FullOcr为 **500通过/64条件跳过/零失败（436.909s）**；API34 Standard为 **499通过/64跳过/1失败（444.706s）**。API34 TXT生命周期用例在初次开书等待中间页节点时超时，尚未进入后台步骤；持久章节1、offset11445、progress0.49999271911813964均正确，缓存UI摘要有书名无页节点。实际渲染异常与可访问性缓存假说尚未区分，**整包门禁保持开放**。不是此前API31书架搜索超时的同一次失败；两份原始失败均保留。最新TTS就绪测试变更不计入这套564项的源版本。完整记录见[动作验收](validation/2026-12-03/preference-actions/acceptance.md)。


## 全局偏好增量同步与阅读加载快照修复（2026-12-03）

现有 WebDAV runner 新增独立全局偏好分支，空书库也执行；复用 v22 表、版本寄存器、重置屏障与现有 ETag 协议。候选、会话证据和动作快照不外发；捕获和整包合并先取共享库锁再解析数据库句柄，事务写入显式 CONFLICT_ABORT。旧普通值不自动版本化，未知隐私布局拒绝导出/合并。ReaderScreen 固定组合时的加载输入并在挂起后校验，阻止旧加载消耗新锚点；这是可达源码竞态修复，不据此推定历史全部超时根因。

冻结组合包 API31 FullOcr 与 API34 Standard 的同步定向测试各 **43/43**，阅读定向各 **10通过/1条件跳过**。完整597项：API31 **531通过/65跳过/1失败（448.078s）**；API34 **532通过/65跳过/零失败（462.808s）**。API31首次正文等待失败发生在任何翻页键之前，截图有目标正文，缓存树仍是spinner而下一次读取出现正文；缓存与超时后完成尚不能确证区分，完整门禁保持开放。626项冻结源码复核一致，core393、每flavor JVM303通过/1跳过、四APK及严格lint成功；每flavor136条lint警告、零缺译，无新增豁免。

保留中间不完整测试源码编译失败、原始整包失败和历史现场。当前未执行真机WebDAV、最新构建两小时阅读、锁屏/蓝牙/E-INK/iOS验收；偏好采集、UI授权和gateway采用仍待完成。详见[本批验收](validation/2026-12-03/preference-delta-reader-load/acceptance.md)。


## M6：显式阅读偏好、私有开关与每次请求采用审计

本机默认关闭的阅读偏好接入现有AI设置Dialog，提供解释详略明确确认、拒绝、恢复默认和带日期的全局历史/30天冲突安全撤销。设置和阅读面板转交已有BookStore，无额外数据库。四语新增各37键；纵向按钮与摘要随字号换行。

唯一AiContextAssembler只为已授权reading.chat/explain读取已确认闭合词表投影。每次尝试重读本机开关及决定，PreparedAiRequest固定实际采用键；私有attempt journal仅存这些键，旧记录兼容为空。candidate/拒绝/reset/未知值不进入提示词；翻译、生成和普通阅读排除。没有行为观察采集器。

最终attempt4：core401通过；两flavor JVM各303通过/1已有跳过；四APK构建成功；两flavor严格lint各零错误/零缺译/137警告，未新增豁免（新增1条UseKtx建议）。API31 FullOcr和API34 Standard偏好/真实网关/同步各98通过，专用runner的实际UI各7通过（含四语1.8倍字号），阅读定向各10通过/1条件跳过。完整625项分别553通过/72条件跳过/零失败，耗时460.217s和479.803s。630个冻结源码/资源哈希一致，安装后的APK哈希已核对。

原始测试宿主失败完整保留：ActivityResultRegistryOwner、Dialog使用真实Context导致隔离存储不一致、单向滚动及附着窗口recreate。最终UI使用隔离Application的真实偏好/生产语言控制器、原预算内双向滚动，并把持久化用例明确改为关闭重开Activity；不将它冒称为configuration recreation/进程死亡测试。阅读音量键仅加强刷新和有界初始诊断，100次poll/100ms sleep及原断言不变，不证明历史超时仅由缓存导致。

[验收与可安装APK定位](validation/2026-12-03/preference-adoption/acceptance.md)包含精确case、命令、全部尝试、源码/APK SHA、截图与未覆盖项。本批未访问局域网模型，未进行此构建真机长读/锁屏/Bluetooth/多设备实时同步；M6与M0–M7整体目标继续进行。


## M7增量：iOS系统外部TXT与阅读保护

系统Files Share交付TXT复用既有导入队列；收件时申请安全访问，消费/取消后释放；同批取消不丢弃后来独立交付。结果不自动开书。修复真实iPad测试发现的新窗口遮挡原阅读器，源plist、三套构建设置和生成脚本统一单scene。

最终Foundation76/76（新增9项），source-only app/XCTest编译链接通过；iPhone/iPad外部交付各1/1、原系统选择器各2/2通过，均零失败/跳过。均包含真实翻至第3页、进程终止重开后的同页文本；外部交付另覆盖阅读中收第二本和重复导入。十轮尝试的失败/中止记录保留，两个合成专用模拟器已关闭，未读用户实书或访问私网模型。此增量不等于SharedCore运行或M7全量对齐，见[iOS验收](../ios-native/validation/2026-12-03/external-txt/acceptance.md)。


## M6增量：显式格式发送与三会话候选

阅读器新增“仅本次回答：列表/连贯段落”，选择、草稿、面板开关和普通阅读零请求。格式只在主动发送时进入注册AiRequest；网关第一次路由/preflight/上下文组装通过后签发一次accepted能力，本机默认关闭开关及活动book/reader UUID同时满足才写入本地观察。重试不重复采集，同会话更换聊天不累加；三会话同值只生成候选，用户另行确认才成为跨书提示，拒绝90天后须重新积累。普通格式选择不改变已有confirmed，全局单次覆盖会从本次采用审计中排除被覆盖键。

候选与撤销日志继续复用v22和既有授权动作/冲突安全撤销；不存问题、回答或书籍正文，不进入便携同步。修复本地profile日志无界增长：仅四类已知全局本机journal按created_at/rowid保留最近200条，权威寄存器/重置屏障、未知/远端/其他领域不受裁剪。AI设置增加候选格式的确认入口，格式按钮可换行，中英日韩各新增7键（总961键一致）。

共享core408通过；两flavor JVM各303通过/1既有跳过；四APK构建成功；严格lint各零错误/零缺译/137Warning、5Hint，无新增豁免。新观察/动作定向49通过，实际ReaderScreen/Sheet六项与真实设置七项设备UI均有通过记录，含四语1.8倍字号。最终默认回归、安装/源码SHA和所有历史失败详见[完整验收](validation/2026-12-03/preference-observation/acceptance.md)。

保留API31初版UI节点查询失败、API34主包来源不匹配以及修正安装后完整套件两项阅读失败。最后仅在这两类测试的现有查询中清缓存/refresh，未延长15秒/200次等待预算，未降低位置和选区断言；双API定向各8通过/1额外授权条件跳过。实际recreate同UUID、退出经书架重开新UUID及CFI恢复已在生命周期用例通过；真实进程死亡、三实际会话→候选批准→后续采用的完整UI、并发setter及多设备外部生态仍有缺口。本批只交付有限增量，M6与M0–M7继续进行。


本批attempt3完整默认回归最终通过：API31 FullOcr **573通过/78条件跳过/零失败，480.068s**；API34 Standard **573通过/78条件跳过/零失败，526.941s**，各651case。635源码/资源及四个实际安装APK哈希核对一致。两台的通过均包含先前失败的EPUB末页/CFI重建与TXT生词用例；它们不能反推全部历史失败根因。未将条件跳过视作通过。


## M6：三次真实阅读会话到确认采用的UI闭环

新增显式启用的真实UI用例：生产ReaderScreen退出/测试宿主重入，四个不同真实UUID；前三次主动选择列表发送只形成候选，经真实设置标签与批准弹窗确认后，第四次不选单次格式的请求在实际loopback提示词与attempt采用审计中使用outputStructure。每次新回答持久化、Send恢复/Stop消失后才退出；最终恰为三observe加一confirm，设置与退出不额外发请求。宿主按钮不等同完整书架导航，未测试进程死亡或真实模型质量。

中英日韩确认文案区分本次确认与显式格式观察；四语各961键与占位符一致，新增1.8倍字号确认正文可达检查和截图。两版本主APK重新构建，严格lint各零错误/零缺译、137Warning/5Hint，无新增豁免；JVM任务因生产Kotlin/测试输入未变为UP-TO-DATE，不声称新执行基线结果。

首轮双API相关UI各13通过/1失败，失败在新助手切换标签后只向前滚动无法找到上方摘要。复用既有双向滚动策略，保持原15秒与全部断言；修正后新链路定向API34 1/1（29.893s）、API31 1/1（26.320s）通过。完整日志、失败源码patch、两轮APK/SHA、完整相关UI结果及未覆盖项见[本批验收](validation/2026-12-03/preference-promotion/acceptance.md)。生产Kotlin没有改变，不把基线651项完整结果移到本次资源/测试快照。

本批最终相关UI回归：API31 FullOcr **14/14通过，158.446s**，API34 Standard **14/14通过，184.603s**，均零失败/跳过，原始日志正常结束。635源/资源哈希复验全部一致；人工抽查中英日韩各一份大字号确认画面，段落及操作按钮可见。未重新执行默认651项回归；其结果仍归属上一批源码快照。


## M5：已读范围内的显式稳定悬念引用

新增 `existingMysteryRefs` 版本化稳定ID，与单次响应内部ID分离。目录限制为任务授权章节、真实已读位置以及同书/作品/故事弧的交集；原文Evidence验证、注册网关preflight和写入事务再次验证后，原ID进入既有mysteryIds、投影及30天撤销链路。没有新表或独立Provider路径。全书生成授权不扩大本次目录的已读目标范围。

core新执行411通过、零跳过；两个flavor JVM各303通过/1既有跳过；两主包/两测试包构建成功；严格lint各零错误、零缺译、137Warning/5Hint，无新增豁免。四种语言资源重新逐文件核对，各961键、占位符一致。新增共享核心的iOS arm64 simulator framework以enableIos构建链接成功；未计为iOS应用运行验收。

最终专项双API各35/35通过（API31 24.106s、API34 31.086s），包含生成引用18项、动作13项、四语紧凑UI4项。新跨响应测试使用注入executor与真实校验/SQLite/投影/撤销，不冒充真实HTTP或模型质量。首轮不合法测试状态、API34过早删除测试Application目录造成崩溃，均保留原始证据并修正fixture后复测。完整默认回归首次命令误用了隔离阅读runner，只结束4项、2通过/2失败并崩溃；保留日志，正确默认runner下这4项双API通过，完整套件结果随后记录。[本批完整验收](validation/2026-12-03/mystery-stable-reference/acceptance.md)保留来源与限制；M5不据此放行。

## M6：前台阅读进程终止后的冷开恢复

新增模拟器专用host驱动与UUID隔离合成EPUB；真实ReaderScreen、键事件和CFI保存链路覆盖进程存活时前后台保持UUID，以及前台force-stop后的新进程/新UUID冷开精确位置。Beta开启的普通阅读保持profile/action/usage/attempt不变，已校准loopback零请求。最终attempt3双API通过，详细计数/心跳及锚点证明见[进程恢复验收](validation/2026-12-03/reader-process-recovery/acceptance.md)。

host只在末次安装包哈希和所属临时文件清理完成后发布成功；终止后重新读心跳与失败状态，验证时效不超过2秒。取消、停止失败、等待失败、清理失败等13项完整编排故障注入回归通过。首轮host可能接受陈旧ready、取消留下passed或清理异常不落盘，均被独立复核发现并修正；首轮“通过”仅保留为历史，最终结论来自修正版。此为显式冷启动开书，不等同Android task SavedState恢复，也不代替当前构建两小时稳定性、真实跨书采用、多设备交换或真机语音生态门禁。


本批默认runner最终657项：API34 Standard **578通过/79条件跳过/零失败，505.325s**；API31 FullOcr **577通过/79条件跳过/1失败，493.955s**。API31在首次切书架后未找到Search books，尚未进入远端进度提示断言；同包未改配置单项重放1/1通过（2.771s），没有原失败时树/窗口证据，缓存与导航时序等根因未确证。未改helper或扩大等待，不把重放通过当作完整套件绿灯；原始失败与逐case结果保留。638项源码/资源与四个实际安装APK复核一致。M5/M6功能按专项结论交付，API31完整门禁及整阶段仍开放。


## M7 共享 Skill 平台边界与当前 Android 完整回归（2026-12-03）

共享 `InkflowCoreApi` 新增不可变配置、复用 codec 的预览/合并/导出与 Swift 抛错边界；准备请求绑定完整 Skill 定义，执行前拒绝缺失或变化的 gateway 定义。唯一 gateway、授权和普通阅读零调用边界保留，未增加 Android 生产请求路径。core417/417、device/simulator XCFramework 构建成功；每 flavor JVM303通过/1既有跳过，两个生产 APK/测试 APK及严格 lint 成功，均零缺译（每 flavor137 warning/5 hint）。

为此前首次切书架未找到搜索框的间歇失败，仅增加失败前的有界控件/动作诊断，未改查询、超时、点击、缓存、断言或数据库行为。当前冻结构建的默认657项，API31 FullOcr与API34 Standard均 **578通过/79条件跳过/零失败**（668.717s/714.4s）；单项各1/1通过。四个安装包 SHA 与构建一致。原失败根因仍未知，不能称为已修复。证据见[当前回归验收](validation/2026-12-03/progress-offer-diagnostics/acceptance.md)。

iOS 本机 Skill 界面正在独立验收；此核心增量不代表 M7 或 M0—M7 整体完成。当前构建长读、真机生态、多设备及 iOS 功能对齐的未覆盖项继续保留。


## M7 iOS 本机 Skill 管理增量（2026-12-03）

本机粘贴 JSON/Markdown、完整预览/确认、同 ID 副本、原子保存、JSON/Markdown 导出及配置后的本地请求准备已接入；损坏/未来/超限存储保留。四语内置展示名使用稳定 ID，自定义内容不翻译；不发模型请求。真实 SharedCore 的 iPhone/iPad 定向 XCTest 各18/18，source-only拒绝边界1/1；UI最终四语操作链路两设备各4/4，零失败。截图核对发现根视图请求的 accessibility3 未确证传入弹窗，因此真实系统大字号不计通过。保存失败的磁盘事件及此前 UI 驱动失败全部保留。Files/WiFi、持久绑定、备份同步、provider发送/任务及完整平台对齐继续待实现。详见[本批验收](../ios-native/validation/2026-12-03/custom-skills/acceptance.md)。不放行 M7 或 M0—M7 整体。
