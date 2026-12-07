# AOC 8R1 设备桌面上下文

更新：2026-11-11。用户已连接设备并授权实机测试。下方历史接口观察保留其原有验证边界，新增验收结果见文末；不能将文件写入成功等同于墨水屏实际显示正确。

## 硬件与固件

| 项目 | 已观察信息 |
| --- | --- |
| Android 型号属性 | `AOC-8R1` |
| 硬件 | RK3566、ARM64、Android 11 |
| 内核 | `4.19.193 #606`，构建时间 `2026-05-28` |
| 屏幕 | 1440×1920；physical 292 dpi，历史 override 248 dpi |
| Root | Magisk 31.1，正常重启后 Shell root 可用；应用需另外授权 |
| SELinux | Enforcing |
| 原厂组件 | `com.wetao.welauncher`、`com.wetao.emreader`、`com.aoc.jdread`、`com.wiwood.wiwoodsetting` |

上述原厂组件共享系统 UID 1000，不因为替换桌面就卸载它们。保留原桌面作为回退。普通书架、阅读和应用列表不请求 root。

完整硬件、固件布局、原镜像哈希和恢复限制在本机的
`/Users/bingzhang/StudioProjects/Aoc8R1/docs/DEVICE_CONTEXT.md`；固件离线工具
在同一仓库 `tools/rkel_logo.py`。此处保存应用开发所需的最小上下文，不复制私人截图、设备序列号、账号或内网地址。

## 产品决策与入口

- 采用 anx-reader 内置桌面模式；首页就是现有书架，点书直接进入现有阅读器。固定底部“书架 / 应用 / 设置”，不新增书籍数据库或同步流程。
- Android `.DeviceHomeAlias` 默认关闭。仅 `AOC-8R1` 显示设备设置入口，由用户启用，再由系统选择默认 HOME。Android 组件状态是启用状态的权威；本地偏好不随备份恢复。
- 在普通 anx-reader 设置页进入“设备桌面与壁纸”。未开启时普通手机和桌面端保留原有导航。
- HOME 返回先调用已有阅读进度保存，再移除阅读页面；不重新执行首页初始化，不发起额外模型请求。
- 应用页只枚举有 MAIN/LAUNCHER 入口的应用，显示真实图标；支持搜索、点击启动和长按系统详情。Wi-Fi、蓝牙与应用管理转到系统页。
- 前光、EINK、全刷、自动休眠走专用 Android 适配器；前光冷暖标签按本固件 SystemUI 源码映射，未经 Kelvin 标定，见文末移植记录。
- 壁纸工坊提供离线工牌、毛笔书法、开机海报、全屏图片，支持字体、图片、排版、裁剪、灰度、草稿、成品库和 PNG 导出。内置图库为预生成灰度 PNG；已适配的 1440×1920 PNG 可批量导入。独立的在线图库只在打开时读首方目录和缩略图，用户主动下载后进入本机作品库；下载本身不改变待机壁纸。没有模型调用或上传。
  在线图库 v2 每页读取 32 条，可按分类滚动加载，没有作品总量上限；服务未发布 v2 时兼容旧目录。
- 首期真正开机品牌图仅制作/导出与离线工具准备，不能以桌面欢迎图冒充实际开机画面。

## Android 接口与未验证边界

`lib/service/device_desktop/device_platform.dart` 通过
`com.anxcye.anx_reader/device_desktop` 调用集中 Kotlin 适配器。
能力查询区分 `isAoc8r1`、`homeEnabled`、`isDefaultHome`，并明确
`hardwareValidated=false`、`bootWallpaperSupported=false`。

| 能力 | 来源与待验收项 |
| --- | --- |
| 前光 | 两通道最大 255；原厂将 `backlight` 标为 warm、`backlight1` 标为 cold，设置键、等级表与实测见文末 |
| 全刷 | 原厂设置发送 `android.intent.action.WIWOOD_FULLREFRESH`；第三方发送权限和实际效果待验收 |
| 休眠 | Android `screen_off_timeout`；可能需要用户授予修改系统设置权限 |
| 待机图 | 原厂设置写 `/data/misc/standby.png`、`standby_charge.png`、`standby_lowpower.png`；历史检查时覆盖图不存在，系统还有 `/vendor/media/` 默认图 |
| 待机图限制 | 接受阅读方向的 1440×1920 PNG；状态标识合成后逆时针旋转 90°为本机 1920×1440 面板坐标，备份原覆盖状态，失败回退。用户反馈首版锁屏异常，修正版实际显示仍须复验；充满电和合盖行为未验证 |
| 开机图 | 独立 16 MiB `logo` 分区，RKEL/GR04 容器，十项 1920×1440 的 4-bit 负载；实际开机 ID、半字节顺序、黑白极性和旋转未确认 |

