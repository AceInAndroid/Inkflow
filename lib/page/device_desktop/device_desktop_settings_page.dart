import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/page/device_desktop/desktop_strings.dart';
import 'package:anx_reader/page/device_desktop/device_eink_page.dart';
import 'package:anx_reader/page/device_desktop/device_wifi_sleep_page.dart';
import 'package:anx_reader/page/home_page/settings_page.dart';
import 'package:anx_reader/page/settings_page/ai.dart';
import 'package:anx_reader/page/settings_page/wireless_transfer.dart';
import 'package:anx_reader/page/wallpaper/wallpaper_workshop_page.dart';
import 'package:anx_reader/service/device_desktop/device_desktop_controller.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:anx_reader/utils/env_var.dart';
import 'package:flutter/material.dart';

class DeviceDesktopSettingsPage extends StatefulWidget {
  const DeviceDesktopSettingsPage({super.key, this.controller});
  final DeviceDesktopController? controller;

  @override
  State<DeviceDesktopSettingsPage> createState() =>
      _DeviceDesktopSettingsPageState();
}

class _DeviceDesktopSettingsPageState extends State<DeviceDesktopSettingsPage>
    with WidgetsBindingObserver {
  late final controller = widget.controller ?? DeviceDesktopController.instance;
  DevicePlatform get platform => controller.platform;
  int? _sleep;
  bool _busy = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _load();
  }

  Future<void> _load() async {
    try {
      await controller.initialize();
      await controller.refresh();
      if (controller.available) {
        final sleep = await platform.getSleepTimeout();
        if (mounted) setState(() => _sleep = sleep);
      }
    } catch (error) {
      if (mounted) setState(() => _error = error.toString());
    }
  }

  Future<void> _run(Future<void> Function() action) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await action();
    } catch (error) {
      if (mounted) setState(() => _error = error.toString());
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _openWorkshop() => Navigator.of(context).push(MaterialPageRoute<void>(
        builder: (_) => const WallpaperWorkshopPage(),
      ));

  void _openSettings(BuildContext context, Widget page) {
    final themedPage = InheritedTheme.captureAll(context, page);
    Navigator.of(context).push(MaterialPageRoute<void>(
      builder: (_) => themedPage,
    ));
  }

  Future<void> _toggleDesktop(bool value) async {
    if (!value) {
      final confirmed = await showDialog<bool>(
          context: context,
          builder: (context) => AlertDialog(
                title: Text(
                    desktopText(context, '退出设备桌面模式？', 'Leave desktop mode?')),
                content: Text(desktopText(
                    context,
                    '关闭后将由系统选择其他桌面。书籍、阅读进度和壁纸会保留。',
                    'Android will select another home app. Your books, progress and wallpapers are retained.')),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(context, false),
                      child: Text(desktopText(context, '取消', 'Cancel'))),
                  FilledButton(
                      onPressed: () => Navigator.pop(context, true),
                      child: Text(desktopText(context, '关闭', 'Turn off'))),
                ],
              ));
      if (confirmed != true || !mounted) return;
    }
    await _run(() async {
      await controller.setEnabled(value);
      if (value) await platform.requestDefaultHome();
    });
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
        animation: controller,
        builder: (context, _) => ListView(
          padding: const EdgeInsets.fromLTRB(16, 8, 16, 32),
          children: [
            _heading(context, '设备桌面', 'Device desktop'),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: Text(
                  desktopText(context, '以书架作为桌面', 'Use bookshelf as home')),
              subtitle: Text(desktopText(context, '仅此设备生效，不随书籍同步',
                  'Only this device; excluded from reading sync')),
              value: controller.enabled,
              onChanged: controller.available && !_busy && !controller.busy
                  ? _toggleDesktop
                  : null,
            ),
            if (controller.enabled)
              ListTile(
                contentPadding: EdgeInsets.zero,
                leading: const Icon(Icons.home_outlined),
                title: Text(desktopText(context, '默认桌面', 'Default home app')),
                subtitle: Text(controller.isDefaultHome
                    ? 'Anx Reader'
                    : desktopText(
                        context, '点击选择 Anx Reader', 'Choose Anx Reader')),
                onTap: _busy ? null : () => _run(platform.requestDefaultHome),
              ),
            const Divider(),
            _heading(context, '传书与阅读', 'Transfer & reading'),
            ListTile(
              leading: const Icon(Icons.wifi_tethering),
              title: Text(L10n.of(context).settingsWirelessTransfer),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => _openSettings(
                  context, const WirelessTransferPage(embedded: false)),
            ),
            if (EnvVar.enableAIFeature)
              ListTile(
                leading: const Icon(Icons.auto_awesome),
                title: Text(L10n.of(context).settingsAi),
                trailing: const Icon(Icons.chevron_right),
                onTap: () => _openSettings(
                  context,
                  Scaffold(
                    appBar: AppBar(title: Text(L10n.of(context).settingsAi)),
                    body: const SafeArea(top: false, child: AISettings()),
                  ),
                ),
              ),
            ListTile(
              leading: const Icon(Icons.menu_book_outlined),
              title: Text(
                  desktopText(context, '阅读与同步设置', 'Reading & sync settings')),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => _openSettings(
                  context,
                  const SettingsPage(
                      showBackButton: true, showTransferAndAi: false)),
            ),
            const Divider(),
            _heading(context, '壁纸与屏保', 'Wallpapers & screensaver'),
            ListTile(
              leading: const Icon(Icons.draw_outlined),
              title: Text(desktopText(context, '壁纸工坊', 'Wallpaper workshop')),
              subtitle: Text(desktopText(context, '离线制作工牌、毛笔书法与开机海报',
                  'Offline badges, brush calligraphy and boot posters')),
              onTap: _openWorkshop,
            ),
            ListTile(
              leading: const Icon(Icons.lock_outline),
              title: Text(desktopText(context, '待机锁屏壁纸', 'Standby wallpaper')),
              subtitle: Text(desktopText(context, '导入图片或使用模板，预览后应用',
                  'Import or create an image, preview and apply')),
              onTap: _openWorkshop,
            ),
            ListTile(
              leading: const Icon(Icons.power_settings_new),
              title: Text(desktopText(context, '开机品牌画面', 'Boot brand image')),
              subtitle: Text(desktopText(context, '可制作与导出；设备应用尚未开放',
                  'Create and export; device application is not available yet')),
              onTap: _openWorkshop,
            ),
            if (controller.available)
              ListTile(
                leading: const Icon(Icons.restore),
                title: Text(desktopText(
                    context, '恢复原锁屏壁纸', 'Restore original standby image')),
                onTap: _busy
                    ? null
                    : () async {
                        final confirmed = await showDialog<bool>(
                            context: context,
                            builder: (context) => AlertDialog(
                                  title: Text(desktopText(context, '恢复原锁屏壁纸？',
                                      'Restore the original standby image?')),
                                  actions: [
                                    TextButton(
                                        onPressed: () =>
                                            Navigator.pop(context, false),
                                        child: Text(desktopText(
                                            context, '取消', 'Cancel'))),
                                    FilledButton(
                                        onPressed: () =>
                                            Navigator.pop(context, true),
                                        child: Text(desktopText(
                                            context, '恢复', 'Restore'))),
                                  ],
                                ));
                        if (confirmed == true && mounted) {
                          await _run(platform.restoreStandbyWallpaper);
                        }
                      },
              ),
            const Divider(),
            if (controller.available) ...[
              _heading(context, '屏幕与休眠', 'Display & sleep'),
              for (final lightOnly in [false, true])
                ListTile(
                  leading:
                      Icon(lightOnly ? Icons.light_mode_outlined : Icons.tune),
                  title: Text(lightOnly
                      ? desktopText(
                          context, '亮度与色温', 'Light & color temperature')
                      : desktopText(context, 'EINK 中心', 'EINK center')),
                  subtitle: Text(lightOnly
                      ? desktopText(
                          context, '熄灯、白天、黑夜与自定义', 'Off, Day, Night and Custom')
                      : desktopText(context, '深浅增强、刷新模式与显示优化',
                          'Enhancement, refresh modes and display optimization')),
                  onTap: _busy
                      ? null
                      : () => Navigator.of(context).push(
                          MaterialPageRoute<void>(
                              builder: (_) => InheritedTheme.captureAll(
                                  context,
                                  DeviceEinkPage(
                                      platform: platform,
                                      lightOnly: lightOnly)))),
                ),
              ListTile(
                leading: const Icon(Icons.refresh),
                title:
                    Text(desktopText(context, '全屏刷新', 'Full screen refresh')),
                onTap: _busy ? null : () => _run(platform.fullRefresh),
              ),
              if (_sleep != null)
                ListTile(
                  leading: const Icon(Icons.bedtime_outlined),
                  title: Text(desktopText(context, '自动休眠', 'Automatic sleep')),
                  trailing: DropdownButton<int>(
                    value: _sleep,
                    items: {
                      60000,
                      120000,
                      300000,
                      600000,
                      1800000,
                      2147483647,
                      _sleep!
                    }
                        .map((value) => DropdownMenuItem(
                              value: value,
                              child: Text(value == 2147483647
                                  ? desktopText(context, '永不', 'Never')
                                  : '${value ~/ 60000} ${desktopText(context, '分钟', 'min')}'),
                            ))
                        .toList(),
                    onChanged: _busy
                        ? null
                        : (value) {
                            if (value != null) {
                              _run(() async {
                                await platform.setSleepTimeout(value);
                                if (mounted) setState(() => _sleep = value);
                              });
                            }
                          },
                  ),
                ),
              const Divider(),
            ],
            _heading(context, '网络与应用', 'Network & apps'),
            if (controller.available)
              ListTile(
                leading: const Icon(Icons.wifi_off_outlined),
                title: Text(
                    desktopText(context, 'Wi-Fi 休眠策略', 'Wi-Fi sleep policy')),
                subtitle: Text(desktopText(context, '休眠断网、唤醒恢复与原配置还原',
                    'Sleep disconnect, wake restore and original configuration')),
                trailing: const Icon(Icons.chevron_right),
                onTap: _busy
                    ? null
                    : () => Navigator.of(context).push(MaterialPageRoute<void>(
                        builder: (_) => InheritedTheme.captureAll(
                            context, DeviceWifiSleepPage(platform: platform)))),
              ),
            for (final (destination, icon, chinese, english) in [
              ('wifi', Icons.wifi, 'Wi-Fi', 'Wi-Fi'),
              ('bluetooth', Icons.bluetooth, '蓝牙', 'Bluetooth'),
              ('applications', Icons.apps, '应用管理', 'Manage apps'),
            ])
              ListTile(
                leading: Icon(icon),
                title: Text(desktopText(context, chinese, english)),
                trailing: const Icon(Icons.chevron_right),
                onTap: _busy
                    ? null
                    : () =>
                        _run(() => platform.openSystemSettings(destination)),
              ),
            if (_error != null)
              Padding(
                  padding: const EdgeInsets.all(12),
                  child: Text(
                    '${desktopText(context, '操作未完成', 'Operation not completed')}: $_error',
                  )),
            if (_busy)
              Padding(
                  padding: const EdgeInsets.all(12),
                  child: Text(desktopText(context, '正在处理…', 'Working…'))),
          ],
        ),
      );

  Widget _heading(BuildContext context, String chinese, String english) =>
      Padding(
        padding: const EdgeInsets.symmetric(vertical: 16),
        child: Text(desktopText(context, chinese, english),
            style: Theme.of(context)
                .textTheme
                .titleLarge
                ?.copyWith(fontWeight: FontWeight.bold)),
      );
}

/// Entry is hidden on ordinary phones and other platforms.
class DeviceDesktopEntryTile extends StatefulWidget {
  const DeviceDesktopEntryTile({super.key});

  @override
  State<DeviceDesktopEntryTile> createState() => _DeviceDesktopEntryTileState();
}

class _DeviceDesktopEntryTileState extends State<DeviceDesktopEntryTile> {
  final controller = DeviceDesktopController.instance;

  @override
  void initState() {
    super.initState();
    controller.initialize().catchError((Object _) {});
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
        animation: controller,
        builder: (context, _) => !controller.available
            ? const SizedBox.shrink()
            : ListTile(
                leading: const Icon(Icons.desktop_windows_outlined),
                title: Text(desktopText(
                    context, '设备桌面与壁纸', 'Device desktop & wallpapers')),
                subtitle: Text('AOC 8R1'),
                onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(
                    builder: (context) => Scaffold(
                          appBar: AppBar(
                              title: Text(desktopText(
                                  context, '设备设置', 'Device settings'))),
                          body: const DeviceDesktopSettingsPage(),
                        ))),
              ),
      );
}
