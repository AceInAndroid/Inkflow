# AOC 8R1 私有开发交接

更新：2026-11-11。此仓库保存当前 Anx Reader 本体源码及原提交历史，处于内部开发阶段。
用户明确要求本版本暂不上线；此次归档不创建 Release、版本标签、商店提交或服务部署。
新私有仓库的 GitHub Actions 在首次推送前关闭；以后启用前须检查现有发布工作流。
README 中保留的商店、徽章和下载地址均属于上游，不是此版本的发布入口。

私有仓库：`AceInAndroid/anx-reader-aoc8r1`，默认分支 `main`。
本机开发分支 `codex/aoc8r1-private`，通过独立的 `private` remote 推送；原 `origin`
和 `upstream` 保留用于对照。更新本快照使用 `git push private HEAD:main`，不推送发布标签。

## 当前源码范围

- 复用现有书架、阅读和同步的 AOC 桌面：书架 / 应用 / 设置，Android HOME 入口，
  高对比墨水屏主题和低动态显示。
- AOC 固件适配：EINK 中心、刷新模式、深浅与漂白、应用 DPI、手动全刷、前光预设、
  亮度与色温；写入由明确用户操作触发，保留原厂回退。
- 离线壁纸工坊：工牌、毛笔书法、开机海报，素材导入、草稿、作品库、PNG 导出，
  待机图备份/应用/恢复。真实开机 logo 仅制作/导出，无分区写入器。
- 工作区已有的 Anx Cloud 账号与安全会话、仅阅读进度同步、自部署服务、共享同步边界
  及相应平台注册代码也随本次源码快照保存。此次不修改已运行服务。
- 阅读工作台/HOME 生命周期修复、架构与设备文档、回归测试。

桌面实现位于 `lib/page/device_desktop/`、`lib/service/device_desktop/` 与 Android
`device_desktop/` 适配器；壁纸位于 `lib/page/wallpaper/`、`lib/service/wallpaper/`。
沿用注册的 AI、同步与数据边界，不创建第二份书架或设备特定的 AI 调用链。

## 上下文入口

- [仓库操作与 AI 架构约束](../../AGENTS.md)
- [设备事实、固件接口与历次验收](../devices/aoc8r1.md)
- [设计决策](../../DESIGN.md) 与 [能力索引](../architecture/feature-map.md)
- [同步服务既有部署说明](../deployment/anx-cloud.md)：历史服务记录，不是本次上线指令。

固件工具仍归独立的 Aoc8R1 仓库管理。设备文档已经包含本体开发所需的接口与验收背景；
不把固件镜像、反编译产物、设备备份或私人截图复制进本仓库。

## 本地恢复开发

使用 Flutter stable、JDK 17 和 Android SDK。按根目录 AGENTS.md 完成依赖、
本地化和 Riverpod 代码生成。签名文件和密码由本机单独配置，不随 Git 保存。
自部署服务需要 Node 20–22，在 `self_hosted/progress_sync/` 执行 `npm ci`、`npm test`。
`.env.example` 仅为示例；真实 `.env`、密钥、令牌与数据库不进入 Git。

## 验证与待办

历次真机验证的具体版本、恢复状态与用户实物反馈见设备文档，不能把源码归档当作新一轮
硬件验收。当前不连接、安装、重启或更改设备；版本号维持 1.16.0（6328）。

已知缺口：既有 WebDAV/CloudBase 账号同步验收、所有电源状态的待机图、全模式残影测量、
非满电长期续航，以及真实开机 logo 映射/刷写均未完整验证。普通设备与桌面外的平台仍需
独立回归。

2026-11-11 本次归档检查：

- 99 项 Flutter 定向回归通过，覆盖桌面、墨水屏显示配置、壁纸、同步、云账号页面
  和阅读工作台；32 项 Node 同步服务测试、8 项原生壁纸事务沙箱测试通过。
- 50 个改动 Dart 文件定向 `flutter analyze --no-pub` 无问题。
- JDK 17 下 ARM64 Release APK 本地构建成功，47,765,846 bytes，SHA256：
  `45a96800510e3058742404bca1493bc2a37eb0f8b9d703ffe6330bb815ff4655`。
  产物仅保留本机，未安装或上传；其他平台没有在本次构建。
- `git diff --cached --check` 通过；Gitleaks 8.30.1 对待提交改动扫描为零发现。
  历史扫描命中上游压缩 JS 及旧 Edge TTS 的 `trustedClientToken` 常量；保留原历史，
  不将这些命中描述为本次新增凭据。

测试命令：

```sh
flutter test test/service/device_desktop test/service/wallpaper \
  test/widgets/device_desktop test/widgets/wallpaper \
  test/widgets/settings/device_display_profile_test.dart test/service/sync \
  test/widgets/settings_page/anx_cloud_page_test.dart \
  test/widgets/ai/ai_reading_workspace_test.dart
python3 -m unittest discover -s test/native -v
# 在 self_hosted/progress_sync/ 内：npm test
```

Android 构建须使用 JDK 17。若 Flutter 本机配置优先选择较新的 Java，可通过本次
命令级参数运行，不需要修改全局 Flutter 配置：

```sh
GRADLE_OPTS="-Dorg.gradle.java.home=/absolute/path/to/jdk17" \
  flutter build apk --release --target-platform android-arm64 --split-per-abi
```