待机图使用厂商原有屏保与深度休眠机制，不用常亮页面模拟锁屏。
恢复原图须区分“原来存在覆盖图”与“原来没有覆盖图”；后者删除新增覆盖，回到系统默认。
应用没有 logo 分区写入 API。未来写入前必须审阅候选镜像、独立备份与可执行恢复方案。

### 随机待机图（离线实现）

- 仅 `AOC-8R1 / Android 11 / WT82T0CN20260528` 显示轮换入口；开启要求已知
  的 Magisk 31.1 及 Anx 应用授权。普通导航、导入、查看状态及停止不请求 Root。
- 通过 `ACTION_OPEN_DOCUMENT_TREE` 只读入所选目录第一层的竖版 `1440 × 1920`
  PNG（每张不超过 4 MiB）；验证后保存到工坊，不持续跟踪源文件。手动多选和导入
  共用本机队列，按内容哈希去重。轮换状态不参与书籍同步或系统应用备份。
- 开启后立即准备一张，之后由现有桥接在真实亮屏时准备下一张；桥接不存在或
  错过事件则沿用上一张。轮换前的快照与原图快照分开，校验失败或意外中断暂停
  自动写入。没有新增 Root 授权管理、前台服务、定时器、唤醒锁或分区写入。
- 真机验收仍需验证文件夹选择器、亮屏/休眠时序、电源键、自动休眠、合盖、
  后台、进程终止及不同充电状态；ADB 读回文件不能替代实际面板显示检查。

## 本地验证与继续开发

```sh
flutter test --no-pub test/service/device_desktop test/widgets/device_desktop test/service/wallpaper
python3 -m unittest discover -s test/native -v
flutter analyze --no-pub
flutter build apk --debug --target-platform android-arm64 --no-pub
git diff --check
```

固件仓库执行 `python3 -m unittest discover -s tests -v`。
构建成功不能代替 Android 11 实机兼容、屏幕残影或耗电验收。
离线验证不连接机器；实际设备会话必须有用户请求。本次设备测试不包含刷写分区。

设备回来后的顺序：核对签名兼容升级 → 默认桌面与冷/热 HOME → 阅读进度和原有同步
→ 应用图标和设置入口 → 前光/全刷/休眠 → 屏保备份恢复及充电/低电量
→ deep suspend 与续航 → 开机图只读映射 → 单独安排候选写入和冷启动验收。

此前约 66 分钟拔线关屏观察中系统能正常 deep suspend；这不是整夜续航或新版本节能效果的证明。

## 本次离线交付记录（2026-11-10）

- 29 项 Flutter 回归通过：桌面桥接/状态、书架与应用交互、设备外观偏好、壁纸
  存储/渲染/编辑。包括窄屏状态栏、放大书名、标签切换保留滚动位置。
- 8 项原生事务脚本主机沙箱测试通过，覆盖备份损坏、中断、重复应用、原覆盖不存在、
  应用/恢复失败回退和符号链接拒绝；不能证明 Android 文件标签和厂商加载行为。
- Aoc8R1 仓库 37 项 Python 测试通过。壁纸书法/工牌 PNG 已离线渲染并目视检查。
- 修改范围静态分析无问题；全仓库分析有 37 条其他文件的既有 info 提示。
- Debug APK 构建成功，位于 `build/app/outputs/flutter-apk/app-debug.apk`。
  这是调试签名，尚未核对设备已有安装的签名，不自动安装。
- 本机 Flutter 默认选择的 Java 25 无法运行当前构建链；本次以 JDK 17 显式运行
  Gradle，未修改全局 Flutter 配置：

  ```sh
  cd android
  env JAVA_HOME="$(/usr/libexec/java_home -v 17)" ./gradlew assembleDebug -Ptarget-platform=android-arm64 -Ptarget=lib/main.dart
  ```

未连接或操作设备；HOME、读书进度持久化的端到端过程、屏保、前光、全刷和休眠
均保留为待实机验收项。


## 实机验收记录（2026-11-11）

