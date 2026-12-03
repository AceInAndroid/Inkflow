# M7 自定义 Reading Skill 增量 — 2026-12-03

本批基于 `2fdae562`，增加 iOS/iPadOS 的本机粘贴导入、确认保存、JSON/Markdown 导出与本地请求准备。M7 与 M0—M7 整体继续进行。

## 实现与边界

- Kotlin `InkflowCoreApi` 复用现有 `SkillCodec`、预览/冲突策略与 Registry，返回不可变的配置实例；配置、预览、合并和导出使用 Swift 可捕获的抛错边界。
- 准备请求绑定完整 Skill 定义；执行前验证 gateway 的注册定义相同，缺失或变更在调用 transport 前拒绝。正常发送仍经唯一 gateway；未新增 provider、调度器、授权或写库路径。
- `NativeSkillStore` 在确认时重读存储、重新校验预览，以副本语义合并，原子写入成功后才更新桥接实例。预览、取消、选择和导出不请求模型。损坏、未来版本、超过 2 MiB 或非法 UTF-8 存储保留并报错。
- 界面展示标题、ID、摘要和完整 instructions，明确确认；修改文本使预览失效。四语内置名称通过稳定 ID 本地化，自定义内容不翻译。键盘有独立完成按钮，支持滚动收起。
- 定义暂存在当前 App 的 Application Support，排除系统设备备份。此处没有实现计划要求的可移植 ZIP/WebDAV 集成，不能把导出文本当成该集成已完成。

## 已完成的主机和运行验证

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| 最终 Kotlin JVM core / XCFramework | 417 通过，0 失败/跳过；device 与 simulator slice 构建成功 | `core-full-framework-attempt2.log`、`core-results.json` |
| Android Standard / FullOcr JVM | 各 303 通过、1 既有跳过，0 失败 | `android-regression-attempt2.log`、`android-results.json` |
| 两 APK / 严格 lint | 构建成功；每 flavor 0 error、0 MissingTranslation、137 warning、5 hint；无新增豁免 | 同上；`final-artifacts.json` |
| Foundation | 78 通过，0 失败 | `foundation-attempt1.log`；不包含 SharedCore store 运行 |
| iPhone / iPad 真实 SharedCore 定向 XCTest | 各 18 通过，0 失败/跳过；含 11 store、7 bridge/display 测试 | `shared-*-attempt3.log` 及对应 summary |
| Source-only 不可用边界 | 1 通过，验证无替代 Skill 实现并保留存储 | `source-phone-attempt2.log`、summary |

上述最终框架 18 项运行在键盘/无障碍标识的 UI 修正前完成，桥接、存储和核心代码未再变化；最终 UI 的编译与交互结果在下节单独记录。测试输入均为原创短文本；未访问用户实书、私网模型或任何物理设备。

## 四语小屏与宽屏 UI

attempt7 最终小屏 iPhone SE3（375×667pt）与 iPad A16（820×1180pt）、iOS 26.4 各 **4/4、零失败/跳过**。phone 测试方法合计 577.014s，iPad 494.571s；原始日志与完整 xcresult summary 均保留。四语预览、取消、保存、两种导出、选择、实际进程重启后恢复及再次准备的断言全部通过。

核对 `phone/ipad-four-language-contact-sheet.jpg` 及 16 张对应原始截图，确认四语预览/确认/保存文本可见，日/韩说明能换行，导出按钮可操作。**截图额外揭示验证缺口：虽然临时根视图注入 accessibility3，弹窗文字仍呈普通字号，本轮没有尺寸断言，不能据此声称真实系统大字号通过。** 后续需要实际 UIKit 字号和尺寸对比断言；本轮只放行上述四语操作链路。

测试通过临时唯一 App bundle 挂载生产 `ContextPreparationView`，绑定真实 SharedCore 和本机 store；唯一替换的是临时副本的 `@main`。捕获文本为 `Read. SECRET`，可读 offset6，选择 `[0,5)`，问题 `Explain`。不包含完整阅读器进入该面板的动作，也没有可用 provider transport。

每语言检查标准分支取消后不保存；请求 accessibility3 的分支检查确认、JSON/Markdown 导出、自定义选择、准备请求；实际进程重启后定义恢复及再次准备。实际弹窗大字号存在上述独立验证缺口。准备结果必须含 Skill ID、instructions 标记、已读 `Read.`、问题和 `Not sent`，不得含未读 `SECRET`。每阶段附截图/层级/导出文本，不使用假解析器或预写存储。

## 失败与修正保留

