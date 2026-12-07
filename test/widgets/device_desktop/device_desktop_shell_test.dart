import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/main.dart' show navigatorKey;
import 'package:anx_reader/models/book.dart';
import 'package:anx_reader/models/sync_status.dart';
import 'package:anx_reader/page/device_desktop/device_apps_page.dart';
import 'package:anx_reader/page/device_desktop/device_desktop_settings_page.dart';
import 'package:anx_reader/page/device_desktop/device_desktop_shell.dart';
import 'package:anx_reader/page/home_page/settings_page.dart';
import 'package:anx_reader/page/settings_page/ai.dart';
import 'package:anx_reader/page/settings_page/wireless_transfer.dart';
import 'package:anx_reader/service/device_desktop/device_desktop_controller.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:anx_reader/providers/sync_status.dart';
import 'package:anx_reader/utils/env_var.dart';
import 'package:anx_reader/widgets/bookshelf/book_item.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _LocalSyncStatus extends SyncStatus {
  @override
  Future<SyncStatusModel> build() async => const SyncStatusModel(
      localOnly: [],
      remoteOnly: [],
      both: [],
      nonExistent: [],
      downloading: [],
      uploading: []);
}

class _Platform extends DevicePlatform {
  final launches = <String>[];
  int appLoads = 0;
  @override
  Future<void> initialize() async {}
  @override
  Future<Map<String, dynamic>> getCapabilities() async => {
        'isAoc8r1': true,
        'homeEnabled': true,
        'isDefaultHome': true,
      };
  @override
  Future<int> getSleepTimeout() async => 600000;
  @override
  Future<Map<String, dynamic>> getDeviceStatus() async =>
      {'batteryPercent': 78, 'wifiConnected': true};
  @override
  Future<List<DeviceApp>> listApps() async {
    appLoads++;
    return [
      const DeviceApp(
          packageName: 'one.app', className: 'Reader', label: 'Reader'),
      const DeviceApp(
          packageName: 'two.app', className: 'Files', label: 'Files'),
    ];
  }

  @override
  Future<void> launchApp(String packageName, String className) async {
    launches.add('$packageName/$className');
  }
}