本机固件 `WT82T0CN20260528`，型号、Android 11 / ARM64、1440×1920、
292/248 dpi 与历史记录一致。使用匹配已有安装的发布证书重签 Debug 测试包，
通过 `install -r` 升级；安装前保留原 APK 和完整应用私有数据备份，没有卸载或清数据。
私人证据、日志、数据库与图片只保存在 Aoc8R1 仓库忽略的
`local/device-tests/2026-11-11-desktop/`，不提交 Git。

| 验收项 | 结果与边界 |
| --- | --- |
| 数据保留 | 升级前后 30 本书、ID 完全一致；测试书最终 CFI、阅读百分比与原值一致 |
| HOME 与回退 | 默认 Anx 书架、内部设置/工坊及外部 Wi-Fi/应用详情返回、停止进程后的冷启动通过；实际切回原厂桌面并再次切回 Anx 通过，原厂组件保留 |
| 阅读 | 打开已有 EPUB、右侧点按翻页、HOME 返回并重开保留新位置；随后左侧翻回原位置 |
| 应用 | 图标显示、搜索筛选、启动系统设置、长按应用详情通过 |
| 前光 | 首次无应用 root 授权时错误可见；在 Magisk 单独授权 Anx 后，56/35 → 128/128 读回一致，最终恢复 56/35；两通道 max 均为 255，冷暖意义待实物确认 |
| 自动休眠 | Android 单应用修改系统设置授权后，10 分钟 → 5 分钟 → 10 分钟，读回 600000 → 300000 → 600000 |
| 工坊 | 默认竖排书法、印章、预览、草稿与成品库可用；实际系统文件选择器导出 1440×1920 PNG 成功，草稿跨升级保留 |
| 待机图 | 普通/充电/低电量三个 1440×1920 PNG 写入，状态文字保留；0644、system:system、system_data_file 标签已核对；备份原缺失状态及校验清单，应用内恢复后三个覆盖路径再次全部不存在 |
| 关屏唤醒 | 系统进入 Asleep / Display OFF 并正常唤醒；不能由此证明面板加载了新图、deep suspend 或功耗 |
| 全刷 | 点击无返回错误，实际面板刷新效果待人工观察 |
| 同步 | 现有配置出现 WebDAV 超时和 CloudBase HTTP 401；未变更账号，云同步未通过验收 |

### 本次修复

- Android `singleTask` 配合 AudioService 缓存引擎就绪状态复用，修复 Activity
  被固件替换后 HOME 通知丢失；外部设置/应用详情使用独立任务。不能据此声称所有
  入口都只存在一个 Android 任务。实现：`AndroidManifest.xml`、`DeviceDesktopBridge.kt`。
- 阅读工作台初始化改为帧后通知，阅读器 dispose 的现有进度保存改为微任务执行，
  修复通知父页面时发生的 build/locked-tree 异常。实现：`ai_reading_workspace.dart`、
  `epub_player.dart`；沿用原控制器与持久化，不新增模型请求。
- 应用列表 `_reload` 使用 void 的 setState 回调，修复把 Future 返回给 Flutter
  导致的恢复生命周期异常。实现：`device_apps_page.dart`；增加刷新/恢复及搜索保留测试。

### 验证与最终状态

- 23 项桌面/壁纸 Flutter 定向测试、33 项阅读工作台/控制器测试通过；后续新增应用
  刷新回归所在的 4 项 Widget 测试通过。
- 8 项原生事务主机沙箱测试、固件仓库 37 项 Python 测试通过；这些不代表真机刷写。
- 改动生命周期文件的 Dart 分析无问题；JDK 17 下最终 Debug APK 构建成功。
- 最终安装版本复测冷启动书架、手动刷新应用、长按打开应用详情及 HOME 返回；
  当前进程日志未见 SEVERE、未处理异常、FATAL 或 RenderFlex 错误。
- 设备留在 Anx 默认桌面；前光 56/35、休眠 10 分钟、原厂待机图恢复。Anx 的
  Magisk root 和修改系统设置单应用授权保留，以便用户使用设备控制；普通读书无需 root。
- 未执行重启、固件更换或 boot/logo 分区写入。开机品牌图仍只有制作/导出和离线工具。

Debug 冷启动有明显等待，不能作为正式版本性能结论。全刷/屏保的真实面板效果、
方向和残影、充电/充满/低电量/合盖，以及非满电整夜挂起与续航仍待验证。
本次未覆盖工牌/海报真机渲染、用户字体/图片导入及分享；此前离线验证记录保留。

### 锁屏异常反馈与修正

