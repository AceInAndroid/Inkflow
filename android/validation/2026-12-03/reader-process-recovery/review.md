# 独立复核记录

## 首轮发现（保留，不作为最终通过证据）

原只读复核限定新 host 及 `NativeReaderStabilityAcceptanceTest` 差异，不审查另一批小说生成变更。复核者运行新旧 host 自测，并用故障注入复现三项问题：

1. P1：ready 后设备报告变 failed、进程仍存活，旧 host 仍可输出 passed。
2. P2：最终 `installed_hashes` 抛 `KeyboardInterrupt`，旧 host 可能留下 passed 结果文件。
3. P2：finally 中首次 force-stop/等待异常，旧 host 跳过 UUID 清理及结果落盘。

删除边界、默认 opt-in 关闭及冷开与 SavedState/两小时的口径无额外问题。首轮源码、结果及原始日志保留；`api31-attempt1/result.json`、`api34-attempt1/result.json` 的旧 passed 不升级为最终验收。

## 修正后的证据闭环（2026-12-03）

本次闭环核对实际 host、设备检查点实现、冻结脚本副本、[最终 13 项主机故障注入](host-regression-final.log)、[新 host 四项判据](host-validator-selftest.log)、[旧长读四项判据](existing-validator-selftest.log)，以及双 API attempt3 的 result/checkpoint/boundary/recovery 日志。文档核对时三组主机测试也重新运行，均通过并退出 0；工作树 host 与测试脚本同本目录冻结副本逐字一致。

| 首轮问题 | 已核对的修正与回归 | 闭环状态 |
| --- | --- | --- |
| P1：ready 后失败仍误通过 | 设备每 100 ms 检查 active reader、焦点、RESUMED、零请求，失败在关闭 Activity 前原子落盘。host force-stop 后重新读最终报告，校验状态、PID/UUID/锚点与心跳时效（≤2000 ms，正且不回退）。故障注入 `test_ready_followed_by_failed_report_is_persisted_as_failure`、`test_stale_post_stop_heartbeat_is_persisted_as_failure`、`test_changed_post_stop_reader_identity_is_persisted_as_failure` 均通过。 | 本问题已闭环；两个最终设备检查点心跳均实际 `1 → 3`。 |
| P2：末次 hash 中断遗留 passed | 结果初始为 failed；validated 成功仅在最终 hash 和清理后发布。`test_keyboard_interrupt_at_final_hash_is_persisted_as_interrupted` 通过，中断落盘 `interrupted`、退出 130；`test_success_requires_final_hash_and_owned_cleanup` 通过。 | 本问题已闭环；attempt3 结果含最终安装哈希和成功清理。 |
| P2：停止/等待异常跳过结果落盘 | 停止、等待、run-owned 清理分别保护；失败记 failed，中断记 interrupted；停止失败禁止删仍活跃的 fixture，等待异常后仅终止本地 adb 客户端。故障注入覆盖 stop/wait 的异常、超时、中断，另含 owned cleanup 错误与 recovery 超时，均落盘非 passed。 | 本问题已闭环；失败保留 fixture 是保护行为，不记录成清理成功。 |

最终 [API31 result](api31-attempt3/result.json)、[API34 result](api34-attempt3/result.json) 均 passed：前台 force-stop、旧 PID 消失、进程标识改变、冷开精确锚点、新阅读 UUID、Beta 开启的普通阅读零采集/零请求、run-owned 清理成功。API31 共 34 次翻页、20844 ms 有效阅读；API34 共 32 次、20503 ms；各 6 次前后台恢复。两份 active-stage 日志的 `Process crashed.` 对应刻意 force-stop；两份 recovery-stage 日志各为 `OK (1 test)`。完整 UUID、锚点与四 APK 哈希见 [最终验收记录](acceptance.md)。

attempt2 双 API passed 保留为中间回归，最终以 attempt3 为准；构建入口错误、首轮误通过风险及其原始文件均未抹除。以上闭环限定这三项验收机制问题与所列主机/设备证据，不构成其他源码或完整默认套件的复核结论。

## 未放行的范围

最终 result 明确为 `taskSavedStateRestorationCovered=false`、`meetsTwoHourGate=false`。本项证明前台进程被终止后持久锚点的冷开恢复和新生命周期 UUID；Android task SavedState 自动恢复及同一生命周期 UUID 跨进程延续仍未证明。两小时门禁、真机长读/锁屏/蓝牙/E-INK/折叠屏、多设备交换及真实性能改善均未放行。

本报告中 `NativeReaderStabilityRunner` 的结果仅代表本项隔离验收。完整默认套件的 runner 修正与最终结果由主任务处理；本项三问题闭环不能推导完整套件全绿，也不完成 C5/M6 或 M0–M7。
