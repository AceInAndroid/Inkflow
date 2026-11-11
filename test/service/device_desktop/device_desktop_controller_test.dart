import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/enums/device_display_profile.dart';
import 'package:anx_reader/service/device_desktop/device_desktop_controller.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _Platform extends DevicePlatform {
  bool supported = true;
  bool homeEnabled = false;
  bool rejectChange = false;
  bool failCapabilities = false;
  int initialized = 0;
  final mutations = <bool>[];

  @override
  Future<Map<String, dynamic>> getCapabilities() async {
    if (failCapabilities) throw StateError('unavailable');
    return {'isAoc8r1': supported, 'homeEnabled': homeEnabled};
  }

  @override
  Future<void> initialize() async {
    initialized++;
  }

  @override
  Future<void> setHomeEnabled(bool enabled) async {
    if (rejectChange) throw StateError('denied');
    mutations.add(enabled);
    homeEnabled = enabled;
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late _Platform platform;
  late Prefs prefs;
  late DeviceDesktopController controller;

  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    prefs = Prefs();
    await prefs.initPrefs();
    platform = _Platform();
    controller =
        DeviceDesktopController(platform: platform, preferences: prefs);
  });
  tearDown(() => controller.dispose());

  test(
      'a foreign/stale preference cannot enable HOME or change phone appearance',
      () async {
    await prefs.saveDeviceDesktopEnabled(true);
    platform.supported = false;
    platform.homeEnabled = true;
    await controller.initialize();
    expect(controller.available, isFalse);
    expect(controller.enabled, isFalse);
    expect(prefs.deviceDesktopEnabled, isFalse);
    expect(prefs.deviceDisplayProfile, DeviceDisplayProfile.standard);
    expect(platform.mutations, isEmpty);
  });

  test('enabling uses native component truth and the local E-ink profile',
      () async {
    await controller.initialize();
    await controller.initialize();
    expect(platform.initialized, 1);
    await controller.setEnabled(true);
    expect(controller.enabled, isTrue);
    expect(prefs.deviceDesktopEnabled, isTrue);
    expect(prefs.isEInkMode, isTrue);
    await controller.setEnabled(false);
    expect(controller.enabled, isFalse);
    expect(platform.mutations, [true, false]);
    // The hardware is still an E-ink panel after switching launchers.
    expect(prefs.isEInkMode, isTrue);
  });

  test('failed activation does not persist desktop state', () async {
    await controller.initialize();
    platform.rejectChange = true;
    await expectLater(controller.setEnabled(true), throwsStateError);
    expect(controller.busy, isFalse);
    expect(controller.enabled, isFalse);
    expect(prefs.deviceDesktopEnabled, isFalse);
  });

  test('capability initialization can recover without a process restart',
      () async {
    platform.failCapabilities = true;
    await expectLater(controller.initialize(), throwsStateError);
    expect(controller.ready, isFalse);
    platform.failCapabilities = false;
    await controller.initialize();
    expect(controller.ready, isTrue);
  });

  test('desktop preference is neither exported nor restored across devices',
      () async {
    await prefs.saveDeviceDesktopEnabled(true);
    expect(await prefs.buildPrefsBackupMap(),
        isNot(contains('deviceDesktopEnabled')));
    await prefs.applyPrefsBackupMap({
      'deviceDesktopEnabled': {'type': 'bool', 'value': false}
    });
    expect(prefs.deviceDesktopEnabled, isTrue);
  });
}