用户随后反馈测试图已显示但“旋转、裁切或位置不对”，屏保显示验收改为未通过；文件应用/恢复
测试结论仍保留。只读检查本机四张 `/vendor/media/standby*.png`，均为
1920×1440 / RGBA，文字相对竖屏阅读方向逆时针旋转 90°。首版直接写入竖图，
没有转换面板坐标。`DeviceDesktopBridge.stageWallpaper` 在合成状态文字后增加
逆时针 90°转换；用户预览、编辑和导出仍保留 1440×1920。
该修正匹配本机默认素材格式，不代表其他固件映射；具体屏幕效果须人工复验。

修正版实际应用后读回三张覆盖图，均为 1920×1440；独立 Pillow 比对结果均精确
等于首版对应 PNG 逆时针旋转 90°，未缩放或裁切。关屏状态为 Asleep / Display OFF，
文件权限/标签正常，应用进程日志无新增异常。构建及 8 项原生事务沙箱测试通过。
实物复验反馈另记，不能从像素校验推断面板验收通过。

**实物复验通过：** 用户确认修正版“显示正常，方向与内容都完整”，本次 USB
充电中的书法图方向、边框、印章和底部提示均正常。原先的方向/裁切异常已修复；
普通未充电、充满电、低电量及合盖场景未覆盖，全刷/残影和续航仍待验证。
测试结束恢复原厂待机覆盖状态，修正版应用保留安装。

### 工坊继续验收

继续测试工牌照片导入时，实机发现重置裁剪坐标抛出
`type 'int' is not a subtype of type 'double'`。`WallpaperDocument.copyWith`
的后续命名参数原本隐式为 dynamic，传入字面量 0 后在构造 double 字段时失败。
现为各命名参数显式声明类型；新增“更换照片后重置并持久化裁剪坐标”回归，
修复前复现同样错误、修复后通过。12 项壁纸服务/Widget 测试、相关 Dart 分析和
Debug APK 构建通过；保留数据安装后继续实机复测。

设备的 `uiautomator dump` 在 Material Files 选择器中另有空节点崩溃，属于抓取
工具异常；使用仅在本次私有目录保存的临时 UiAutomation 读取工具绕过，没有修改
Anx、文件管理器或系统的无障碍设置。

修正版实机复测完成：

- 工牌通过系统选择器导入合成灰度测试照片和 OFL 字体，保存草稿、生成预览、
  导出 PNG 均成功。导出文件可完整解码，为 1440×1920、41,366 bytes；预览中的
  中文单位/职位、姓名、照片及边框完整。测试照片不含私人信息。
- 删除本次放入 Download 的照片和字体源文件后，返回工坊重新打开工牌草稿并
  再次生成成功，照片和导入字体仍正常，确认应用内素材副本可继续使用。
- 开机海报使用默认中文标题“读书，遇见更大的世界”，切换横版后保存草稿、生成
  预览和通过系统选择器导出成功。PNG 可完整解码，为 1920×1440、44,772 bytes；
  中文及边框完整，横版预览没有“设为待机锁屏”入口。这里只验证图片制作/导出，
  没有写入 boot/logo，也没有重启设备。
- 当前进程日志未发现 SEVERE、FATAL EXCEPTION、Unhandled Exception、RenderFlex
  或本次类型错误。未测试分享发送、所有长文本/裁剪组合，也未将预览截图等同于
  工牌/海报的待机面板实物验收。
- 最终 HOME 回到 Anx 书架；再次读回前光 56/35、休眠 600000，三个待机覆盖文件
  全部不存在。保留生成的本机草稿、作品和 Download 导出示例，删除本次导入源文件
  与设备上的临时 UI 抓取 jar。证据及校验值仍只存私有忽略目录。

当前设备保留含上述照片导入修复的兼容签名 Debug 测试包。后续仍需验证既有云同步
配置、其他电源状态的待机图、实际全刷/残影、非满电长期挂起与正式版性能。


## 最新源码 Release 与墨水屏 UI 复验（2026-11-11）

本次按用户要求从当前本地 anx-reader 工作区构建 ARM64 Release，版本
**1.16.0（6328）**，使用与设备原安装相同的发布证书，以 `install -r` 保留数据升级。
这是当前工作区源码构建，未把版本号等同于上游最新发布。安装前再次备份原 APK、
完整应用私有数据并检查归档。设备安装 APK 的 SHA256 与最终优化产物完全一致，
包未含 DEBUGGABLE 标志；不再是上节的 Debug 测试包。

