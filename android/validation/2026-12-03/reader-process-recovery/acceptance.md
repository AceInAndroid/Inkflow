# M6 阅读进程终止与冷开恢复验收（2026-12-03）

状态：最终 attempt3 在 API31 FullOcr、API34 Standard 模拟器均通过本报告限定的前台 force-stop 后冷开恢复验收。三项首轮复核问题已由主机故障注入与最终设备证据闭环，见 [复核记录](review.md)。这不放行完整测试套件或 C5/M6、M0–M7 整阶段。

## 范围与判定

在现有 `NativeReaderStabilityRunner` 隔离环境中使用 UUID 专属合成三章 EPUB。实际 ReaderScreen、原生分页、真实系统键事件及 CFI 保存链路保持生产实现。不开用户实书，不访问私网模型，不操作真机。此处使用该 runner 仅进行本项隔离验收；完整默认套件的 runner 修正、诊断与最终结果由主任务另行记录，不能从本项通过推导全套通过。

第一进程开启本机偏好 Beta，仅进行普通阅读与前后台往返，逐次核对 active handle、原始阅读 UUID、零 profile/action 记录、用量及传输 attempt 日志不变、已校准 loopback canary 零请求。检查点保持 Activity RESUMED、有焦点且句柄有效，由外部 host force-stop。

后续新进程以相同持久 fixture 冷开：章节/CFI/offset 精确匹配旧检查点，Beta 保持开启，真实新 reader UUID 不复用旧 UUID；继续翻页和前后台恢复，同样零请求/零采集。

这是**前台进程被终止后的冷启动开书恢复**，不覆盖 Android task 自动恢复 SavedState。前后台往返保留同 UUID，冷开新阅读生命周期使用新 UUID。每进程约十秒有效阅读，不代替两小时门禁，不宣称性能改善、真机生态通过或整阶段完成。

## 最终 attempt3 实测结果

最终判据来自 [API31 result.json](api31-attempt3/result.json)、[API34 result.json](api34-attempt3/result.json) 及对应 [API31 host 日志](host-api31-attempt3.log)、[API34 host 日志](host-api34-attempt3.log)。两份 result 均为 `status=passed`，且：

- `activeProcessStop=true`、`coldOpenNewReaderIdentity=true`、`exactAnchorRestored=true`；
- `betaEnabledPassiveCollection=0`、`modelRequests=0`、`ownedFixtureCleaned=true`；
- `taskSavedStateRestorationCovered=false`、`meetsTwoHourGate=false`。

| 最终证据 | API31 FullOcr | API34 Standard |
| --- | --- | --- |
| run UUID | `6dd0a72f-03c3-4cdf-b21b-2fc25abb1833` | `30c9a633-c8fa-4113-902b-9574b277ed49` |
| 终止前 → 冷开 PID | `32334 → 32615` | `487 → 1281` |
| 终止前 → 冷开 processStartTicks | `2260715 → 2262236` | `2261210 → 2262625` |
| 终止前 / 冷开翻页次数 | `16 / 18`（共 34） | `15 / 17`（共 32） |
| 终止前 / 冷开 activeReadingMs | `10461 / 10383`（共 20844 ms） | `10007 / 10496`（共 20503 ms） |
| 终止前 / 冷开前后台恢复 | `3 / 3`（共 6） | `3 / 3`（共 6） |
| 每阶段前向 / 后向跨章 | `2 / 1`、`2 / 1` | `1 / 1`、`1 / 1` |
| 首次 ready → 终止后重读心跳 | `1 → 3` | `1 → 3` |
| 终止检查点 chapter / offset | `1 / 353` | `0 / 1353` |

章节编号为报告中的零基索引。实际阅读 UUID：

- API31：`6c99eaf0-8e04-4aba-bb2c-f42f8886dbed` → `fa94d93e-5bcf-4993-bd31-44c1f3e0a702`。
- API34：`c28f580e-4496-491e-913e-7a7bab7274d9` → `94808ae9-671d-4d85-a98c-9e7e92d262c0`。

[API31 终止后检查点](api31-attempt3/stopped-checkpoint.json) 与 [冷开报告](api31-attempt3/after-recovery.json) 的旧 `checkpointAnchorDigest`、新 `expectedAnchorDigest` 和初始 `restoredAnchorDigest` 均为 `cdf3505e2b17f6ba4b5391848d2b43e1b6c1218ac85c5c414a722b6778e28c4d`；[API34 终止后检查点](api34-attempt3/stopped-checkpoint.json) 与 [冷开报告](api34-attempt3/after-recovery.json) 三值均为 `665abf8bb790ca58848f9abe6cd976596db4691c6b25a519805bfd1725d69b95`。设备初始页同时校验原章节、CFI 和 offset。冷开继续阅读后的 `checkpointAnchorDigest` 是新的末页检查点，不能拿来代替初始恢复锚点比较。

