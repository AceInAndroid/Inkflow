import 'package:anx_reader/page/device_desktop/desktop_strings.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter/material.dart';

class DeviceWifiSleepPage extends StatefulWidget {
  const DeviceWifiSleepPage({super.key, required this.platform});
  final DevicePlatform platform;

  @override
  State<DeviceWifiSleepPage> createState() => _DeviceWifiSleepPageState();
}

class _DeviceWifiSleepPageState extends State<DeviceWifiSleepPage>
    with WidgetsBindingObserver {
  static const _never = 2147483647;
  static const _delays = [300000, 600000, 900000, 1800000, 3600000, _never];
  Map<String, dynamic>? _settings;
  int _selection = 300000;
  bool _busy = false;
  String? _error;
  String? _notice;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    // Root is requested only by the explicit read/apply/restore buttons.
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.paused && !_busy) {
      setState(() {
        _settings = null;
        _notice = null;
      });
    }
  }

  Future<void> _run(Future<Map<String, dynamic>> Function() action,
      {bool changed = false}) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
      _notice = null;
    });
    try {
      final settings = await action();
      if (!mounted) return;
      setState(() {
        _settings = settings;
        final delay = settings['delayMillis'];
        _selection = settings['policy'] == '2' ||
                settings['policy'] == 'null' ||
                delay == _never
            ? _never
            : (_delays.contains(delay) ? delay as int : 300000);
        if (changed) {
          _notice = desktopText(context, '已写入并校验，下次休眠生效。',
              'Saved and verified. Takes effect on the next sleep cycle.');
        }
      });
    } catch (error) {
      if (mounted) {
        setState(() {
          _settings = null;
          _error = error.toString();
        });
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String _label(int delay) => delay == _never
      ? desktopText(context, '联网待机', 'Connected standby')
      : '${delay ~/ 60000} ${desktopText(context, '分钟', 'min')}';

  String _current() {
    final policy = _settings!['policy'];
    final delay = _settings!['delayMillis'] as int;
    if (policy == '2' || policy == 'null' || delay == _never) {
      return _label(_never);
    }
    final timing = _delays.contains(delay)
        ? _label(delay)
        : '$delay ${desktopText(context, '毫秒（系统自定义）', 'ms (system custom)')}';
    return switch (policy) {
      '1' => desktopText(context, '未充电休眠 $timing 后断网',
          'Disconnect after $timing asleep, while unplugged'),
      '0' => desktopText(context, '休眠 $timing 后断网（包括充电时）',
          'Disconnect after $timing asleep, including while charging'),
      _ => desktopText(context, '系统策略 $policy，延迟 $timing',
          'System policy $policy, delay $timing'),
    };
  }

  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(
            title:
                Text(desktopText(context, 'Wi-Fi 休眠策略', 'Wi-Fi sleep policy'))),
        body: ListView(
          padding: const EdgeInsets.all(20),
          children: [
            Text(desktopText(
                context,
                '由系统在未充电休眠后关闭 Wi-Fi，唤醒时恢复休眠前开启的 Wi-Fi，并尝试连接已保存的网络。充电状态进入休眠时保持联网；休眠前手动关闭的 Wi-Fi 保持关闭。',
                'The system disconnects Wi-Fi after sleeping while unplugged. Wake restores Wi-Fi if it was on before sleep, then attempts to reconnect to a saved network. Entering sleep while charging keeps Wi-Fi connected; manually disabled Wi-Fi stays off.')),
            const SizedBox(height: 12),
            Text(desktopText(
                context,
                '休眠断网期间同步和在线服务会暂停。更改从下次休眠开始生效；休眠中插拔电源后需唤醒再休眠以更新策略。系统实际断网时间可能稍有延迟。',
                'Sync and online services pause while disconnected. Changes apply from the next sleep cycle. After plugging or unplugging during sleep, wake then sleep again to update the policy. System disconnect timing may vary.')),
            const SizedBox(height: 12),
            OutlinedButton(
                onPressed: _busy
                    ? null
                    : () => _run(widget.platform.readWifiSleepSettings),
                child: Text(desktopText(context, '读取系统设置（需要 Root）',
                    'Read system settings (requires root)'))),
            if (_settings != null) ...[
              const Divider(height: 32),
              Text('${desktopText(context, '当前', 'Current')}: ${_current()}'),
              const SizedBox(height: 16),
              DropdownButtonFormField<int>(
                initialValue: _selection,
                key: ValueKey(_settings),
                isExpanded: true,
                decoration: InputDecoration(
                    labelText: desktopText(context, '未充电休眠后断网',
                        'Disconnect after sleep while unplugged'),
                    border: const OutlineInputBorder()),
                items: _delays
                    .map((delay) => DropdownMenuItem(
                        value: delay, child: Text(_label(delay))))
                    .toList(),
                onChanged: _busy
                    ? null
                    : (value) => setState(() => _selection = value!),
              ),
              const SizedBox(height: 12),
              FilledButton(
                  onPressed: _busy
                      ? null
                      : () => _run(
                          () =>
                              widget.platform.setWifiSleepSettings(_selection),
                          changed: true),
                  child: Text(desktopText(context, '应用策略', 'Apply policy'))),
              if (_settings!['hasOriginal'] == true)
                OutlinedButton(
                    onPressed: _busy
                        ? null
                        : () => _run(widget.platform.restoreWifiSleepSettings,
                            changed: true),
                    child: Text(desktopText(context, '恢复首次修改前配置',
                        'Restore configuration before first change'))),
            ],
            if (_busy) Text(desktopText(context, '正在处理…', 'Working…')),
            if (_notice != null) Text(_notice!),
            if (_error != null)
              Text(
                  '${desktopText(context, '操作未完成，请重新读取', 'Operation failed; read again')}: $_error'),
          ],
        ),
      );
}