### 本次界面修正

- 基线 Release 中书架三个阅读状态筛选呈现黑底黑字，文字不可读。E-INK 模式
  明确使用白底黑字黑边，选中后黑底白字与白色勾选；补全桌面的黑白主题容器色。
- 封面使用实黑边框，默认封面去掉低透明度装饰水印；同步状态以黑色不同形状区分。
- 降低动态效果或系统禁用动画时，同步按钮与检查/上传/下载状态使用静态图标，
  避免持续旋转/进度动画。普通显示配置保留彩色和动画。
- E-INK 阅读菜单展开时取消覆盖整页的灰色遮罩，保留原点击关闭机制；阅读进度、
  时间等信息使用不透明文字。没有添加自动全刷，也未改动用户阅读排版。

对应代码为 `bookshelf_page.dart`、`device_desktop_shell.dart`、`book_cover.dart`、
`book_sync_status_icon.dart`、`sync_button.dart`、`reading_page.dart` 与
`epub_player.dart`。设计规则同步记录于 DESIGN 和 feature-map。

### 验证结果

- 新增 Widget 回归先复现筛选文字对比度 1:1，修复后覆盖未选中、选中、再次取消，
  对比度均至少 7:1；另验证低动态同步图标没有连续调度帧，普通配置仍保留动画。
- 17 项桌面服务、桌面 Widget 和设备显示配置测试通过；上述 7 个实现文件及新增
  测试的定向分析无问题；JDK 17 下 ARM64 Release 构建成功。
- 最终安装版实际检查书架筛选开关、四列应用图标、设备设置、全刷入口、HOME
  返回和停止进程后的书架冷启动。截图中标签、边框与文字清楚，未见布局溢出。
  全刷入口调用未返回错误，面板实际闪刷与残影效果仍须人工观察。
- 实际打开已有 EPUB，双栏排版与原进度保留；菜单展开后截图底色为白色，底部
  信息清楚。点按下一页从 4/7、7.32% 到 5/7、7.34%，再翻回 4/7、7.32%。
- 停止应用后再次读取数据库：仍为 30 本书、全部 ID 相同，所有书的标题、文件路径、
  精确阅读位置与百分比均与安装前一致。前光 56/35、休眠 600000、默认 HOME 为
  Anx，三个待机覆盖文件仍不存在。
- 当前测试进程日志未发现 SEVERE、FATAL EXCEPTION、Unhandled Exception、
  RenderFlex 或类型错误。既有云同步问题没有在本次修复或重新验收。

私人 APK、截图、日志和数据校验保存在 Aoc8R1 忽略目录
`local/device-tests/2026-11-11-ui-latest/`。截图不能证明真实墨水屏残影、刷新速度或
续航；本次没有刷写固件、修改开机 logo 或重启设备。

本次临时 UI 抓取 jar 已从设备移除，未修改无障碍设置；最终安装保留上述 Release。

### Release UI 实物反馈（2026-11-11）

用户在最终 Release 安装后，按提示观察书架/应用/设置切换及手动全屏刷新，确认
“文字清楚，切页正常，全刷有效”。本次界面清晰度、切页显示和手动全刷实物验收
通过；该反馈不扩大为所有页面/图片的残影测试、刷新速度测量或长期续航结论。

## EINK 中心与前光控制移植（2026-11-11）

本机 `WT82T0CN20260528` 的 `/system_ext/priv-app/WeSystemUI/WeSystemUI.apk`
已只读提取并检查 `EinkSettingsProvider`、`EinkSettingsManager`、
`EinkAppBleachSettingDialog`、`SeekBarControlLayout`。下列接口限于该固件。

