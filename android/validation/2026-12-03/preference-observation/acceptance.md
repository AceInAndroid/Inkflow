# M6 显式发送行为观察与候选偏好（2026-12-03）

本增量把“本次回答用列表/连贯段落”接入真实阅读器与既有注册网关。在本机默认关闭的阅读偏好开关开启后，只有带真实活动阅读会话 UUID 的显式发送才收集一次本地信号。普通阅读、选格式、编辑草稿、打开/关闭面板、快捷操作预填、缺少配置、翻译和生成均不采集。此次全部使用合成书籍、隔离配置和 loopback SSE，没有访问私人图书或局域网模型。

## 实现与边界

- `AiRequest` 增加 typed `outputStructure` 和 `readingSessionId`；ReaderScreen 复用阅读追踪使用的 `rememberSaveable(book.id)` UUID。没有使用聊天 ID 充当阅读会话。
- 网关完成路由、授权、preflight 与首次上下文装配后，在第一次 transport 前签发一次内部构造的 `AcceptedAiRequest`。重试不重复观察；native observer 通过活动 book/UUID 与事务内开关检查后才写入。Beta off 不创建观察或设备身份，单次格式要求仍作用于用户本次请求。
- 单次格式覆盖本次 `outputStructure` 提示；每次 attempt 的 adopted-key 列表排除这个被覆盖的全局键。来源/Evidence/防剧透与其他请求边界不变。
- 三个不同阅读会话的同值证据才能形成可建议候选；同会话更换 chat/request 不增加计数。候选不采用、不同步。已有 confirmed 不被行为推断降级；拒绝按整个 key 抑制90天，过期后重新收集三次。确认、拒绝、重置和30天冲突安全撤销继续走既有 NativeReadingActions，无新表。
- 本地观察 journal 只存 typed 值、request/book/reader UUID 和必要撤销快照，不存问题、回答或正文。便携数据库和同步过滤候选、观察和私有会话证据；设备开关保持本地。
- 修复独立审查发现的历史记录增长：仅在全局写入门内、同一事务裁剪四种已知本地 profile journal，按 created_at/rowid 留最近200条并清理过期记录。未知/远端/其他领域不被裁剪；权威 register、revision ceiling、reset fence 独立保留。latest undo 在裁剪后仍通过。
- AI设置支持查看 outputStructure 候选并显式确认；双格式按钮使用可换行 FlowRow。中英日韩新增文案同步补齐，默认语言机制保持原样。

## 已读出的验证

| 检查 | 结果 |
| --- | --- |
| 共享核心 JVM | 408通过、零失败/跳过，含7项新观察/网关规则 |
| Standard / FullOcr JVM | 各303通过、1既有跳过、零失败 |
| 两 flavor 主 APK 与 instrumentation APK | 均成功构建；当前可安装文件及SHA见 apks-attempt3.json；apks-final.json 保留 attempt2 |
| 两 flavor 严格 lint | 各零错误、零 MissingTranslation、137 Warning/5 Hint，无新增豁免 |
| 四语全部 string 资源 | 各961键，零缺失/额外键/格式占位符差异；见 translations.json |
| iOS Simulator arm64 Debug shared framework | 新 common 代码实际编译链接通过；不等于 SwiftUI 功能对齐 |
| 原始观察/动作/session 定向设备回归 | API34，53通过（历史16项观察快照）；原日志保留 |
| cap 修复后观察/动作定向回归 | API34，49通过（20观察＋29动作），0失败/跳过，21.636s |
| 真实 ReaderScreen/AiReadingSheet UI，API34 初版宿主 | 6通过、0失败/跳过，70.250s |
| 真实 UI，API31 修正宿主 | 6通过、0失败/跳过，59.958s |

完整默认套件和修正宿主的最终 UI 结果见下文；各项以保留的已完成原始结果为准。

