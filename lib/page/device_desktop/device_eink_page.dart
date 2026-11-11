import 'dart:math' as math;

import 'package:anx_reader/page/device_desktop/desktop_strings.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter/material.dart';

/// Explicit device settings surface. Never mounted by ordinary book reading.
class DeviceEinkPage extends StatefulWidget {
  const DeviceEinkPage(
      {super.key, required this.platform, this.lightOnly = false});
  final DevicePlatform platform;
  final bool lightOnly;

  @override
  State<DeviceEinkPage> createState() => _DeviceEinkPageState();
}

class _DeviceEinkPageState extends State<DeviceEinkPage>
    with WidgetsBindingObserver {
  Map<String, int>? _state;
  String? _error;
  bool _busy = false;
  double _brightness = 0;
  double _warmth = 50;
  double _dpi = 292;

  String tr(String zh, String en) => desktopText(context, zh, en);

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

  void _accept(Map<String, int> state) {
    _state = state;
    if (widget.lightOnly) {
      final cold = state['cold']!.toDouble();
      final warm = state['warm']!.toDouble();
      _brightness = math.max(cold, warm);
      if (_brightness > 0) {
        _warmth = (cold >= warm ? warm / cold / 2 : 1 - cold / warm / 2) * 100;
      }
    } else {
      _dpi = (state['app_dpi'] ?? 292).clamp(120, 640).toDouble();
      if (state['app_dpi'] == -1) _dpi = 292;
    }
  }

  Future<void> _run(Future<Map<String, int>> Function() action) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final state = await action();
      if (mounted) setState(() => _accept(state));
    } catch (error) {
      if (mounted) {
        setState(() {
          _error = error.toString();
          _state = null;
        });
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _load() => _run(widget.lightOnly
      ? widget.platform.getLightSettings
      : widget.platform.getEinkSettings);
  Future<void> _patch(Map<String, int> patch) =>
      _run(() => widget.platform.setEinkSettings(patch));

  Future<void> _customLight() {
    final t = _warmth / 100;
    final cold = (_brightness * math.min(1, 2 * (1 - t))).round();
    final warm = (_brightness * math.min(1, 2 * t)).round();
    return _run(
        () => widget.platform.setLightSettings(0, cold: cold, warm: warm));
  }

  Widget _slider(String label, double value, double max,
          ValueChanged<double> change, ValueChanged<double> commit,
          {double min = 0, bool enabled = true}) =>
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text('$label  ${value.round()}',
              style: const TextStyle(fontWeight: FontWeight.bold)),
          Slider(
            semanticFormatterCallback: (v) => '$label ${v.round()}',
            min: min,
            max: max,
            divisions: (max - min).round(),
            value: value.clamp(min, max),
            label: '${value.round()}',
            onChanged: _busy || !enabled ? null : change,
            onChangeEnd: _busy || !enabled ? null : commit,
          ),
        ],
      );

  Widget _settingSlider(String key, String zh, String en, int max,
          {bool enabled = true}) =>
      _slider(
          tr(zh, en),
          _state![key]!.toDouble(),
          max.toDouble(),
          (v) => setState(() => _state = {..._state!, key: v.round()}),
          (v) => _patch({key: v.round()}),
          enabled: enabled);

  Widget _switch(String key, String zh, String en, {bool enabled = true}) =>
      SwitchListTile(
        contentPadding: EdgeInsets.zero,
        title: Text(tr(zh, en)),
        value: _state![key] == 1,
        onChanged: _busy || !enabled ? null : (v) => _patch({key: v ? 1 : 0}),
      );

  List<Widget> _lightControls() => [
        Text(tr('与下拉控制中心共用前光设置；修改需 Root 授权',
            'Shares control center settings; changes require root permission')),
        const SizedBox(height: 20),
        Wrap(spacing: 12, runSpacing: 12, children: [
          for (final (mode, zh, en) in [
            (1, '熄灯', 'Off'),
            (2, '白天', 'Day'),
            (3, '黑夜', 'Night'),
            (0, '自定义', 'Custom')
          ])
            ChoiceChip(
                label: Text(tr(zh, en)),
                selected: _state!['mode'] == mode,
                onSelected: _busy
                    ? null
                    : (_) =>
                        _run(() => widget.platform.setLightSettings(mode))),
        ]),
        const SizedBox(height: 28),
        _slider(
            tr('亮度', 'Brightness'),
            _brightness,
            _state!['maxLevel']!.toDouble(),
            (v) => setState(() => _brightness = v),
            (_) => _customLight()),
        const SizedBox(height: 16),
        _slider(tr('色温（冷 → 暖）', 'Color temperature (cool → warm)'), _warmth,
            100, (v) => setState(() => _warmth = v), (_) => _customLight()),
        Text(tr('调节后保存为自定义；熄灯不影响屏幕内容。',
            'Adjustments save as Custom. Off only turns off the frontlight.')),
        const SizedBox(height: 16),
        OutlinedButton(
            onPressed:
                _busy ? null : () => _run(widget.platform.defaultLightSettings),
            child: Text(tr('恢复默认亮度', 'Default light levels'))),
      ];

  List<Widget> _einkControls() {
    final hd = _state!['refresh_mode_hd'] == 1;
    final mode = _state!['refresh_mode'];
    final bleach = _state!['app_bleach_mode'] == 1;
    return [
      Text(tr('调整 Anx Reader 的应用配置，切换应用后仍保留。',
          'Configure Anx Reader; the profile is retained when switching apps.')),
      const SizedBox(height: 24),
      _settingSlider('app_darker', '深色增强', 'Dark enhancement', 100),
      const SizedBox(height: 12),
      _settingSlider('app_lighter', '浅色过滤', 'Light filtering', 100),
      Align(
          alignment: Alignment.centerLeft,
          child: OutlinedButton(
              onPressed: _busy
                  ? null
                  : () => _patch({'app_darker': 0, 'app_lighter': 0}),
              child: Text(tr('重置深浅增强', 'Reset enhancement')))),
      const Divider(height: 40),
      Text(tr('刷新模式', 'Refresh mode'),
          style: Theme.of(context).textTheme.titleLarge),
      const SizedBox(height: 12),
      Wrap(spacing: 12, runSpacing: 12, children: [
        for (final (value, high, zh, en) in [
          (7, 1, '高清256灰阶', 'HD 256 gray'),
          (7, 0, '普通', 'Normal'),
          (0, 0, '快速', 'Fast'),
          (13, 0, '极速', 'Ultra fast')
        ])
          ChoiceChip(
              label: Text(tr(zh, en)),
              selected: mode == value && hd == (high == 1),
              onSelected: _busy
                  ? null
                  : (_) =>
                      _patch({'refresh_mode': value, 'refresh_mode_hd': high})),
      ]),
      const SizedBox(height: 12),
      Text(tr('高清适合图片，普通适合文字；快速与极速以清晰度换取响应速度，可能增加残影。',
          'HD suits images; Normal suits text. Faster modes trade clarity for response and may leave more ghosting.')),
      const Divider(height: 40),
      ExpansionTile(
        key: const PageStorageKey('aoc-eink-advanced'),
        title: Text(tr('显示优化', 'Display optimization')),
        tilePadding: EdgeInsets.zero,
        children: [
          _switch('app_bleach_mode', '应用漂白', 'App bleaching'),
          _switch('app_bleach_text_plus', '文字高亮', 'High contrast text',
              enabled: bleach),
          _settingSlider(
              'app_bleach_bg_color', '背景颜色', 'Background threshold', 255,
              enabled: bleach),
          _settingSlider('app_bleach_icon_color', '图标颜色', 'Icon threshold', 255,
              enabled: bleach),
          _settingSlider(
              'app_bleach_cover_color', '封面颜色', 'Cover threshold', 150,
              enabled: bleach),
          const Divider(),
          SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: Text(tr('自定义应用 DPI', 'Custom app DPI')),
              subtitle: Text(tr('修改需 Root 授权，可能重新加载界面',
                  'Changes require root and may reload this screen')),
              value: _state!['is_dpi_setting'] == 1,
              onChanged: _busy
                  ? null
                  : (v) => _patch({
                        'is_dpi_setting': v ? 1 : 0,
                        if (v) 'app_dpi': _dpi.round()
                      })),
          if (_state!['is_dpi_setting'] == 1) ...[
            _slider('DPI', _dpi, 640, (v) => setState(() => _dpi = v), (_) {},
                min: 120),
            OutlinedButton(
                onPressed:
                    _busy ? null : () => _patch({'app_dpi': _dpi.round()}),
                child: Text(tr('应用 DPI', 'Apply DPI'))),
          ],
        ],
      ),
    ];
  }

  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(
            title: Text(widget.lightOnly
                ? tr('亮度与色温', 'Light & color temperature')
                : tr('EINK 中心', 'EINK center')),
            actions: [
              IconButton(
                  tooltip: tr('重新读取', 'Reload'),
                  onPressed: _busy ? null : _load,
                  icon: const Icon(Icons.refresh))
            ]),
        body: ListView(padding: const EdgeInsets.all(24), children: [
          if (_error != null) ...[
            Text('${tr('操作未完成', 'Operation not completed')}: $_error'),
            OutlinedButton(
                onPressed: _busy ? null : _load,
                child: Text(tr('重新读取', 'Reload'))),
            const SizedBox(height: 16),
          ],
          SizedBox(
              height: 24, child: _busy ? Text(tr('正在处理…', 'Working…')) : null),
          if (_state != null)
            ...(widget.lightOnly ? _lightControls() : _einkControls()),
        ]),
      );
}