| 功能 | 原厂接口 / 数值 |
| --- | --- |
| 应用配置 | `content://com.android.systemui.eink/einksettings`，只选择 `package_name = ?`，参数为 Anx 自身包名 |
| 激活配置 | 查询 `content://com.android.systemui.eink/einksettingsupdate`；必须使用 null projection，原厂实现内部读取完整列，否则会出现 CursorWindow 列索引 -1 |
| 深色/浅色 | `app_darker` / `app_lighter`，0–100；激活后为 `debug.sf.darker` / `debug.sf.lighter` |
| 高清/普通/快速/极速 | `(refresh_mode, refresh_mode_hd)` 分别为 `(7,1)` / `(7,0)` / `(0,0)` / `(13,0)`；HD 属性为 `persist.eink.16emu256` |
| 实际刷新模式 | 本固件 framework 的 `EinkManager.setMode/getMode` 使用 `sys.eink.mode`；普通 shell 读属性无权限时会返回空，Java getter 可能退回默认 7，验证应以 root 读回为准 |
| 漂白与高亮 | `app_bleach_mode`、`app_bleach_text_plus`；运行时 `app_bleach_filter` 与 secure `high_text_contrast_enabled`，由原厂 provider 激活 |
| 颜色阈值 | 背景 `app_bleach_bg_color`、图标 `app_bleach_icon_color` 0–255，封面 `app_bleach_cover_color` 0–150 |
| 应用 DPI | `is_dpi_setting` / `app_dpi`；隐藏 PM `setAppDpiToMap`、`setAppDpiToXML`，再发送 `com.rockchip.eink.appcustom`、extra `control_type=dpi`。应用限制 120–640；关闭传 -1，不改全局 density |
| 前光通道 | 原厂源码将 `screen_brightness1` 标为 cold，`screen_brightness` 标为 warm；对应本机 `backlight1` / `backlight`。这是固件映射，不是实物冷暖或 Kelvin 标定 |
| 前光模式 | `screen_brightness_mode_status`：0 自定义、1 熄灯、2 白天、3 黑夜 |
| 自定义记忆 | `screen_brightness_cold_custom` / `screen_brightness_warm_custom` 保存 0–25 等级，离开自定义前保存当前两通道，切回恢复 |
| 预设来源 | 运行时读取 SystemUI 的 `quick_settings_brightness_{cold,warm}_{off,day,night}` 与 `def_screen_{cold_brightness,brightness}` 整数资源；本机分别为 0、9、5，默认 6 |

0–25 等级沿用原厂非线性表：
`0,12,18,20,24,30,35,40,46,56,66,76,87,90,104,118,134,142,162,184,192,202,212,222,232,255`。
原数组首项 10，但原厂转换函数对等级 0 显式返回 0。亮度取两通道较高等级，色温
通过两通道配比表示，不显示未经标定的 Kelvin 数字。

现代第三方应用直接写上述私有设置会抛出
`You cannot keep your settings in the secure settings.`，普通修改系统设置授权不足。
前光因此复用已有显式 root 操作边界，只允许固定键名和整数值；读页面不请求 root。
实际检查发现 System brightness=0 时暖光 sysfs 会被系统亮度链路钳到 10，不能仅
读 Settings 就断言熄灯；适配器同时写入并核对两个有效硬件通道，失败恢复设置和
操作前的硬件值。DPI 的 root helper 只允许 root UID、本机型号、固定 Anx 包名及
合法数值，复用原厂 PM API，不使用硬编码 Binder transaction、不修改其他应用。

界面入口：设备桌面 → 设置 → **EINK 中心** / **亮度与色温**。
滑块松手才写入，失败显示错误并要求重新读取；高级面板在保存时保持展开。
EINK 修改仅针对 Anx 的原厂应用配置；前光属于设备全局设置，与下拉控制中心共用。
这些参数不随书籍或跨设备偏好同步，不新增 AI 调用、常驻任务或自动全刷。

### 本次移植的验证结果

- 最终为匹配原签名的 ARM64 Release 1.16.0（6328），保留数据覆盖安装；设备
  APK SHA256 与最终构建完全一致。没有卸载、清数据、重启或分区刷写。
- 实际点按高清/普通/快速/极速，应用行的 mode/HD 配对正确；root 读回系统模式
  7 / 0 / 13 与 HD 开关，深浅增强 63/0 → 66/3 同步到运行时属性。
- 漂白开关、文字高亮开关及背景/图标/封面阈值实际写入；读回
  `app_bleach_filter=1,11,6,11`、高亮 secure=1，关闭后高亮恢复 0。
  最终恢复原阈值 255/0/0、深浅 63/0、普通模式与关闭漂白/高亮。
- DPI 以 292 启用，界面实际重新加载并放大；关闭恢复原全局 248 dpi 下的布局，
  PM helper 的 `getAppDpi` 分别校验 292 / -1。测试新增的 Anx DPI XML 项已清理，
  原 XML 逐字节恢复；其他应用 DPI 未改动，Anx 原厂行恢复 app_dpi=-1/关闭。