1. 初次 SharedCore iPhone 的 18 项为 10 通过/8 失败。`FileHandle` 的文件不存在错误返回 Cocoa code4，原实现仅接受260，阻止首次保存。仅补全这两个明确不存在错误；其余错误继续保留文件并报错。修复后双设备 18/18，再以最终 gateway guard 框架双设备 18/18。初版源码、失败 log/summary/二进制 SHA 均保留。
2. UI attempt1：临时入口遗漏生产 App 文件尾部的语言 EnvironmentKey，编译失败，没有运行用例。脚本改为保留该生产声明。
3. UI attempt2：首个中文标准字号流程在完成按钮定位处失败，原树可见底层阅读面板和弹窗都有同名按钮；脚本选中底层完成按钮并滚动底层 Form。键盘截图另显示编辑时占据下半屏。新增明确键盘收起交互，后续为弹窗、Form、Picker 增加稳定标识；没有改变业务断言。
4. UI attempt3：键盘收起断言通过，仍停在旧的同名完成按钮查询；为避免重复无效执行主动中止，不能计完整通过或捏造已完成 case 数。
5. UI attempt4：取消流程已前进；大字号重启后入口行在懒加载 Form 屏外，脚本先要求其存在而尚未滚动，断言失败。改为等待真实 Form、滚动实际 Form 后要求入口存在。首次失败后中止后续测试，原日志/源码保留。
6. UI attempt5 完整结束：小屏中文/英文/日文通过，韩文大字号选择第四个自定义方法失败，共3通过/1失败。独立菜单检查实际截图/树证明 iOS26 原生菜单是 CollectionView，末行存在但被裁剪，原 driver 仅查 ScrollView，随后在底层 Form/菜单外做了手势。只扩充 driver 对实际菜单 CollectionView 的识别；未修改生产 Picker 样式或业务断言。真实四个已保存方法的定向菜单检查1/1（18.472s）、选择/有界准备1/1（38.031s）通过；属于诊断，不能代替完整四语验收。菜单树、截图、原失败和定向源码/log/summary均保留。
7. attempt2—4 为主动中止的运行，若 xcresult 未完成就只保留实际日志，不用不完整 bundle 编造总结；未把中止 case 计为通过。原时间预算、字号、375pt 小屏、完整指令/存储/防剧透断言均保留。

## 交付与未覆盖

可安装 Android APK 保存在 `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/m7-custom-skills/`；精确 SHA 与 framework/runtime 二进制见 `final-artifacts.json`，源文件冻结清单见 `final-source-sha256.json`。独立代码审查范围与限制见 `review.md`。

iOS Skill 文件/Files/WiFi 导入、编辑/覆盖 UI、默认与单书绑定持久化、ZIP/WebDAV、Provider 配置与发送、任务/成果/授权动作、完整读书入口和真机对齐仍缺。本批没有完成当前构建两小时阅读、物理蓝牙/锁屏/E-INK/折叠屏、真实模型生成质量及多设备同步。Android 旧 API31 整包导航失败保留在原报告；新诊断与当前默认整包结果另见 Android 的 `progress-offer-diagnostics`，不得把旧单项重放当作根因修复或当前整包通过。

7. UI attempt6：两台日志均记录 4 项、2 通过/2 失败。iPad xcresult 为 2/2；小屏 xcresult 最终只含 unknown/0，不能用它支持完整通过或完整结构化结果。主机期间实际发生 No space left on device，可用空间先后仅 102 MiB/0；失败集中在确认后未出现 saved。实读文件中小屏仅有中文/日文定义、iPad 仅有中文/韩文定义，失败时 UI 有导入错误。该时间相关性不单独确证所有失败的底层错误码；保留原日志、结果包和合成存储。仅清理本任务非活动编译缓存及已完成 Android 构建的 intermediates，保留安装包、报告和所有结果包；路径见两个 pruning JSON。脚本在构建前、运行前要求至少 1 GiB 空间，attempt7 从约 1.8 GiB 可用空间开始重新完整验收。

## 交付与未覆盖

核心增量已单独推送 `51b4cafb`；本报告的 Swift 平台增量按冻结源码与 UI 二进制交付。源码核对包括 20 个相同的临时生产/测试副本及明确替换的 @main，见 `ui-attempt7-source-provenance.json`，UI 二进制见 `ui-attempt7-artifacts.json`。所有结果包和完整附件仍在原工作目录，选定截图及附件清单入库。

未覆盖：真实系统大字号、完整阅读器进入面板、Files/WiFi Skill 导入、编辑/覆盖、持久默认/单书绑定、ZIP/WebDAV、模型发送/任务/动作及完整 iOS 功能对齐。未运行物理设备、私网模型和当前构建两小时阅读；本批不复用旧版本长读结论。M7 与 M0—M7 整体仍未完成。
