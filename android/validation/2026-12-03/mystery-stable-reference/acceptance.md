# M5 显式稳定悬念引用（2026-12-03）

状态：功能与定向回归通过；完整默认657项API34零失败，API31保留一项首次书架搜索未找到的UI失败。未改包单项重放通过，根因仍未确证。M5/M0–M7整阶段仍未放行。

基线63946a3a。新增跨响应/跨章节的显式稳定悬念引用；目录仅含本任务授权章节与实际已读范围、同book/work/arc的已验证active悬念。它复用现有registered gateway/context、单调度器、Evidence、NativeReadingActions事务/撤销和MysteryThreadProjector，没有新增表、Provider或自动阅读请求。

## 接口与验收范围

`existingMysteryRefs: [{"version":1,"id":"original-artifact-id"}]` 与同响应mysteryIds分开验证。最多12个合并目标，目录最多12项/3200字符；无匹配标题猜测，不创建替代悬念。目录进入上下文前与动作事务写入前均重校验任务/来源/当前范围。原ID持久化为既有mysteryIds，引用目标不被重写，沿用现有undo/ZIP/增量格式。

未知ID/版本/schema、跨书、过期状态/引文、修改后的目标/任务、缺授权、暂停任务均失败关闭；失败不推进checkpoint。旧无版本任务继续READ_BOUNDARY；未知payload保留，不补造来源hash/授权。普通翻页和面板操作无新增模型入口。

新跨响应设备用例通过注入executor模拟两次模型结果，实际调用validator/assembler/actions、v22持久化、可见性投影与30天撤销。它不是实际HTTP传输测试；不把用例名称中的Gateway解释为已触发真实网关/网络。真实模型语义质量、未读悬念目标关联、并发调度压力与完整小说闭环仍缺。

## 主机与构建

- core全量411通过、零失败/跳过；其中新增稳定引用3项，既有projector3项定向也通过。
- 两flavor JVM各303通过/1既有跳过/零失败，任务新执行，未使用旧XML替代当前运行。
- 两主APK及两测试APK成功，严格lint各零错误/零MissingTranslation、137Warning/5Hint，无新增豁免。
- 本批没有改翻译资源；仍为中英日韩各961键与占位符一致。严格lint已重新执行。
- 新共享core的iOS simulator arm64框架链接成功。最初未带`-PenableIos=true`导致task不存在，错误与正确重跑日志均保留；不是iOS功能运行验收。

`host-results.json`、`source-attempt*.sha256`、APK及实际安装清单记录构建来源。最终attempt3冻结638项源码/资源，两主APK未因后续测试修正改变。可安装APK目录：`/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/mystery-stable-reference-attempt3/`。

## 原始失败与修正

1. attempt1：双API各30通过/4条件跳过/1失败（35case）。新增stale测试写入v22不接受的status=deleted，在到达业务断言前触发CHECK约束。改为同属非active且合法的retracted；不改生产代码或拒绝断言，初版测试源码与日志保留。
2. attempt2显式开启四语UI：API31 **35/35，20.675s**；API34在英文UI开始时崩溃，32通过/1失败，仅33case结束，没有完整结束标记。原始stack证明测试用例清理了仍被runner Application持有的bootstrap目录；后续配置回调试图写ledger时ENOENT。此目录是测试context，不是生产用户文件路径。
3. 只调整四语UI fixture清理：每用例私有目录与合成偏好仍删除；保留活Application所持bootstrap目录。未修改生产、语言、字号、360dp viewport或任何业务等待/断言。保留初版UI源码和API34原始crash buffer（含历史记录，须按目标PID32285判断本次）。

## 最终定向设备结果

| 环境 | 通过 | 条件跳过 | 失败 | 时长 |
|---|---:|---:|---:|---:|
| emulator-5556 / API31 / FullOcr | 35 | 0 | 0 | 24.106s |
| emulator-5554 / API34 / Standard | 35 | 0 | 0 | 31.086s |

包含18项生成引用、13项悬念动作及4项中英日韩紧凑确认/撤销UI；以日志case列表为准。两份原始日志均正常结束`OK (35 tests)`。同一attempt3包的前台进程终止/冷开恢复也通过，见[独立报告](../reader-process-recovery/acceptance.md)。完整默认回归结果见下节；不能用这些定向通过覆盖此前失败记录。

独立只读复核未发现新增明确阻断问题，范围及限制见`review.md`。


## 默认套件runner误用与纠正

完整默认attempt3命令误用了`NativeReaderStabilityRunner`。该runner要求每个Activity由专属mount接管且使用隔离Application，不能用于一般书架测试；两API均只结束4项（2通过/2失败）并在书架分组Activity创建时崩溃。另一个失败是书籍删除用例，在该不兼容context下测试文件与store路径不一致。此执行不属于有效完整回归，原始日志/解析JSON保留，不计通过。

不修改生产或测试断言，改用项目默认`androidx.test.runner.AndroidJUnitRunner`后，原4项两API均完整通过（API31 7.507s、API34 7.374s）。同一attempt3冻结包随后以默认runner执行657项完整回归，最终结果见下节。正确命令和退出状态另行落盘，避免将runner启动成功当作套件成功。


## 最终默认套件 attempt4 与保留的API31问题

| 环境 | 通过 | 条件跳过 | 失败 | 结束case数 | 时长 |
| --- | ---: | ---: | ---: | ---: | ---: |
| API31 FullOcr | 577 | 79 | 1 | 657 | 493.955s |
| API34 Standard | 578 | 79 | 0 | 657 | 505.325s |

均使用默认runner，完整结束；API31正常输出`FAILURES!!!`，不能因最终instrumentation code=-1或ADB退出0视为通过。原始日志、逐case解析与command-results均保留。79项条件跳过不计通过。

API31唯一失败为`NativeProgressOfferUiTest.readerOffersRemotePositionWithoutMovingUntilConfirmed`第75行：首次点击Library后未找到Search books；尚未开书或测试远端进度提示。原日志无失败时截图、焦点或新旧无障碍树，无法区分缓存、启动导航时序与实际UI状态。只读检查发现旧helper遍历缓存节点、未要求visible/enabled且点击返回true不验证导航；这是潜在弱点，不能作为已证明根因。

同包、同默认runner不改源码/设置/安装状态单项重放**1/1通过，2.771s**，见`progress-offer-api31-unchanged-replay.log/json`。重放覆盖实际远端提示/保持当前位置/退出重开/明确跳转全部原断言；不将此结果改写为完整套件通过，不通过延长等待或降低断言掩盖失败。后续须在失败时保留Activity、截图/窗口与cached/fresh节点诊断，当前API31完整门禁保持开放。

`final-provenance.json`复核638个冻结源码/资源、四个本地APK与两设备各两已安装包；无差异。四语言逐XML资源键/格式比较见`translations.json`。本次没有操作真机、用户实书或私网模型。
