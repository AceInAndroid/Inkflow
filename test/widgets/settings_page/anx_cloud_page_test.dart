import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/page/settings_page/anx_cloud.dart';
import 'package:anx_reader/service/sync/anx_cloud_account.dart';
import 'package:anx_reader/service/sync/anx_cloud_session_store.dart';
import '../../service/sync/anx_cloud_session_store_test.dart'
    show MemoryCloudSecrets;
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../../service/sync/anx_cloud_account_test.dart' show CloudAdapter;
import 'package:dio/dio.dart';

void main() {
  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    Prefs().prefs = await SharedPreferences.getInstance();
  });

  for (final scale in [1.0, 1.8]) {
    testWidgets(
        'opening and changing account form is quiet at text scale $scale',
        (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final adapter = CloudAdapter();
      final account = AnxCloudAccount(
          dio: Dio()..httpClientAdapter = adapter,
          sessionStore: AnxCloudSessionStore(secrets: MemoryCloudSecrets()));
      await tester.pumpWidget(ProviderScope(
          child: MaterialApp(
        locale: const Locale('zh'),
        localizationsDelegates: L10n.localizationsDelegates,
        supportedLocales: L10n.supportedLocales,
        builder: (context, child) => MediaQuery(
            data: MediaQuery.of(context)
                .copyWith(textScaler: TextScaler.linear(scale)),
            child: child!),
        home: AnxCloudPage(account: account),
      )));
      await tester.pumpAndSettle();
      expect(adapter.requests, isEmpty);
      expect(tester.testTextInput.isVisible, false);
      await tester.tap(find.text('注册'));
      await tester.pumpAndSettle();
      expect(find.text('再次输入密码'), findsOneWidget);
      expect(adapter.requests, isEmpty);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('explicit register sends once and switches to signed-in view',
      (tester) async {
    final adapter = CloudAdapter();
    final account = AnxCloudAccount(
        dio: Dio()..httpClientAdapter = adapter,
        sessionStore: AnxCloudSessionStore(secrets: MemoryCloudSecrets()));
    await tester.pumpWidget(ProviderScope(
        child: MaterialApp(
      locale: const Locale('zh'),
      localizationsDelegates: L10n.localizationsDelegates,
      supportedLocales: L10n.supportedLocales,
      home: AnxCloudPage(account: account),
    )));
    await tester.pumpAndSettle();
    await tester.tap(find.text('注册'));
    await tester.pumpAndSettle();
    final fields = find.byType(TextFormField);
    await tester.enterText(fields.at(0), 'reader');
    await tester.enterText(fields.at(1), 'a good password for cloud');
    await tester.enterText(fields.at(2), 'a good password for cloud');
    await tester.ensureVisible(find.text('注册并启用同步'));
    await tester.tap(find.text('注册并启用同步'));
    await tester.pumpAndSettle();
    expect(adapter.requests, hasLength(1));
    expect(find.text('reader'), findsOneWidget);
    expect(find.text('one-time-private-recovery'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('退出账号'), 300,
        scrollable: find
            .descendant(
                of: find.byType(ListView), matching: find.byType(Scrollable))
            .first);
    expect(find.text('退出账号'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
  testWidgets(
      'wide high-contrast account page fetches usage only on request at large text',
      (tester) async {
    tester.view.physicalSize = const Size(1200, 1000);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    Prefs().saveAnxCloudSession(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        token: 'session',
        expiresAt: DateTime.now().add(const Duration(days: 1)));
    final adapter = CloudAdapter();
    final account = AnxCloudAccount(
        dio: Dio()..httpClientAdapter = adapter,
        sessionStore: AnxCloudSessionStore(secrets: MemoryCloudSecrets()));
    await tester.pumpWidget(ProviderScope(
        child: MaterialApp(
      locale: const Locale('zh'),
      localizationsDelegates: L10n.localizationsDelegates,
      supportedLocales: L10n.supportedLocales,
      theme: ThemeData(colorScheme: const ColorScheme.highContrastLight()),
      builder: (context, child) => MediaQuery(
          data: MediaQuery.of(context)
              .copyWith(textScaler: TextScaler.linear(1.8)),
          child: child!),
      home: AnxCloudPage(account: account),
    )));
    await tester.pumpAndSettle();
    expect(adapter.requests, isEmpty);
    await tester.ensureVisible(find.text('查看云端用量'));
    await tester.tap(find.text('查看云端用量'));
    await tester.pumpAndSettle();
    expect(adapter.requests.single.path, endsWith('/v1/account/usage'));
    expect(find.textContaining('流量重置日期'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
      'forgot password is quiet until explicit recovery and never reuses an old bearer',
      (tester) async {
    final adapter = CloudAdapter();
    final account = AnxCloudAccount(
        dio: Dio()..httpClientAdapter = adapter,
        sessionStore: AnxCloudSessionStore(secrets: MemoryCloudSecrets()));
    await tester.pumpWidget(ProviderScope(
        child: MaterialApp(
            locale: const Locale('zh'),
            localizationsDelegates: L10n.localizationsDelegates,
            supportedLocales: L10n.supportedLocales,
            home: AnxCloudPage(account: account))));
    await tester.pumpAndSettle();
    await tester.tap(find.text('忘记密码'));
    await tester.pumpAndSettle();
    expect(adapter.requests, isEmpty);
    final fields = find.byType(TextFormField);
    await tester.enterText(fields.at(0), 'reader');
    await tester.enterText(fields.at(1), 'saved-recovery-code');
    await tester.enterText(fields.at(2), 'new long secure password');
    await tester.enterText(fields.at(3), 'new long secure password');
    tester.testTextInput.hide();
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('重置密码并登录'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('重置密码并登录'));
    await tester.pumpAndSettle();
    expect(adapter.requests.single.path, endsWith('/v1/account/recover'));
    expect(adapter.requests.single.headers, isNot(contains('Authorization')));
    expect(account.hasSession, true,
        reason: tester
            .widgetList<Text>(find.byType(Text))
            .map((w) => w.data)
            .join(' | '));
    expect(find.text('one-time-private-recovery'), findsOneWidget,
        reason: tester
            .widgetList<Text>(find.byType(Text))
            .map((w) => w.data)
            .join(' | '));
    expect(tester.takeException(), isNull);
  });
}
