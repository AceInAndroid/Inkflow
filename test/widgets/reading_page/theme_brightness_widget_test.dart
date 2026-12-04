import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/read_theme.dart';
import 'package:anx_reader/page/book_player/epub_player.dart';
import 'package:anx_reader/widgets/reading_page/query_back_capsule.dart';
import 'package:anx_reader/widgets/reading_page/theme_brightness_widget.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

Widget _app(Widget child) => MaterialApp(
      locale: const Locale('zh'),
      localizationsDelegates: L10n.localizationsDelegates,
      supportedLocales: L10n.supportedLocales,
      home: Scaffold(body: child),
    );

void main() {
  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    await Prefs().initPrefs();
    await L10n.delegate.load(const Locale('zh'));
  });

  testWidgets('ThemeBrightnessWidget adjusts dimmer and hides slider on E-INK',
      (tester) async {
    final key = GlobalKey<EpubPlayerState>();
    final themes = [
      ReadTheme(
        id: 1,
        backgroundColor: 'fffaf6ee',
        textColor: 'ff222222',
        backgroundImagePath: '',
      ),
      ReadTheme(
        id: 2,
        backgroundColor: 'ff1b1b1b',
        textColor: 'ffdddddd',
        backgroundImagePath: '',
      ),
    ];

    double? lastBrightness;
    await tester.pumpWidget(_app(ThemeBrightnessWidget(
      themes: themes,
      epubPlayerKey: key,
      setCurrentPage: (_) {},
      onBrightnessChanged: (v) => lastBrightness = v,
    )));
    await tester.pumpAndSettle();

    expect(find.byKey(const ValueKey('reading-brightness-slider')),
        findsOneWidget);
    final slider = tester
        .widget<Slider>(find.byKey(const ValueKey('reading-brightness-slider')));
    slider.onChanged?.call(0.65);
    await tester.pump();
    expect(lastBrightness, closeTo(0.65, 0.001));
    expect(Prefs().readingBrightness, closeTo(0.65, 0.001));

    // Switch to E-INK -> brightness slider hides
    Prefs().eInkMode = true;
    await tester.pumpWidget(_app(ThemeBrightnessWidget(
      themes: themes,
      epubPlayerKey: key,
      setCurrentPage: (_) {},
    )));
    await tester.pumpAndSettle();
    expect(
        find.byKey(const ValueKey('reading-brightness-slider')), findsNothing);
  });

  testWidgets('QueryBackCapsule fires return and dismiss callbacks',
      (tester) async {
    var returned = 0;
    var dismissed = 0;
    await tester.pumpWidget(_app(Center(
      child: QueryBackCapsule(
        onReturn: () => returned++,
        onDismiss: () => dismissed++,
      ),
    )));
    await tester.pumpAndSettle();

    expect(find.text('返回原位'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('query-back-return')));
    await tester.tap(find.byKey(const ValueKey('query-back-dismiss')));
    expect(returned, 1);
    expect(dismissed, 1);
  });
}
