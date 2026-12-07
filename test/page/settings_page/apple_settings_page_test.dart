import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/main.dart';
import 'package:anx_reader/page/home_page/settings_page.dart';
import 'package:anx_reader/page/settings_page/reading.dart';
import 'package:anx_reader/page/settings_page/translate.dart';
import 'package:anx_reader/utils/color_scheme.dart';
import 'package:anx_reader/widgets/settings/about.dart';
import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

Future<void> _pumpSettings(
  WidgetTester tester, {
  required Size size,
  required Widget child,
  bool eInk = false,
}) async {
  Prefs().eInkMode = eInk;
  await tester.binding.setSurfaceSize(size);
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(
    ProviderScope(
      child: Builder(
        builder: (context) => MaterialApp(
          navigatorKey: navigatorKey,
          locale: const Locale('zh'),
          localizationsDelegates: L10n.localizationsDelegates,
          supportedLocales: L10n.supportedLocales,
          theme: colorSchema(Prefs(), context, Brightness.light),
          home: child,
        ),
      ),
    ),
  );
  await tester.pumpAndSettle();
}

void main() {
  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    await Prefs().initPrefs();
    await L10n.delegate.load(const Locale('zh'));
  });

  testWidgets(
      'Mobile SettingsPage directly renders 4 Apple groups and unified entries without MoreSettings hop',
      (tester) async {
    await _pumpSettings(
      tester,
      size: const Size(390, 844),
      child: const SettingsPage(),
    );

    expect(find.byKey(const ValueKey('settings-search-input')), findsOneWidget);
    expect(find.byKey(const ValueKey('settings-group-visual_reading')),
        findsOneWidget);
    expect(find.byKey(const ValueKey('settings-group-ai_language')),
        findsOneWidget);
    expect(find.text('显示与外观'), findsOneWidget);
    expect(find.text('阅读与排版'), findsOneWidget);
    expect(find.text('翻译与词典'), findsOneWidget);
    expect(find.text('更多设置'), findsNothing);

    await tester.drag(find.byType(CustomScrollView), const Offset(0, -450));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-group-sync_data')),
        findsOneWidget);
    expect(find.byKey(const ValueKey('settings-group-system_about')),
        findsOneWidget);
    expect(find.text('云同步与备份'), findsOneWidget);
    expect(find.byKey(const ValueKey('settings-entry-wireless')), findsOneWidget);
    expect(find.text('存储与文件'), findsOneWidget);
    expect(find.text('通用与高级'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Search filters consolidated entries by deep keywords',
      (tester) async {
    await _pumpSettings(
      tester,
      size: const Size(390, 844),
      child: const SettingsPage(),
    );

    final searchField = find.byKey(const ValueKey('settings-search-input'));

    await tester.enterText(searchField, '词典');
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-entry-translate_dictionary')),
        findsOneWidget);
    expect(find.byKey(const ValueKey('settings-entry-appearance')),
        findsNothing);

    await tester.enterText(searchField, 'MD5');
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-entry-storage')), findsOneWidget);

    await tester.enterText(searchField, '分章');
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-entry-reading')), findsOneWidget);

    await tester.enterText(searchField, '不存在的设置xyz');
    await tester.pumpAndSettle();
    expect(find.text('未找到匹配的设置项'), findsOneWidget);

    await tester.tap(find.byKey(const ValueKey('settings-search-clear')));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('settings-group-visual_reading')),
        findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Wide screen SettingsPage renders iPadOS Master-Detail split view',
      (tester) async {
    await _pumpSettings(
      tester,
      size: const Size(1000, 800),
      child: const SettingsPage(),
    );

    expect(find.byKey(const ValueKey('settings-detail-appearance')),
        findsOneWidget);

    await tester.scrollUntilVisible(
      find.byKey(const ValueKey('settings-entry-advanced')),
      200,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(find.byKey(const ValueKey('settings-entry-advanced')));
    await tester.pumpAndSettle();

    expect(
        find.byKey(const ValueKey('settings-detail-advanced')), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('E-INK mode degrades Squircle icon badges to monochrome outline',
      (tester) async {
    await _pumpSettings(
      tester,
      size: const Size(390, 844),
      eInk: true,
      child: const Scaffold(
        body: Center(
          child: SettingsIconBadge(
            icon: Icons.palette_outlined,
            color: Color(0xFF007AFF),
          ),
        ),
      ),
    );

    final icon = tester.widget<Icon>(find.byIcon(Icons.palette_outlined));
    expect(icon.color, Colors.black);
    expect(find.byType(Container), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Consolidated subpages expose merged Dictionary, Chapter Splitting and About page',
      (tester) async {
    await _pumpSettings(
      tester,
      size: const Size(420, 900),
      child: const Scaffold(body: TranslateSetting()),
    );
    await tester.scrollUntilVisible(
      find.byKey(const ValueKey('dictionary-import-tile')),
      300,
    );
    expect(find.byKey(const ValueKey('dictionary-import-tile')), findsOneWidget);

    await _pumpSettings(
      tester,
      size: const Size(420, 900),
      child: const Scaffold(body: ReadingSettings()),
    );
    await tester.scrollUntilVisible(
      find.byKey(const ValueKey('reading-chapter-splitting-tile')),
      300,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.byKey(const ValueKey('reading-chapter-splitting-tile')),
        findsOneWidget);

    await _pumpSettings(
      tester,
      size: const Size(420, 900),
      child: const Scaffold(body: AboutSettingsPage()),
    );
    expect(find.byKey(const ValueKey('about-version-tile')), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
