import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('test/device_desktop');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('startup consumes a cold HOME request once without device mutations',
      () async {
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'initialize') return true;
      if (call.method == 'getCapabilities') {
        return {'isAoc8r1': true, 'homeEnabled': true};
      }
      throw StateError('Unexpected startup operation ${call.method}');
    });
    final platform = DevicePlatform(channel: channel);
    var requests = 0;
    final subscription = platform.homeRequests.listen((_) => requests++);
    await platform.initialize();
    await platform.initialize();
    await platform.getCapabilities();
    expect(requests, 1);
    expect(calls, ['initialize', 'getCapabilities']);
    await subscription.cancel();
  });

  test('absent platform plugin safely declines desktop capability', () async {
    final platform = DevicePlatform(channel: channel);
    await platform.initialize();
    expect(await platform.getCapabilities(), {
      'isAoc8r1': false,
      'homeEnabled': false,
      'isDefaultHome': false,
    });
  });

  test('launcher apps retain explicit activity identity and native icon',
      () async {
    final icon = Uint8List.fromList([137, 80, 78, 71]);
    final calls = <MethodCall>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'listApps') {
        return [
          {
            'packageName': 'example.reader',
            'className': 'example.reader.Main',
            'label': 'Reader',
            'icon': icon
          },
          {
            'packageName': 'example.reader',
            'className': 'example.reader.Library',
            'label': 'Library'
          },
        ];
      }
      return null;
    });
    final platform = DevicePlatform(channel: channel);
    final apps = await platform.listApps();
    expect(apps, hasLength(2));
    expect(apps.first.icon, icon);
    await platform.launchApp(apps.last.packageName, apps.last.className);
    expect(calls.last.arguments, {
      'packageName': 'example.reader',
      'className': 'example.reader.Library',
    });
  });

  test('permission and hardware failures propagate to explicit callers',
      () async {
    messenger.setMockMethodCallHandler(channel, (_) async {
      throw PlatformException(
          code: 'PERMISSION_REQUIRED', message: 'Grant permission then retry');
    });
    final platform = DevicePlatform(channel: channel);
    await expectLater(
        platform.setSleepTimeout(600000), throwsA(isA<PlatformException>()));
    await expectLater(platform.applyStandbyWallpaper('/private/output.png'),
        throwsA(isA<PlatformException>()));
  });
}
