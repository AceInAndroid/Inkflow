# M5 章节自测输出契约分项验收

2026-12-03。本批交付共享解析与 Evidence 校验前置能力；M5、M7 和 M0–M7 整体均未完成。

实现复用 ReadingChunk、readingContentHash、ReadingEvidenceResolver。模型输出只允许版本1完整 JSON、三道选择题，recall/structure/reflection 各一；每题3–5答案加1不确定，拒绝重复ID、规范化重复题目/选项及非法正确答案引用。输出最多32KiB，限制嵌套、节点及文本长度；未知字段、版本、类型、非法Unicode、重复JSON键和尾随内容全部拒绝。整块来源不得超出冻结已读边界；引用必须能在指定块内还原到原文位置，章节哈希变化时拒绝。

验证（JDK17，现有 Gradle 配置）：

- `:core:jvmTest --tests '*ChapterSelfTestContractTest'`：20通过，零失败、错误或跳过，见 targeted.log / targeted-results.xml。
- `:core:jvmTest`：437通过，零失败、错误或跳过，见 core-all.log / core-summary.json。
- `:app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest`：每flavor303通过、1项既有跳过，零失败或错误，见 android-unit-summary.json。
- `-PenableIos=true :core:compileKotlinIosArm64 :core:compileKotlinIosSimulatorArm64`：两个Kotlin/Native目标编译成功；未重新链接XCFramework。首次漏掉enableIos开关导致task不可用，修正后成功，两个日志保留。
- 独立只读复查未发现具体问题，见 review.md；源码指纹见 source-hashes.json。

没有新增依赖、数据库表、provider、prompt、AI workload、自动触发或直接存储写入。教练仍禁用。解析成功仅表示结构与来源可验证，不证明问题教学质量或答案正确。生产接入必须重新捕获来源，在已有授权事务内复核，并提供v22存储适配、撤销、范围安全投影及UI。

Android APK/仪器测试、Apple框架重新链接与Swift集成、设备/真实模型、实际作答评分、备份同步及教练交互不在本批验收范围；此前APK和iOS冻结framework均不包含此新契约，不沿用旧结果宣称新平台集成通过。
