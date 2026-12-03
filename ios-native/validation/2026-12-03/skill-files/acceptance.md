# M7 iOS Skill 文件输入与真实大字号验收（2026-12-03）

## 范围与判据

本批把系统 Files 的只读文件输入接到现有 Skill 编辑→共享 codec 预览→用户确认→原子保存链路。文件读取不得保存、注册或执行 Skill；取消/关闭后的异步读取不得覆盖草稿。文件必须为本地 UTF-8 JSON/Markdown/text、原始字节不超过65,536，源文件保持不变。保留唯一 gateway、已读边界与本地 Prepare 的 `Not sent` 状态。

另修正前批真实大字号验证缺口：使用 UIKit `-UIPreferredContentSizeCategoryName`，实际比较同一完整 instructions 文本在标准与 accessibilityExtraLarge 的高度（须增长超过30%），再完成四语保存、导出、选择、准备与进程重启。前批根视图 `.dynamicTypeSize` 的不足和旧失败不撤销。

## 实现

- `NativeSkillFile` 使用 security-scoped URL、NSFileCoordinator、regular-file 检查和有界 FileHandle 读取；元数据仅作提前拒绝，实际读取最多上限加一字节。只去掉一个开头 UTF-8 BOM；不做宽松乱码替换，不解析 Skill，不修改文件。
- 管理弹窗通过系统 fileImporter 选择文件，在 detached Task 读取后回主线程填入编辑区。读取时禁用编辑/预览，提供取消；发布前检查任务取消。后续必须独立预览和确认。错误、读取状态和入口均有中英日韩文案。
- XCTest 使用本任务显式指定的 SE3(375×667pt) 与 iPad A16(820×1180pt) 模拟器、iOS26.4。每次运行唯一 bundle；合成 Files fixture 以不覆盖方式认领，仅在退出时删除这些已认领路径。没有操作物理设备、私书、模型端点或凭据。

## 已完成的基础验证

- Foundation 文件读取专项最终13/13通过；完整 Foundation91/91、零失败（`foundation-all.log`）。
- XCTest首次文件专项12通过/1失败：Foundation解码器额外消耗第二个BOM。第二次候选编译失败：String(validating:as:)需要macOS15，超出macOS13测试下限。最终使用Foundation严格校验后标准库解码，13/13通过；失败源码和日志均保留。
- UI attempt1 的两设备 FileImport 均实际通过；四语矩阵未完成，不能计整体通过。中文/英文大字号在方法菜单失败：driver把尚未物化的button固定为StaticText，另以目标子项绑定menu collection，滚动后查询失效；held drag可能选择并关闭菜单。已改为button查询、稳定collection索引和菜单swipe。原源码和日志保留，后续日/韩测试被明确中止。

## 真实 SharedCore 定向运行

原生 Xcode 项目（生产 @main）在 iPhone/iPad 各31/31通过，零失败/跳过，含13个文件测试、11个store测试和7个bridge/display测试。两个 `native-*-summary.json` 由最终 xcresulttool 导出；日志、工作目录和二进制哈希一并保留。初次 generic Simulator 构建同时尝试x86_64，而当前框架仅含arm64切片，链接失败；明确 ARCHS=arm64 后 build-for-testing 成功，使用同一套产品在两台显式模拟器运行。

此前中止UI结果包已完整无损归档；归档前后逐文件SHA一致才移除原目录以释放空间，路径、归档SHA和全部成员SHA见 `retained-attempt-archives.json`。结果包与源文件可从归档恢复；导出的摘要与日志仍直接保留。只清理了已完成构建的本任务module/index缓存，未动产品、报告、其他任务或设备数据。

## 菜单裁剪问题与审查修正

UI attempt2在iPad中文完整通过、手机中文选择后未更新时中止；已完成用例与被中止用例分开保留，见摘要/原日志。attempt3仅中文：iPad1/1通过、手机1失败。不能按多次单项合并宣称整套通过。

手机菜单定向diagnostic1复现1失败：目标frame=(24,468.5,343,142.5)，XCTest报告hittable，667pt高CollectionView的真实外层裁剪高度却仅520pt；屏幕与collection范围检查均不足。截图/树/几何证明文字被截断，中心点击落在菜单边缘之外。driver改为同时与实际非空父容器frame求交，完整操作行进入可见范围才tap。diagnostic2使用同一个已保存合成方法的安装（不注入store、不重做导入）1/1通过，不能替代完整矩阵。

独立审查指出并修正三处测试问题：tap最终重新验证reachable；EXIT先停止/reap自身background jobs后才删除输入；不含FileImport的定向case不接触Files provider。新脚本支持显式--case以便窄化诊断，默认仍四语加Files全套。没有放宽保存/准备/已读边界或实际字号增长断言。

## 后续驱动回归与磁盘事件

