import 'dart:async';

import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/page/device_desktop/device_wifi_sleep_page.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('test/wifi_sleep');
  final calls = <MethodCall>[];
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  var failRead = false;
  var failWrite = false;
  var hasOriginal = false;
  var delay = 2147483647;
  var policy = '1';
  Completer<void>? pending;

  setUp(() {
    calls.clear();
    failRead = false;
    failWrite = false;
    hasOriginal = false;
    delay = 2147483647;
    policy = '1';
    pending = null;
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'readWifiSleepSettings' && failRead ||
          call.method == 'setWifiSleepSettings' && failWrite) {
        throw PlatformException(code: 'DEVICE_OPERATION_FAILED');
      }
      if (call.method == 'setWifiSleepSettings') {
        await pending?.future;
        delay = (call.arguments as Map)['delayMillis'] as int;
        policy = delay == 2147483647 ? '2' : '1';
        hasOriginal = true;
      }
      if (call.method == 'restoreWifiSleepSettings') {
        delay = 2147483647;
        policy = '1';
        hasOriginal = false;
      }
      return {
        'policy': policy,
        'delayMillis': delay,
        'delayWasUnset': false,
        'hasOriginal': hasOriginal,
      };
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  Future<void> show(WidgetTester tester) async {
    await tester.pumpWidget(MaterialApp(
      locale: const Locale('en'),
      localizationsDelegates: L10n.localizationsDelegates,
      supportedLocales: L10n.supportedLocales,
      home: DeviceWifiSleepPage(platform: DevicePlatform(channel: channel)),
    ));
    await tester.pumpAndSettle();
  }

  Future<void> read(WidgetTester tester) async {
    await tester.tap(find.text('Read system settings (requires root)'));
    await tester.pumpAndSettle();
  }

  Future<void> chooseFiveMinutes(WidgetTester tester) async {
    await tester.tap(find.byType(DropdownButtonFormField<int>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('5 min').last);
    await tester.pumpAndSettle();
  }

  testWidgets('opening and resuming do not call root or enable a policy',
      (tester) async {
    await show(tester);
    expect(calls, isEmpty);
    expect(find.text('Apply policy'), findsNothing);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(calls, isEmpty);
  });

  testWidgets('read failure offers retry without an apply control',
      (tester) async {
    failRead = true;
    await show(tester);
    await read(tester);
    expect(find.textContaining('Operation failed; read again'), findsOneWidget);
    expect(find.text('Apply policy'), findsNothing);
    failRead = false;
    await read(tester);
    expect(find.text('Apply policy'), findsOneWidget);
    expect(calls.map((call) => call.method),
        ['readWifiSleepSettings', 'readWifiSleepSettings']);
  });

  testWidgets('selection alone does not write; apply verifies then restores',
      (tester) async {
    await show(tester);
    await read(tester);
    await chooseFiveMinutes(tester);
    expect(calls, hasLength(1));
    await tester.tap(find.text('Apply policy'));
    await tester.pumpAndSettle();
    expect(calls.last.arguments, {'delayMillis': 300000});
    expect(
        find.textContaining('Current: Disconnect after 5 min'), findsOneWidget);
    await tester
        .ensureVisible(find.text('Restore configuration before first change'));
    await tester.tap(find.text('Restore configuration before first change'));
    await tester.pumpAndSettle();
    expect(calls.last.method, 'restoreWifiSleepSettings');
    expect(find.textContaining('Current: Connected standby'), findsOneWidget);
    expect(
        find.text('Restore configuration before first change'), findsNothing);
  });

  testWidgets('failed apply clears stale status and never reports success',
      (tester) async {
    await show(tester);
    await read(tester);
    await chooseFiveMinutes(tester);
    failWrite = true;
    await tester.tap(find.text('Apply policy'));
    await tester.pumpAndSettle();
    expect(find.textContaining('Saved and verified'), findsNothing);
    expect(find.textContaining('Current:'), findsNothing);
    expect(find.textContaining('Operation failed; read again'), findsOneWidget);
  });

  testWidgets(
      'in-flight writes cannot be duplicated and have no busy animation',
      (tester) async {
    await show(tester);
    await read(tester);
    await chooseFiveMinutes(tester);
    pending = Completer<void>();
    await tester.tap(find.text('Apply policy'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Apply policy'));
    await tester.pump();
    expect(calls.where((call) => call.method == 'setWifiSleepSettings'),
        hasLength(1));
    expect(find.text('Working…'), findsOneWidget);
    expect(tester.binding.hasScheduledFrame, isFalse);
    pending!.complete();
    await tester.pump();
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
        find.textContaining('Saved and verified'), 150);
    expect(find.textContaining('Saved and verified'), findsOneWidget);
  });
}
