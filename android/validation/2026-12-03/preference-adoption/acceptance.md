# M6 显式阅读偏好与 AI 采用审计验收（2026-12-03）

本批实现“本机开启 → 明确确认解释详略 → 下一次主动问书/解释采用 → 每次尝试记录采用键 → 重置/冲突安全撤销”。两台模拟器的偏好/同步/网关98项、实际设置界面7项、阅读定向10通过/1条件跳过均通过。**两API完整默认套件各625项均已完成：553通过、72条件跳过、0失败。** 这只关闭本冻结包的默认回归分项；专用/外部验收仍有缺口，C5/M6整阶段不放行。

本批没有行为观察写入器；三次真实阅读会话的行为推断与候选建议界面仍待实现。此次仅使用合成数据及loopback服务器，没有访问用户的局域网模型、发送私人书籍内容或使用真实API凭据。

## 实现与不变量

- 现有设置页和阅读AI面板的AI设置入口共用原BookStore。设备私有开关默认关闭，不进入ZIP/WebDAV；关闭保留已确认选择，导入/同步不会开启它。损坏或未知画像也不能阻止关掉开关。
- 解释详略提供简洁/适中/详细；每次保存均有明确确认，取消不写库。拒绝、恢复默认、全局操作历史与30天撤销复用NativeReadingActions，不新增数据库表或请求入口。日期使用当前界面语言，时区和12/24小时制沿用设备。
- 显示快照含reset fence，旧快照不能覆盖并发同步或决定。已过拒绝期后的新candidate优先显示；candidate仍不进入提示词。导入额外UNIQUE约束时使用CONFLICT_ABORT，避免SQLite默认REPLACE误删其他键。
- 唯一AiContextAssembler仅为已授权的reading.chat/reading.explain读取受信任的typed投影；generation授权、翻译及其他workload排除。每次transport attempt重新读取开关/状态，429重试后不会沿用失效选择。来源、剧透、路由与显式发送要求保持原有校验。
- PreparedAiRequest捕获本次真正采用的键。开始/成功/失败/取消的attempt观察使用同一脱离可变源的列表。私有journal只保存键，不保存偏好值、原文、问题或会话证据；旧记录缺字段读为空，非法/同attempt不一致列表拒绝。
- 切换、打开、恢复设置不调用模型。未知、legacy、candidate、rejected、reset及interruptionTolerance均不生成任意提示指令。更广的已确认键只使用既有闭合词表，UI首版只暴露解释详略。

## 冻结产物与设备

基线提交：`2901c3894c8873a3b72c3163f38f90d512eaaf33`，本批为其上的未提交源码快照。最终attempt4冻结630个Android app/core源码与资源文件；生产APK在所有尝试间相同，测试宿主修正使测试APK改变。完整清单及SHA-256见[provenance-attempt4.json](provenance-attempt4.json)。安装后通过设备实际APK的SHA核对，见[API31](installed-api31.json)、[API34](installed-api34.json)。

| 设备 | flavor | 用途 |
| --- | --- | --- |
| emulator-5556，API31 Android12 arm64 | fullOcr | 偏好、真实设置界面、阅读定向及完整套件 |
| emulator-5554，API34 Android14 arm64 | standard | 同上 |

可安装APK位于本机 `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/preference-adoption-attempt4/`：

| APK | SHA-256 |
| --- | --- |
| app-standard-debug.apk | 7690385ba817d23fec756afd4e1f05e9a4753968cc15c874cfc8bdc3cbc984ed |
| app-fullOcr-debug.apk | 470b37c61d510d583ffcc05b78a60930665fdc2c64a821cc84ee3b2ad7a59577 |
| app-standard-debug-androidTest.apk | 1997d6c84182904c7233dba5bfc1c382b284e6d2ead2228d78060a71c6739ed2 |
| app-fullOcr-debug-androidTest.apk | 2c2458a12298c94a4a27a893721ac121fde9c627fa1af3dd8ad9b2e3ca11844f |

## 当前验证结果

| 验证 | API31 fullOcr | API34 standard |
| --- | --- | --- |
| 偏好动作/journal/实际网关/同步 | 98通过/0跳过/0失败，3.741s | 98通过/0跳过/0失败，16.021s |
| 真实AI设置Dialog，专用隔离runner | 7通过/0跳过/0失败，51.328s | 7通过/0跳过/0失败，60.751s |
| 阅读生命周期/音量键/QueryBack | 10通过/1条件跳过/0失败，93.697s | 10通过/1条件跳过/0失败，119.404s |
| 完整默认runner，625项 | 553通过/72条件跳过/0失败，460.217s | 553通过/72条件跳过/0失败，479.803s |