- 最终 APK 的前光实测：熄灯 Settings 和 sysfs 均 0/0，白天 56/56、黑夜 30/30，
  切回自定义可恢复 35（cold）/56（warm）；亮度等级 8 的两端色温读回 cold/warm
  46/0 和 0/46，默认等级 6 为 35/35。该结果证明有效通道读写，不冒充实物色温标定。
- 实际打开原厂下拉控制中心，Eink 中心显示 Anx 写入的深浅 66/3；原厂切换白天，
  返回 Anx 页面读到白天、亮度 9、色温中点，两边共用配置得到实测确认。
- 23 项桌面/设备显示 Flutter 回归、4 个文件定向分析、8 项原生壁纸事务回归与
  最终 Release 构建通过；修复实际写入期间高级面板自动折叠，新增延迟写入回归。
- 最终检查仍为 30 本书；全部 ID、标题、文件、精确阅读位置、百分比、作者、分组、
  删除标记与文件 MD5 均与安装前相同。当前最终测试进程无 FATAL、Unhandled 或
  RenderFlex。休眠 600000、默认 HOME 为 Anx、三个待机覆盖图仍不存在。
- 测试前 Settings warm/cold 为 56/35，而有效 sysfs 是 88/35；两者分开保存和恢复，
  没有把旧会话的硬件 56/35 当作本次原值。预设记忆两值 0、模式 0 也已恢复。

### 新增控制的实物反馈（2026-11-11）

用户在最终安装版的“亮度与色温”及 EINK 中心观察后，确认“亮灭、冷暖和模式显示正常”。
本次前光亮灭、冷暖调节和所观察的模式显示实物验收通过。该反馈不扩大为绝对色温
标定、所有模式/图片的残影测量或长期续航结论。之前“文字清楚，切页正常，全刷有效”
的反馈仍单独归属上一轮 Release UI/手动全刷验收。

临时 UI/模式抓取 jar 在交付前移除。备份、APK、截图、日志和比对证据只保存于
Aoc8R1 忽略目录 `local/device-tests/2026-11-11-eink-center/`。

### Magisk 授权通知降噪（2026-11-11）

用户反馈“Anx Reader 已被授予超级管理器权限”提示过于频繁，要求关闭。
本机 Magisk `policies` 中 Anx 的 `notification` 原为 1，已只将该应用改为 0；
读回确认 `policy=2`（允许）、`until=0`、`logging=1` 保持原值，其他应用策略逐项
摘要比对未变化。关闭的是授权提示，不撤销 Root、不关闭日志，也不改变全局通知。
前光操作包含多次显式 su 调用，原配置下可能连续提示。此次没有修改应用代码、
前光参数或设备界面；未另外触发前光操作检查实物提示，后续使用中观察。
原策略与恢复 SQL 只保存在本地忽略目录，不把设备 UID 写入公共文档。


## 系统 Wi-Fi 休眠策略（2026-11-18）

电池诊断发现当前原厂策略为 `wifi_sleep_policy=1`、
`persist.wifi.sleep.delay.ms=2147483647`（原厂“永不断开”），扫描常开为 0。
约数天待机消耗较高，但还没有断网对照，不能认定 Wi-Fi 是唯一原因。
只读提取本机 `services.jar` 后确认 ConnectivityService 创建厂商
`com.android.server.connectivity.WifiSleepController`，运行日志亦有对应记录。
Android 11 标准接口虽然弃用了 wifi_sleep_policy，本固件自定义控制器仍读取它。

系统机制（源码结论，实测覆盖另记）：

- 关屏时记住 Wi-Fi 原开关状态；policy 0 不区分充电、1 仅未充电、2 不安排 Wi-Fi
  休眠闹钟。根据 delay 属性安排 `AlarmManager.set(RTC_WAKEUP)`，时间不是精确保证。
- 超时且仍关屏时关闭原先开启的 Wi-Fi，设置 sleep flag；亮屏取消闹钟并恢复原先
  开启的 Wi-Fi。实际重连还取决于已保存网络的可用性；原本关闭的 Wi-Fi 保持关闭。
- 充电事件仅更新变量，不重新安排或取消已有闹钟。修改策略和休眠中插拔电源后，
  需要亮屏再关屏才按当前配置运行。无需重启的结论来自源码，非重启验收。

