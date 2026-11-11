import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/models/book.dart';
import 'package:anx_reader/models/sync_status.dart';
import 'package:anx_reader/page/device_desktop/device_apps_page.dart';
import 'package:anx_reader/page/device_desktop/device_desktop_shell.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:anx_reader/providers/sync_status.dart';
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
