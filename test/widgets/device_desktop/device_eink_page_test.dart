import 'dart:async';

import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/page/device_desktop/device_eink_page.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('test/eink_controls');
  final calls = <MethodCall>[];
  late Map<String, int> light;
  late Map<String, int> eink;
  var failWrite = false;
  Completer<void>? pendingWrite;
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  setUp(() {
    calls.clear();
    failWrite = false;
    pendingWrite = null;
    light = {
      'mode': 0,
      'cold': 9,
      'warm': 9,
      'maxLevel': 25,
      'customCold': 9,
      'customWarm': 9
    };
    eink = {
      'app_darker': 63,
      'app_lighter': 0,
      'refresh_mode': 7,
      'refresh_mode_hd': 0,
      'app_bleach_mode': 0,
      'app_bleach_text_plus': 0,
      'app_bleach_bg_color': 255,
      'app_bleach_icon_color': 0,
      'app_bleach_cover_color': 0,
      'is_dpi_setting': 0,
      'app_dpi': -1
    };
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method.startsWith('set')) await pendingWrite?.future;
      if (call.method.startsWith('set') && failWrite) {
        throw PlatformException(
            code: 'DEVICE_OPERATION_FAILED',
            message: 'Firmware rejected change');
      }
      switch (call.method) {
        case 'getLightSettings':
          return light;
        case 'getEinkSettings':
          return eink;
        case 'setEinkSettings':
          eink = {...eink, ...Map<String, int>.from(call.arguments['patch'])};
          return eink;
        case 'setLightSettings':
          light = {...light, ...Map<String, int>.from(call.arguments)};
          return light;
        default:
          throw StateError('Unexpected operation ${call.method}');
      }
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  Future<void> host(WidgetTester tester, {bool lightOnly = false}) async {
    await tester.pumpWidget(MaterialApp(
      locale: const Locale('en'),
      localizationsDelegates: L10n.localizationsDelegates,
      supportedLocales: L10n.supportedLocales,
      home: DeviceEinkPage(
          platform: DevicePlatform(channel: channel), lightOnly: lightOnly),
    ));
    await tester.pumpAndSettle();
  }

  testWidgets(
      'opening light controls reads without changing hardware or presets',
      (tester) async {
    await host(tester, lightOnly: true);
    expect(calls.map((c) => c.method), ['getLightSettings']);
    await tester.tap(find.text('Off'));
    await tester.pumpAndSettle();
    expect(calls.last.arguments, {'mode': 1});
    await tester.tap(find.text('Custom'));
    await tester.pumpAndSettle();
    expect(calls.last.arguments, {'mode': 0});
    expect(tester.takeException(), isNull);
  });

  testWidgets(
      'temperature preview writes only on release with both light channels',
      (tester) async {
    await host(tester, lightOnly: true);
    var slider = tester.widget<Slider>(find.byType(Slider).at(1));
    slider.onChanged!(100);
    await tester.pump();
    expect(calls, hasLength(1));
    slider = tester.widget<Slider>(find.byType(Slider).at(1));
    slider.onChangeEnd!(100);
    await tester.pumpAndSettle();
    expect(calls.last.arguments, {'mode': 0, 'cold': 0, 'warm': 9});
    final brightness = tester.widget<Slider>(find.byType(Slider).first);
    brightness.onChanged!(0);
    await tester.pump();
    tester.widget<Slider>(find.byType(Slider).first).onChangeEnd!(0);
    await tester.pumpAndSettle();
    expect(calls.last.arguments, {'mode': 0, 'cold': 0, 'warm': 0});
  });

  testWidgets('refresh selection clears HD when selecting a faster mode',
      (tester) async {
    await host(tester);
    expect(calls.map((c) => c.method), ['getEinkSettings']);
    await tester.tap(find.text('HD 256 gray'));
    await tester.pumpAndSettle();
    expect(calls.last.arguments, {
      'patch': {'refresh_mode': 7, 'refresh_mode_hd': 1}
    });
    await tester.tap(find.text('Fast'));
    await tester.pumpAndSettle();
    expect(calls.last.arguments, {
      'patch': {'refresh_mode': 0, 'refresh_mode_hd': 0}
    });
    expect(eink['app_darker'], 63);
  });

  testWidgets('failed light write is visible and requires a fresh device read',
      (tester) async {
    await host(tester, lightOnly: true);
    failWrite = true;
    await tester.tap(find.text('Day'));
    await tester.pumpAndSettle();
    expect(find.textContaining('Firmware rejected change'), findsOneWidget);
    expect(find.byType(Slider), findsNothing);
    failWrite = false;
    await tester.tap(find.widgetWithText(OutlinedButton, 'Reload'));
    await tester.pumpAndSettle();
    expect(calls.last.method, 'getLightSettings');
    expect(find.byType(Slider), findsNWidgets(2));
  });

  testWidgets(
      'advanced controls fit a narrow screen and require valid DPI to enable',
      (tester) async {
    tester.view.physicalSize = const Size(320, 700);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await host(tester);
    await tester.scrollUntilVisible(find.text('Display optimization'), 250);
    await tester.tap(find.text('Display optimization'));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('Custom app DPI'), 250);
    await tester.ensureVisible(find.text('Custom app DPI'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Custom app DPI'));
    await tester.pumpAndSettle();
    expect(calls.last.arguments, {
      'patch': {'is_dpi_setting': 1, 'app_dpi': 292}
    });
    expect(tester.takeException(), isNull);
  });
  testWidgets('advanced controls stay expanded during an actual pending write',
      (tester) async {
    await host(tester);
    await tester.scrollUntilVisible(find.text('Display optimization'), 200);
    await tester.tap(find.text('Display optimization'));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('App bleaching'));
    pendingWrite = Completer<void>();
    tester
        .widget<SwitchListTile>(
            find.widgetWithText(SwitchListTile, 'App bleaching'))
        .onChanged!(true);
    await tester.pump();
    expect(
        tester
            .widget<SwitchListTile>(
                find.widgetWithText(SwitchListTile, 'App bleaching'))
            .onChanged,
        isNull);
    pendingWrite!.complete();
    await tester.pumpAndSettle();
    expect(find.text('High contrast text').hitTestable(), findsOneWidget);
    expect(eink['app_bleach_mode'], 1);
  });
}
