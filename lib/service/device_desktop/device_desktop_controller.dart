import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/enums/device_display_profile.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter/foundation.dart';

/// Installation-local desktop state; books and synchronization retain their
/// existing owners. Reading this state never requests superuser access.
class DeviceDesktopController extends ChangeNotifier {
  DeviceDesktopController({DevicePlatform? platform, Prefs? preferences})
      : platform = platform ?? DevicePlatform.instance,
        preferences = preferences ?? Prefs();

  static final instance = DeviceDesktopController();
  final DevicePlatform platform;
  final Prefs preferences;
  Map<String, dynamic> capabilities = const {};
  bool ready = false;
  bool busy = false;
  Future<void>? _initializing;

  bool get available => capabilities['isAoc8r1'] == true;
  bool get enabled => available && capabilities['homeEnabled'] == true;
  bool get isDefaultHome => capabilities['isDefaultHome'] == true;

  Future<void> initialize() {
    if (ready) return Future<void>.value();
    return _initializing ??= _initialize();
  }

  Future<void> _initialize() async {
    try {
      await refresh();
      await platform.initialize();
      ready = true;
    } finally {
      _initializing = null;
      notifyListeners();
    }
  }

  Future<void> refresh() async {
    capabilities = await platform.getCapabilities();
    // The Android component is authoritative. A stale/foreign preferences
    // backup must never activate a launcher on another device.
    if (preferences.deviceDesktopEnabled != enabled) {
      await preferences.saveDeviceDesktopEnabled(enabled);
    }
    if (enabled && !preferences.isEInkMode) {
      await preferences.saveDeviceDisplayProfile(DeviceDisplayProfile.eInk);
    }
    notifyListeners();
  }

  Future<void> setEnabled(bool value) async {
    if (busy) return;
    if (!available) {
      throw StateError('This device does not support desktop mode');
    }
    busy = true;
    notifyListeners();
    try {
      await platform.setHomeEnabled(value);
      await refresh();
    } finally {
      busy = false;
      notifyListeners();
    }
  }
}
