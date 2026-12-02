# M6 三个真实阅读会话至确认采用的 UI 验收（2026-12-03）

基线是已提交/推送的 `de68bcf1`。本批生产改动仅为中英日韩的确认说明：明确确认本身不新增格式使用观察、不调用模型，开启 Beta 后显式发送格式的记录规则继续在设置说明展示。没有改动生产 Kotlin、数据库或 AI 权限。

## 本批新增检查

`NativeReaderPreferenceObservationUiTest` 新增一项显式启用的真实 UI 链路，保留原六项测试的断言与15秒等待预算：

1. 三次从真实 ReaderScreen/AI composer 选择列表并主动发送；每次先经生产 Back 退出，再由测试宿主按钮重新挂载 ReaderScreen，读取并校验四个不同的真实 UUID，不手工制造 UUID/会话。
2. 每次逐一核对 loopback 请求、SUCCEEDED attempt、已保存的新回答、恢复 Send/消失 Stop、清空草稿与单次格式。每次只产生一条 profile.observe；request/book/reader ID 与网关接受记录逐项对应。
3. 前两次不展示候选；第三次只形成候选，register 仍为空、采用键仍为空。通过真实 AI 面板设置入口、Response structure 标签、候选按钮和确认弹窗完成批准。打开/选择/弹窗阶段请求数及状态快照不变；最终恰为3 observe + 1 confirm。
4. 第四次真实阅读器进入后不选择单次格式，主动发送。核对实际 loopback 的 system prompt 包含固定列表指令、不含单次覆盖前缀，实际 attempt adoptedPreferenceKeys 仅 outputStructure。此发送和退出不再新增观察或修改已确认状态。

宿主按钮只负责重新挂载/移除真实 ReaderScreen，**不是完整书架导航**；基线生命周期测试另行覆盖真实书架退出/重开。没有通过测试写入 profile、调用 observer/confirm 或使用伪造阅读 ID。唯一预填旧用例仍是组件边界测试。

既有设置UI的四语1.8倍字号用例新增确认正文可达断言与 `confirmation-*-large-font.png` 截图，保留实际 Confirm/Reset 操作和原时限。测试数据是合成 EPUB 与隔离配置；HTTP仅loopback SSE，含一次独立校准；未访问用户图书/私网模型。

## 构建与精确快照

- 两 flavor 主 APK 重新构建、测试 APK 编译打包通过。严格 lint 新执行，各零错误/零 MissingTranslation、137 Warning/5 Hint，无新增豁免。
- Android JVM任务通过 UP-TO-DATE 校验，没有宣称重新运行旧结果；生产 Kotlin 与JVM测试输入均未改动。基线共享core408、每flavor303通过/1既有跳过及完整651项结果仍属于基线快照，本批不覆盖其记录。
- 四语各961键，零缺键/多键/占位符差异，见 `translations.json`。
- 635文件快照 `source-attempt1.sha256`，与基线仅两个UI测试及四份文案变化。`source-diff-attempt1.json` 列明差异；四APK及实际安装SHA见 `apks-attempt1.json` 与 `installed-api*-attempt1.json`。

## 命令

```sh
cd android
JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew \
 :app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest \
 :app:assembleStandardDebug :app:assembleFullOcrDebug \
 :app:lintStandardDebug :app:lintFullOcrDebug
JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew \
 :app:assembleStandardDebugAndroidTest :app:assembleFullOcrDebugAndroidTest
adb -s <serial> shell am instrument -w -r \
 -e exercisePreferenceObservationUi true \
 -e class com.aceinandroid.inkflow.NativeReaderPreferenceObservationUiTest,com.aceinandroid.inkflow.NativeReaderPreferenceSettingsUiTest \
 com.aceinandroid.inkflow.test/com.aceinandroid.inkflow.NativeReaderStabilityRunner
```

仅使用 emulator-5554/API34 Standard 与 emulator-5556/API31 FullOcr，未安装或操作其他真机。默认runner不运行此opt-in链路，不把条件跳过计作通过。全部原始执行结果在完成后追加。

## 未覆盖项

进程死亡、真实并发setter竞争、跨书采用、真实多设备WebDAV、实际模型格式质量、真机锁屏/TTS/Bluetooth/E-INK/折叠屏与当前构建长读/性能比较仍未由此用例覆盖。候选确认和采用链路通过也不能放行M6或M0–M7整阶段。四语截图是布局和可达性证明，不代替母语审校。


## attempt1 失败与原预算内修正

首轮两API均为13通过/1失败/0跳过，API34 161.283s、API31 149.979s。唯一失败均是新链路切换 Response structure 后，单向滚动助手未找到待确认摘要；前三次真实发送及候选断言已执行通过。原始日志、JSON、四APK及635文件快照保留，`attempt1-changes.patch` 保留该轮源码差异。

新助手原来只向前滚动且限制12次，无法处理标签加载时内容高度缩短后定位目标在上方的情况。改用已有设置UI测试的双向搜索：停滞/到边后改方向，仍在原15秒单一等待预算内；保留fresh节点、可见/可操作条件与全部业务断言，未加入超时后救援。只有这一新助手改变，主 APK 不变，测试包重新构建/安装。`source-attempt2.sha256` 与 `apks-attempt2.json` 冻结修正版本，`installed-api*-attempt2.json` 校验实际安装SHA。

修正后的新链路单独执行：API34 **1/1，29.893s**；API31 **1/1，26.320s**，零失败/跳过，确实到达批准及第四次实际提示词/审计采用断言。完整14项相关UI回归已在同一冻结测试包上完成，最终结果如下。

独立只读复核未发现额外可执行的正确性/隔离问题。三会话候选的排除有直接状态/投影断言，但这条UI链路的前三次发送均显式选择单次格式，没有另发“候选尚未批准且无单次覆盖”的请求；不能将其描述为那个额外传输场景的独立UI证明。该边界仍有核心与native分层覆盖。截图/可访问性断言也不能自动证明所有段落像素均无截断，需人工检查可见样本。


## 最终相关 UI 回归

| 环境 | 通过 | 条件跳过 | 失败 | 时长 |
|---|---:|---:|---:|---:|
| API31 / emulator-5556 / FullOcr | 14 | 0 | 0 | 158.446s |
| API34 / emulator-5554 / Standard | 14 | 0 | 0 | 184.603s |

两份原始日志均正常结束为 `OK (14 tests)`；解析结果与635个源/资源文件复验见 `final-verification.json`，全部SHA一致。最终主包/测试包与实际安装SHA见attempt2清单。可安装主包及测试包保留于 `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/preference-promotion-attempt2/`。

人工抽查API31中文/韩文、API34英文/日文的大字号确认截图，样本中完整段落与取消/确认按钮均可见、正常换行；其余配对截图保留但未逐张人工检查。此结论限于所查看画面，不能代替各设备所有字号的视觉验收。