Anx 入口：**设备设置 → 网络与应用 → Wi-Fi 休眠策略**。首次进入不读取 Root；
点击“读取系统设置（需要 Root）”后显示当前值。可应用 5/10/15/30/60 分钟或联网待机；
前者写 policy 1，后者写 policy 2 和原厂最大延迟。没有默认自动启用。
明确应用前先把原始 policy 和 delay 持久化至 Android noBackupFilesDir，反复应用不
覆盖首次原值；提供“恢复首次修改前配置”，读回成功后删除原值备份。空属性恢复为
空值，保持 SystemProperties 的原默认语义；缺失的 Global 键通过 delete 还原。
备份校验固件指纹，不跨设备/跨固件复制，不进入 Flutter 偏好或书籍/云同步。

适配器仅支持 AOC-8R1、Android 11、WT82T0CN20260528。复用已有单线程 worker 和
root 执行器，固定两个参数与原厂合法延迟，读回失败在同一 shell 事务内尝试恢复操作前
配置；失败提示要求重新读取。没有常驻服务、轮询、额外唤醒锁、广播监听器或定时器。

离线验证：19 项原生主机测试（含新增 11 项 Kotlin 适配器事务测试）及 28 项 Flutter
桌面/显示定向回归通过。Kotlin 主机测试实际执行生产适配器和嵌入的 shell 事务，覆盖
备份失败、非法延迟、无写入读操作、进程重启后的原值、二次写失败/静默丢失回退、
恢复失败保留备份、空值恢复和跨固件/损坏备份拒绝；不将其当作硬件验收。

### 本轮真机结果与最终状态

- 已构建并保留数据安装 ARM64 Release 1.16.0（6328），与原发布证书一致，设备 APK
  SHA256 与最终构建一致；构建 47,779,558 bytes。本轮安装仅内部测试，未发布或推送。
  原 APK 和完整应用私有数据 tar 已独立保存并遍历验证（273 个文件）。首次设备端
  gzip 备份超时，已换为未压缩传输并验证成功，残缺压缩产物已删除。
- 实际从设置进入页面，读取显示原联网待机。只选择 5 分钟时原参数不变，明确应用后
  root 读回 policy=1 / delay=300000，首次原值备份为 1 / 2147483647。
- 强制停止并重开 Anx 后，原值备份逐字节不变；重进页面读取后，恢复按钮仍可用。
  点恢复后读回原值且备份移除。随后另外实际应用联网待机，读回 policy=2 /
  delay=2147483647，再恢复 1 / 2147483647，两个参数均得到写入验证。
- 当前 USB 连接在该机报告 AC 充电。真实关屏后 PowerManager 为 Asleep / Display
  OFF，Wi-Fi 保持开启，控制器收到 SCREEN_OFF、isWifiOpen=true，但没有安排断网
  闹钟；唤醒有 SCREEN_ON / exitSleepState。此项只验证充电分支。
- 手动关闭 Wi-Fi 后，完整关屏/唤醒周期的控制器记录 isWifiOpen=false，唤醒后
  仍为关闭；测试后已恢复开启。一次约两秒的快速切换曾读到恢复为开启，且未取得
  对应控制器屏幕事件；不能宣称所有快速切换时序已通过，需要另行复验。
- 最终仍为 30 本书，tb_books 全部字段（含位置/进度）逐项与安装前一致；Wi-Fi
  开关、策略/延迟、扫描常开、休眠时间、两路前光设置/硬件值、默认 HOME 全部与
  本次基线一致。当前测试进程日志未发现 FATAL EXCEPTION、Unhandled Exception、
  RenderFlex overflow 或 SEVERE；临时 UI 抓取 jar 已移除，设备回到 Anx 书架。
- 最终 4 个相关 Dart 文件分析及 git diff --check 通过；19 项原生事务测试、28 项
  Flutter 桌面/显示回归通过，文案调整后的新增 5 项页面回归再次通过。截图中
  黑白文字/边框完整，无布局溢出；未把截图当作面板残影验收。

**未完成：** 拔线关屏后约 5 分钟自动断网、由系统断网后唤醒恢复/真实重连、不同网络
环境及短周期切换的全面复测、24 小时续航对照。充电下测试不能替代这些分支，尚无
长期省电收益结论。最终保持用户原来的联网待机配置，用户可在新页面主动选择 5 分钟。
没有伪造充电状态或屏幕广播，没有重置电池统计、重启、刷写分区或新增后台守护进程。

证据、截图、日志和备份只保存于 Aoc8R1 忽略目录
`local/device-tests/2026-11-18-wifi-sleep/`。实现位于隔离工作树的
`codex/aoc8r1-wifi-sleep` 分支，未修改主工作区正在进行的 native Android 开发。