两份 [API31 boundary](api31-attempt3/boundary.json)、[API34 boundary](api34-attempt3/boundary.json) 均记录 `forceStopSucceeded=true`、`pidAbsent=true`、`activeCheckpointVerified=true`。host 在终止前核对旧 PID 仍存活，终止后重读最终报告并校验 ready 状态、同 PID/UUID/锚点、正且不回退的心跳及不超过 2000 ms 的时效；本轮实际心跳均由 1 增至 3。

两份 `active-stage.log` 的 `shortMsg=Process crashed.` / `INSTRUMENTATION_CODE: 0` 是 host 主动 force-stop 后的原始输出，保留为终止边界记录。后续 [API31 recovery-stage.log](api31-attempt3/recovery-stage.log)、[API34 recovery-stage.log](api34-attempt3/recovery-stage.log) 各为 `OK (1 test)`，耗时分别 14.02 s、14.2 s；这些 instrumentation 耗时不等于有效阅读时长。两阶段均有 `preferencesEnabled=true`、`passiveProfileUnchanged=true`、`usageUnchanged=true`、`canaryCalibrated=true`、`requestCount=0`。

## 复核闭环与保留的历史失败

首轮使用基线 `63946a3a` 生产包并单独重建测试包；两个旧 host 结果虽写 `passed`（34/33 次翻页、各 6 次前后台恢复，见 [summary-attempt1.json](summary-attempt1.json)），独立复核发现验收机制可误通过，故不作为最终验收。首轮四 APK 哈希、635 文件快照、当时测试/驱动源码及原始日志继续保留。

三项问题为：ready 后变 failed 时旧 host 仍可能采信首次快照；最终 hash 中断可能遗留 passed；finally 首次停止/等待异常可能跳过清理与结果落盘。修正版设备每 100 ms 重新验证 resumed/焦点/handle、零请求并原子写心跳，失败在 Activity 清理前落盘；host 终止后重读，最后 hash 与清理都完成才写 passed。取消记 `interrupted` 且退出 130；停止/等待/UUID 清理分别保护，停止失败禁止删除仍在使用的 fixture。同一 serial 复用既有长读 host 设备锁。

[host-regression-final.log](host-regression-final.log) 的 13/13 故障注入覆盖失败快照、过期/变更身份、末次 hash 中断、停止/等待/清理异常及 recovery 超时；[host-validator-selftest.log](host-validator-selftest.log) 新 host 判据 4/4、[existing-validator-selftest.log](existing-validator-selftest.log) 原长读判据 4/4。文档核对时重新运行这三组主机测试，均退出 0。它们是主机测试，不计为设备全套通过。

首次从仓库根错误调用不存在的 `./gradlew`，未进入构建，原始失败保留于 [build-invocation-failed.log](build-invocation-failed.log)；随后使用 `android/gradlew -p android` 构建测试 APK 成功（[build-tests.log](build-tests.log)）。attempt2 两 API 均 passed，是修正后的中间回归；其结果和哈希继续保留，最终依据为 attempt3 的实际安装哈希和本节原始结果。

## 最终构建归属与限制

[apks-attempt3.json](apks-attempt3.json) 指向冻结目录 `mystery-stable-reference-attempt3`，共用该轮最终构建；不能沿用首轮“生产包不变”的归属描述。[source-attempt3.sha256](source-attempt3.sha256) 含 638 文件，[driver-source.sha256](driver-source.sha256) 固定 host/测试脚本；本目录另存修正后的 [host](run_reader_process_recovery.py) 与 [故障注入测试](test_reader_process_recovery.py)。核对时这两个副本与工作树对应文件逐字一致，四个冻结 APK 的 SHA-256 均与 manifest、对应 result 一致。

| APK | 最终安装 SHA-256 |
| --- | --- |
| FullOcr app | `aabcd62b4463cb1b110ce7472c147387df6f515dfea65e6a331487fe281dd51a` |
| FullOcr androidTest | `40c9be51973117e89ec84779fd93a205d38d81c7195f70ce0b0c4678a5dcda3f` |
| Standard app | `6936e220628e141aa812ab6a9385eb01c9256cef38e62b028bfc6b0cc8344f0a` |
| Standard androidTest | `6e80d4e60a757ced7c204e8023d817280807c335ff8cb8e1ed5da9317681a10b` |

默认 opt-in 参数关闭；既有长读路径正常关闭 Activity，本次短测不改变两小时判据。所有清理仅限当前 run UUID fixture 与该 run [API31 ownership](api31-attempt3/ownership.json)、[API34 ownership](api34-attempt3/ownership.json) ledger 各列出的两个 bootstrap UUID；不清除应用数据，不删除用户源文件或偏好。

仍未证明：Android task SavedState 跨进程自动恢复及其 UUID 延续、两小时持续阅读门禁、真实跨书偏好采用、多设备 WebDAV 交换、真实模型格式质量、当前生产构建真机长读/锁屏/蓝牙/E-INK/折叠屏、同设备前后性能比较。完整默认套件另有 runner 修正和进行中的回归，本报告不宣称全绿或任何整阶段完成。