UI 六项覆盖：真实 reader UUID → 选择/取消/草稿/关闭重开零请求 → 显式发送一次真实 loopback SSE → 一次本地观察；Beta off 两种格式仍发送但不采集；缺配置保留草稿和选项；快捷预填零调用。预填用例是实际 AiReadingSheet＋活动会话组件测试，不是 ReaderScreen 选区到预填的完整链路。其他发送用例挂载实际 ReaderScreen。

## 原始失败、构建快照与复现

API31 首版 UI：2通过/4失败，112.283s，均为控件或面板查找超时。API34 同版6项通过。测试宿主后续按既有设置UI测试的方式调用 AccessibilityNodeInfo.refresh，刷新根/后代及可点击父节点；未改变测试期望、15秒预算或生产功能。修正后API31六项通过，但不能由一次重放断言每个原始超时都只因缓存造成。失败与后续日志均保留。

cap 的 red/green 原日志保留：修复前4项新增回归中1通过/3失败，修复后49项通过；未用最终通过覆盖失败。初版与最终源码/测试宿主分别由 source-attempt1.sha256/source-final.sha256 和 apks-attempt1.json/apks-final.json 标识。额外APK哈希核对发现API34最初安装的主包与最终构建产物不同；初始UI6项及默认全量573通过/78跳过/零失败（513.576s）仅作为历史保留。保留了设备实际主APK及initial-api34-artifact-mismatch.json，并重新安装最终主/测试APK重跑API34 UI与全量，最终通过才计交付；不推断初始二进制差异的原因。最终包首轮全量另出现既有阅读生命周期/生词本用例失败，完整保留并单独调查，不以初始APK通过代替。API31与API34最终安装的两种APK均经设备SHA核对与apks-final.json一致。最终 APK 位于：
`/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/preference-observation-attempt2/`。

主机验证命令：

```
cd android
JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew \
  :core:jvmTest :app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest \
  :app:assembleStandardDebug :app:assembleStandardDebugAndroidTest \
  :app:assembleFullOcrDebug :app:assembleFullOcrDebugAndroidTest \
  :app:lintStandardDebug :app:lintFullOcrDebug
JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew \
  :core:linkDebugFrameworkIosSimulatorArm64 -PenableIos=true
```

匹配 flavor 的主/测试APK安装后，显式使用 emulator-5554(API34 Standard) 或 emulator-5556(API31 FullOcr)：

```
adb -s <serial> shell am instrument -w -r \
  -e exercisePreferenceObservationUi true \
  -e class com.aceinandroid.inkflow.NativeReaderPreferenceObservationUiTest \
  com.aceinandroid.inkflow.test/com.aceinandroid.inkflow.NativeReaderStabilityRunner
adb -s <serial> shell am instrument -w -r \
  com.aceinandroid.inkflow.test/androidx.test.runner.AndroidJUnitRunner
```

UI 测试默认通过条件跳过保护；启用时必须使用隔离 runner。全量默认套件中的跳过不计通过。原始工具日志按原样保存，含工具自身的空白；源码/资源使用独立 diff 空白检查。

## 未覆盖项

独立源代码复核未发现新的具体正确性/安全问题，同时确认以下缺口：真实进程死亡后的 UUID 身份；真实 setter 与观察提交并发竞争（现有测试用变化的 predicate）；三个真实 reader 会话→候选提示→用户批准→后续采用的完整 UI 链路。三会话与采用语义由分层测试分别证明，不能宣称完整端到端已验收。

另缺其他偏好维度采集、真实多设备 WebDAV 交换、当前构建真机两小时/性能前后比较、实际 TTS/锁屏/Bluetooth、E-INK/折叠屏及 iOS 全量对齐。本次不复测私网模型全书生成。既有真机长读属于其历史冻结包。本报告只放行这一有限增量，C5/M6 与 M0–M7 总目标继续进行。

## 最终设备 UI 记录