主机core JVM **401通过/0失败/0跳过**；standard/fullOcr各 **303通过/1已有跳过/0失败**。四个APK均成功构建，两个flavor严格lint各 **0错误、0 MissingTranslation、137警告**。相较前批136警告，本批开关SharedPreferences写法产生1条UseKtx建议，未添加任何豁免。新增37个文案键四语同步补齐，[键/格式检查](translation-check.json)零差异。共享core的iOS Simulator arm64 Debug framework在本批common代码上实际链接成功（`./gradlew :core:linkDebugFrameworkIosSimulatorArm64 -PenableIos=true`，[日志](ios-framework.log)）；它不能证明SwiftUI功能对齐。原始结果见[build-results.json](build-results.json)、core.log、build1.log至build6.log。

全部仪器命令显式指定设备serial。UI使用`NativeReaderStabilityRunner`，其余使用`AndroidJUnitRunner`。每个`*-api*.json`保留完整命令、终态case列表和耗时，对应`.log`保留原始输出。条件跳过不计通过；默认完整套件会条件跳过专用UI/外部服务测试，以上7项因此额外用专用runner执行。

新增契约包括core采用8项、实际SQLite动作7项、journal新增项和9项真实NativeAiGateway/NativeAiClient loopback请求。后者验证默认关闭、重置/撤销/解释/翻译排除及429重试期间开关/状态变更。UI7项验证默认关闭、确认/取消、关闭保留、重置及带原决定时间的撤销、并发冲突、rejected替换、opaque值保留与四语1.8倍字体。校准过的loopback canary要求UI操作之后请求数仍只有那一次校准连接，并检查usage/tasks/sessions无新增。

## 原始失败与恢复边界

所有原始尝试保留，没有把失败统计为通过：

1. `attempt1/`：两API偏好98项通过；UI在首项进入时进程崩溃，宿主缺ActivityResultRegistryOwner。仅1个终态失败、无完整套件耗时，不能称执行完7项。
2. `attempt2/`：补注册owner后两API各7项UI失败。Dialog采用真实Activity Context，测试读的是另一个CompositionLocal隔离Context，导致界面开关与被断言的偏好存储不同。98项后端仍通过。只修正测试宿主，生产代码不变。
3. `attempt3/`：测试改用隔离Application的真实偏好和生产语言控制器；两API各1通过/3失败后崩溃，其余未执行。失败包括仅向前滚动找不到因弹窗关闭后移到上方的控件，以及Android重建复用已附着窗口，被现有隔离runner的安全检查拒绝。保留该检查，不让默认主界面在测试挂载前运行。
4. 最终attempt4：定位器在同一10秒预算内根据滚动边界/稳定视口换方向，保留相同文字及状态断言；失败时补截图/合成文字诊断。Activity持久化用真实关闭后重新launch验证，测试已改名为ActivityReplacement。**这不是configuration recreate或进程死亡验证**，该缺口保留。两API实际7项UI均完成通过。

`build3.log`是路径错误导致修正尚未生效时的无变化构建，保留为过程记录；owner真正修正对应build4，真实Activity Context对应build5，滚动/ActivityReplacement对应build6。

阅读音量键测试现对每个Accessibility节点刷新后读取，与既有QueryBack策略一致。API34仍保留clearCache；预算仍是100次poll、每次100ms sleep加查询耗时，**不是已测量10秒墙钟期限**。新增初始正文等待的单调时钟/最后poll/最慢lookup及数字状态诊断，失败前冻结观测，快照树有节点/深度/时间界限。未修改正文条件、未加超时后救援。本批定向及完整默认套件通过尚不能证明[上一批API31初始正文失败](../preference-delta-reader-load/acceptance.md)仅由缓存导致，也不能抹除更早失败。

## 截图与验收限制

`screenshots/api31/`及`screenshots/api34/`保存四语1.8倍字号的合成设置截图。已检查中英日韩长摘要换行、按钮纵排及可滚动入口；截图采于确认后的刷新时刻，个别控件可能仍显示临时disabled状态，可达性由后续实际点击断言验证。这些截图不代替完整App四语、小屏/宽屏、深色/E-INK或母语审校。

尚未覆盖：真实三会话行为采集、其他偏好键设置UI、真实进程死亡会话身份恢复、多设备实时WebDAV交换、此构建真机两小时阅读及前后性能、真实TTS句段/锁屏/Bluetooth/E-INK/折叠屏、iOS完整对齐。先前Pixel8两小时验收仅归属其冻结构建c5743a49。本批也没有重跑局域网模型全书生成。

M0–M7总体目标继续进行；本报告只为这一可独立审阅的增量提供证据。