void main() {
  testWidgets('desktop book labels fit two lines with enlarged text',
      (tester) async {
    SharedPreferences.setMockInitialValues({
      'deviceDesktopEnabled': true,
      'deviceDisplayProfile': 'eink',
    });
    await Prefs().initPrefs();
    final book = Book.mock().copyWith(
      title: 'A sufficiently long title to wrap across two lines',
      coverPath: 'unavailable-cover.png',
    );
    await tester.pumpWidget(ProviderScope(
      overrides: [syncStatusProvider.overrideWith(_LocalSyncStatus.new)],
      child: MaterialApp(
          home: Scaffold(
              body: MediaQuery(
        data: const MediaQueryData(textScaler: TextScaler.linear(1.4)),
        child: Center(
            child:
                SizedBox(width: 160, height: 300, child: BookItem(book: book))),
      ))),
    ));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('fixed navigation, HOME return and status fit a narrow screen',
      (tester) async {
    tester.view.physicalSize = const Size(320, 640);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final platform = _Platform();
    final shelfScroll = ScrollController();
    addTearDown(shelfScroll.dispose);
    Widget host(int homeGeneration) => MaterialApp(
            home: DeviceDesktopShell(
          platform: platform,
          homeGeneration: homeGeneration,
          bookshelf: ListView(controller: shelfScroll, children: const [
            Text('book-grid'),
            SizedBox(height: 1500),
          ]),
          apps: const Text('app-grid'),
          settings: const Text('device-settings'),
        ));
    await tester.pumpWidget(host(0));
    await tester.pumpAndSettle();
    expect(find.text('book-grid'), findsOneWidget);
    expect(find.text('78%'), findsOneWidget);
    expect(tester.takeException(), isNull);
    final context = tester.element(find.text('book-grid'));
    expect(MediaQuery.disableAnimationsOf(context), isTrue);
    shelfScroll.jumpTo(150);
    await tester.pump();
    await tester.tap(find.text('Apps'));
    await tester.pumpAndSettle();
    expect(find.text('app-grid'), findsOneWidget);
    await tester.pumpWidget(host(1));
    await tester.pumpAndSettle();
    expect(find.byType(ListView), findsOneWidget);
    expect(shelfScroll.offset, 150);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('application search launches the selected native activity',
      (tester) async {
    final platform = _Platform();
    await tester.pumpWidget(
        MaterialApp(home: Scaffold(body: DeviceAppsPage(platform: platform))));
    await tester.pumpAndSettle();
    expect(find.text('Wallpaper workshop'), findsOneWidget);
    await tester.enterText(find.byType(TextField), 'reader');
    await tester.pumpAndSettle();
    expect(find.text('Files'), findsNothing);
    await tester.tap(find.text('Reader'));
    await tester.pumpAndSettle();
    expect(platform.launches, ['one.app/Reader']);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('desktop settings move transfer and AI to direct themed routes',
      (tester) async {
    tester.view.physicalSize = const Size(360, 700);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    SharedPreferences.setMockInitialValues({});
    await Prefs().initPrefs();
    final platform = _Platform();
    final controller = DeviceDesktopController(platform: platform);
    addTearDown(controller.dispose);
    await tester.pumpWidget(ProviderScope(
      child: MaterialApp(
        locale: const Locale('en'),
        navigatorKey: navigatorKey,
        localizationsDelegates: L10n.localizationsDelegates,
        supportedLocales: L10n.supportedLocales,
        home: DeviceDesktopShell(
          platform: platform,
          bookshelf: const SizedBox(),
          settings: DeviceDesktopSettingsPage(controller: controller),
        ),
      ),
    ));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();

    await tester.tap(find.text('Wireless Transfer'));
    await tester.pumpAndSettle();
    final transfer = find.byType(WirelessTransferPage);
    expect(transfer, findsOneWidget);
    expect(Theme.of(tester.element(transfer)).colorScheme.primary, Colors.black);
    await tester.pageBack();
    await tester.pumpAndSettle();

    if (EnvVar.enableAIFeature) {
      await tester.tap(find.text('AI'));
      await tester.pumpAndSettle();
      final ai = find.byType(AISettings);
      expect(ai, findsOneWidget);
      expect(Theme.of(tester.element(ai)).colorScheme.primary, Colors.black);
      await tester.pageBack();
      await tester.pumpAndSettle();
    } else {
      expect(find.text('AI'), findsNothing);
    }

    await tester.tap(find.text('Reading & sync settings'));
    await tester.pumpAndSettle();
    expect(find.byType(SettingsPage), findsOneWidget);
    final settings = tester.widget<SettingsPage>(find.byType(SettingsPage));
    expect(settings.showTransferAndAi, isFalse);
    final search = find.byKey(const ValueKey('settings-search-input'));
    await tester.enterText(search, 'Wireless Transfer');
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-entry-wireless')), findsNothing);
    await tester.enterText(search, 'AI & Reading Assistant');
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-entry-ai')), findsNothing);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('ordinary settings keeps transfer and AI entries',
      (tester) async {
    tester.view.physicalSize = const Size(500, 1000);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    SharedPreferences.setMockInitialValues({});
    await Prefs().initPrefs();
    await tester.pumpWidget(ProviderScope(
      child: MaterialApp(
        locale: const Locale('en'),
        navigatorKey: navigatorKey,
        localizationsDelegates: L10n.localizationsDelegates,
        supportedLocales: L10n.supportedLocales,
        home: const SettingsPage(),
      ),
    ));
    await tester.pumpAndSettle();
    final search = find.byKey(const ValueKey('settings-search-input'));
    await tester.enterText(search, 'Wireless Transfer');
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-entry-wireless')).hitTestable(),
        findsOneWidget);
    await tester.enterText(search, 'AI & Reading Assistant');
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-entry-ai')).hitTestable(),
        EnvVar.enableAIFeature ? findsOneWidget : findsNothing);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
      'application refresh and resume preserve the search without errors',
      (tester) async {
    final platform = _Platform();
    await tester.pumpWidget(
        MaterialApp(home: Scaffold(body: DeviceAppsPage(platform: platform))));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), 'reader');
    await tester.tap(find.byTooltip('Refresh apps'));
    await tester.pumpAndSettle();
    expect(platform.appLoads, 2);
    expect(tester.takeException(), isNull);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(platform.appLoads, 3);
    expect(find.text('Reader'), findsOneWidget);
    expect(find.text('Files'), findsNothing);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
