import 'dart:async';

import 'package:flutter/services.dart';

/// Native device controls. Reading and ordinary app startup never request root.
class DevicePlatform {
  DevicePlatform({MethodChannel? channel})
      : _channel = channel ?? const MethodChannel(channelName);

  static const channelName = 'com.anxcye.anx_reader/device_desktop';
  static final instance = DevicePlatform();
  final MethodChannel _channel;
  final _homeRequests = StreamController<void>.broadcast(sync: true);
  bool _initialized = false;

  Stream<void> get homeRequests => _homeRequests.stream;

  Future<void> initialize() async {
    if (_initialized) return;
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'homeRequested') _homeRequests.add(null);
    });
    try {
      final pending = await _channel.invokeMethod<bool>('initialize');
      _initialized = true;
      if (pending == true) _homeRequests.add(null);
    } on MissingPluginException {
      // Desktop/iOS and widget tests do not have this Android-only bridge.
    }
  }

  Future<Map<String, dynamic>> getCapabilities() async {
    try {
      return Map<String, dynamic>.from(
        await _channel.invokeMapMethod<String, dynamic>('getCapabilities') ??
            {},
      );
    } on MissingPluginException {
      return {'isAoc8r1': false, 'homeEnabled': false, 'isDefaultHome': false};
    }
  }

  Future<void> setHomeEnabled(bool enabled) =>
      _channel.invokeMethod('setHomeEnabled', {'enabled': enabled});
  Future<void> requestDefaultHome() =>
      _channel.invokeMethod('requestDefaultHome');
  Future<List<DeviceApp>> listApps() async =>
      (await _channel.invokeListMethod<dynamic>('listApps') ?? [])
          .map((value) => DeviceApp.fromMap(Map<String, dynamic>.from(value)))
          .toList(growable: false);
  Future<void> launchApp(String packageName, String className) =>
      _channel.invokeMethod('launchApp', {
        'packageName': packageName,
        'className': className,
      });
  Future<void> openAppDetails(String packageName) =>
      _channel.invokeMethod('openAppDetails', {'packageName': packageName});
  Future<void> openSystemSettings(String destination) =>
      _channel.invokeMethod('openSystemSettings', {'destination': destination});
  Future<Map<String, dynamic>> getDeviceStatus() async =>
      Map<String, dynamic>.from(
        await _channel.invokeMapMethod<String, dynamic>('getDeviceStatus') ??
            {},
      );
  Future<int> getSleepTimeout() async =>
      await _channel.invokeMethod<int>('getSleepTimeout') ?? 600000;
  Future<void> setSleepTimeout(int millis) =>
      _channel.invokeMethod('setSleepTimeout', {'millis': millis});

  /// Explicit user action: this firmware hides its sleep property from non-root.
  Future<Map<String, dynamic>> readWifiSleepSettings() async =>
      Map<String, dynamic>.from(
          await _channel.invokeMapMethod('readWifiSleepSettings') ?? {});
  Future<Map<String, dynamic>> setWifiSleepSettings(int delayMillis) async =>
      Map<String, dynamic>.from(await _channel.invokeMapMethod(
              'setWifiSleepSettings', {'delayMillis': delayMillis}) ??
          {});
  Future<Map<String, dynamic>> restoreWifiSleepSettings() async =>
      Map<String, dynamic>.from(
          await _channel.invokeMapMethod('restoreWifiSleepSettings') ?? {});
  Future<Map<String, int>> getEinkSettings() async => Map<String, int>.from(
      await _channel.invokeMapMethod('getEinkSettings') ?? {});
  Future<Map<String, int>> setEinkSettings(Map<String, int> patch) async =>
      Map<String, int>.from(
          await _channel.invokeMapMethod('setEinkSettings', {'patch': patch}) ??
              {});
  Future<Map<String, int>> getLightSettings() async => Map<String, int>.from(
      await _channel.invokeMapMethod('getLightSettings') ?? {});
  Future<Map<String, int>> setLightSettings(int mode,
          {int? cold, int? warm}) async =>
      Map<String, int>.from(await _channel.invokeMapMethod('setLightSettings', {
            'mode': mode,
            if (cold != null) 'cold': cold,
            if (warm != null) 'warm': warm,
          }) ??
          {});
  Future<Map<String, int>> defaultLightSettings() async =>
      Map<String, int>.from(
          await _channel.invokeMapMethod('defaultLightSettings') ?? {});
  Future<void> fullRefresh() => _channel.invokeMethod('fullRefresh');
  Future<List<FrontlightChannel>> getFrontlights() async =>
      (await _channel.invokeListMethod<dynamic>('getFrontlights') ?? [])
          .map((value) =>
              FrontlightChannel.fromMap(Map<String, dynamic>.from(value)))
          .toList(growable: false);
  Future<void> setFrontlight(String name, int value) =>
      _channel.invokeMethod('setFrontlight', {'name': name, 'value': value});
  Future<void> applyStandbyWallpaper(String pngPath) =>
      _channel.invokeMethod('applyStandbyWallpaper', {'pngPath': pngPath});
  Future<void> restoreStandbyWallpaper() =>
      _channel.invokeMethod('restoreStandbyWallpaper');
}

class DeviceApp {
  const DeviceApp({
    required this.packageName,
    required this.className,
    required this.label,
    this.icon,
  });

  final String packageName;
  final String className;
  final String label;
  final Uint8List? icon;

  factory DeviceApp.fromMap(Map<String, dynamic> map) => DeviceApp(
        packageName: map['packageName'] as String,
        className: map['className'] as String,
        label: map['label'] as String,
        icon: map['icon'] as Uint8List?,
      );
}

class FrontlightChannel {
  const FrontlightChannel({
    required this.name,
    required this.value,
    required this.maxValue,
  });

  final String name;
  final int value;
  final int maxValue;

  factory FrontlightChannel.fromMap(Map<String, dynamic> map) =>
      FrontlightChannel(
        name: map['name'] as String,
        value: map['value'] as int,
        maxValue: map['maxValue'] as int,
      );
}