attempt4中，两设备中文完整通过；英文Export JSON失败。新父容器可见性检查曾把不同Form行中同名按钮的祖先全部相交，产生错误不可见；改为仅对无标识的原生菜单进行此检查，Form继续使用实际行内query。最终tap仍强制reachable，不以hittable绕过检查。原失败/源码/摘要均保留。

主机随后在结果整理时再次出现ENOSPC：整段Staging归档未完成，原始文件保留，失败的半成品归档删除。改为逐个无损压缩已结束运行的巨量AX属性trace，每个解压SHA一致后才移走原文本；`attempt4-trace-archives.json`记录四份原始文本/压缩文件和还原路径。XCTest实际stdout、结果Data、截图和源码保留。完整重新导出diagnostic前须按索引解压回原路径。后续仅在合成UI app进程设置OS_ACTIVITY_MODE=disable减少系统AXtrace，生产app不变，XCTest断言、活动树、截图及失败仍记录。没有降低断言或将中止计通过。

## attempt5：预览滚动范围诊断

完整运行，iPad5通过/零失败/零跳过；iPhone4通过/1失败/零跳过。英文、日文、韩文和Files在两设备均通过。手机中文在真实accessibilityExtraLarge时确认按钮尚未物化。导出该用例的录屏，在47秒确认完整JSON与预览按钮可见；50秒已有预览说明，60秒仍在下滚预览内容；72秒已被driver反向滚回编辑器。失败不是“模型未返回”或“文件未读取”：本流程没有模型调用。截图 attempt5-preview-* 保留，摘要为 attempt5-*-summary.json。

driver原先每方向最多12次拖动，大字号中文说明与编辑区占据多屏，尚未到确认行就反向。将Form每方向预算改24，菜单仍12；预览前再断言完整编辑值，并记录输入/按钮几何和截图。没有放宽确认、保存、来源或字号增长断言。attempt6源/二进制指纹已冻结，结果将在运行完成后登记。

attempt4的剩余xcresult亦已逐文件校验后无损归档，见 attempt4-result-archives.json；恢复后仍须按原trace索引恢复另行压缩的四份文本。

## 最终完整矩阵（attempt6）

同一冻结源/构建，两台设备均 **5/5通过、零失败、零跳过**，脚本最终退出0。分别为中/英/日/韩完整流程和Files流程；不是多次单项结果的拼接。`final-phone-summary.json` / `final-ipad-summary.json` 来自最终xcresulttool；原结果包路径与唯一bundle见 `ui-work-manifest.json`。脚本退出后逐项核对，所认领的合成Files输入均已移除，没有清理其他数据。

四语流程在标准与实际accessibilityExtraLarge字体下预览、取消未保存、重启确认未保存、再预览确认、导出两格式、选择、自有进程重启和本地Prepare均通过；instructions实际高度增长超过30%。Files流程实际选择无效UTF8、JSON与带BOM Markdown，验证错误不保存、读取不等于确认、取消无注册、保存后仍按已读边界准备并显示Not sent。

`attempt6-source-provenance.json`核对所有原生产Swift文件与合成App副本，唯一生产文件替换是@main固定合成上下文；真实环境键仍由原文件附加。driver与最终快照一致。`attempt6-artifacts.json`记录应用、UI测试与既有SharedCore框架SHA，完整driver保留为 `final-SkillImportTests.swift`。

截图人工核对：iPad日文及SE韩文大字号instructions和确认操作可读，支持滚动到后续操作；无效文件提示及选择入口完整显示，BOM Markdown已进入真实预览。代表图为 `final-ipad-ja-large-preview.png`、`final-phone-ko-large-preview.png`、`final-phone-files-invalid.png`、`final-phone-files-markdown-preview.png`。同时发现SE英文标准字体的系统大标题Custom reading methods显示省略号；不把本批全套操作通过写成所有排版零截断。该标题布局待后续修正。

## 仍未覆盖

iCloud/第三方文件提供者、交互中人为取消阻塞中的provider读取、物理设备、真实四语母语审校、WiFi Skill导入、编辑/覆盖、持久默认/单书绑定、ZIP/WebDAV、Provider配置与发送、任务/成果/授权动作以及完整iOS功能对齐仍缺。当前构建两小时阅读、锁屏/Bluetooth/E-INK/折叠屏及真实模型质量未运行。本iOS文件输入增量未修改Android生产代码。同期独立提交bc06c360新增共享章节自测契约，JVM与Kotlin/Native编译另有分项记录；iOS本批使用此前已冻结的Skill框架，不包含/调用章节自测，不借本批31项或UI结果证明教练平台接入。旧批测试只作为其各自版本证据。M7与M0—M7整体继续进行。

## 已交付标题修正

上述英文大标题省略已随后改为inline导航标题；新冻结构建在SE3/iPad上各2/2英文/韩文标准及实际大字号全流程通过，截图确认SE英文标题完整。此为独立定向回归，保留前批结果归属，详见[标题补充验收](title-layout-acceptance.md)。