API31 FullOcr：观察UI6/6（59.958s）与设置UI7/7（62.590s，见settings-ui-api31-final.json）分别通过；API34 Standard：两类UI合并13/13通过（171.769s）。均零失败/跳过。设置UI覆盖中英日韩1.8倍字号下确认/重置可达性，截图见screenshots-api31/和screenshots-api34/；不代表整个App视觉矩阵。截图取于确认后的刷新时刻，部分按钮仍处于临时busy，后续真实点击断言验证恢复可操作。普通打开/关闭、草稿编辑及语言/设置操作不增加模型调用。

API31最终完整默认runner：651个case中573通过、78条件跳过、0失败，520.664s。全量默认中的6项新UI受显式开关保护，另行实际执行的UI结果如上，不能把跳过算通过。


## attempt2 完整失败与 attempt3 测试节点刷新

修正主 APK 安装来源后，API34 的完整默认套件 attempt2 实际为 **571通过、78条件跳过、2失败，498.202s**；原始 `full-api34-final.log/.json` 完整保留，不以更早的非匹配安装结果放行。失败分别是 EPUB 返回上一章末页用例等待书架搜索超时，以及 TXT 生词用例未找到可选择正文。第一个失败的超时后诊断显示同窗口 cached 树没有搜索框而 fresh 树有；第二个失败的旧诊断没有节点刷新，不能据此确认正文始终没有渲染，也不能据后续通过认定历史全部失败仅由缓存造成。

attempt3 只修改这两类测试的查找 helper：API34 在每次现有查询前清理 UiAutomation 缓存，所有 API 在读取节点及子树前执行 refresh，丢弃无效节点。保持原15秒/200次查询预算、100ms间隔、可选择正文条件及全部位置/保存断言，未加入超时后救援或重跑掩盖。主包 SHA 与 attempt2 一致，测试包重新构建/安装；四个实际安装 APK SHA 均与 `apks-attempt3.json` 对齐，见 `installed-api31-attempt3.json` 和 `installed-api34-attempt3.json`。635文件快照见 `source-attempt3.sha256`，相对 attempt2 仅这两个测试文件变化。

定向两类回归：API34 **8通过、1条件跳过、0失败，72.545s**；API31 **8通过、1条件跳过、0失败，71.333s**。跳过项是需要另行授权指定书籍的 installed EPUB 全章布局，不是失败用例。通过的 `epubBackwardBodyEdgeTapOpensPreviousChapterLastPageAndRestoresCfi` 同时验证实际 ActivityScenario.recreate 后同一 UUID，以及经真实书架退出/重开后新 UUID，并核对原 CFI/页面；这是配置重建与显式开书的设备证据，仍不等于进程死亡验证。

重新构建测试 APK 与两 flavor 严格 lint 通过；各137 Warning/5 Hint，零错误/缺译，无新增豁免。最终完整默认回归结果在完成后追加，不能用定向结果替代。


## attempt3 最终完整默认回归与交付

| 设备/安装 | 完整默认case | 通过 | 条件跳过 | 失败 | 耗时 |
| --- | ---: | ---: | ---: | ---: | ---: |
| emulator-5556 / API31 / FullOcr | 651 | 573 | 78 | 0 | 480.068s |
| emulator-5554 / API34 / Standard | 651 | 573 | 78 | 0 | 526.941s |

两份 `full-api*-attempt3.log/.json` 均有正常结束标记，末次635源码/资源SHA复核一致；`final-results.json` 汇总精确结果。普通阅读、引用返回、跨页选区、生词、阅读菜单及翻页动画的默认用例在本快照完整执行。78个条件跳过独立列出，包含需要隔离runner/显式开关的UI与外部服务用例，不计通过。新观察6项/设置7项实际UI执行仍对应前述宿主，attempt3只改另两类测试helper，未将默认跳过改算实际执行。

此快照交付APK见 `apks-attempt3.json`（外部本机 artifact 路径），两主包与attempt2相同，测试包单独更新；`apks-final.json` 保留较早attempt2信息而不覆盖历史。全部原始构建、失败、安装、定向和完整日志均保留。此结论只放行本批接受事件/观察/候选接线及有限回归，不替代真实进程死亡、三会话完整UI、真机/外部服务或M0–M7整阶段门槛。
