import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/book_style.dart';
import 'package:anx_reader/widgets/reading_page/reading_line_settings.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

Widget _wrapTestApp(
  Widget child, {
  ThemeMode themeMode = ThemeMode.light,
  Locale locale = const Locale('zh'),
}) {
  return MaterialApp(
    locale: locale,
    themeMode: themeMode,
    theme: ThemeData.light(useMaterial3: true),
    darkTheme: ThemeData.dark(useMaterial3: true),
    localizationsDelegates: L10n.localizationsDelegates,
    supportedLocales: L10n.supportedLocales,
    home: Scaffold(
      body: SingleChildScrollView(child: child),
    ),
  );
}

void main() {
  group('ReadingLineSettingsPanel', () {
    testWidgets('disables all sliders when style is off, enables when dotted/dashed, disables size when solid',
        (tester) async {
      BookStyle latest = BookStyle(readingLineStyle: ReadingLineStyle.none.code);

      await tester.pumpWidget(
        _wrapTestApp(
          ReadingLineSettingsPanel(
            initialBookStyle: latest,
            isEInkOverride: false,
            previewBackgroundColor: Colors.white,
            previewTextColor: Colors.black87,
            onBack: () {},
            onStyleChanged: (updated) => latest = updated,
          ),
        ),
      );
      await tester.pumpAndSettle();

      Slider opacitySlider() =>
          tester.widget<Slider>(find.byKey(const ValueKey('reading-line-opacity-slider')));
      Slider thicknessSlider() =>
          tester.widget<Slider>(find.byKey(const ValueKey('reading-line-thickness-slider')));
      Slider sizeSlider() =>
          tester.widget<Slider>(find.byKey(const ValueKey('reading-line-size-slider')));
      Slider offsetSlider() =>
          tester.widget<Slider>(find.byKey(const ValueKey('reading-line-offset-slider')));

      // Off -> all sliders disabled
      expect(opacitySlider().onChanged, isNull);
      expect(thicknessSlider().onChanged, isNull);
      expect(sizeSlider().onChanged, isNull);
      expect(offsetSlider().onChanged, isNull);

      // Select dotted -> all 4 sliders enabled & dot spacing label visible
      await tester.tap(find.byKey(const ValueKey('reading-line-style-dotted')));
      await tester.pumpAndSettle();
      expect(latest.readingLineStyleEnum, ReadingLineStyle.dotted);
      expect(opacitySlider().onChanged, isNotNull);
      expect(thicknessSlider().onChanged, isNotNull);
      expect(sizeSlider().onChanged, isNotNull);
      expect(offsetSlider().onChanged, isNotNull);
      expect(find.text('点距大小'), findsOneWidget);

      // Select dashed -> dash size label visible
      await tester.tap(find.byKey(const ValueKey('reading-line-style-dashed')));
      await tester.pumpAndSettle();
      expect(latest.readingLineStyleEnum, ReadingLineStyle.dashed);
      expect(sizeSlider().onChanged, isNotNull);
      expect(find.text('虚线大小'), findsOneWidget);

      // Select solid -> opacity/thickness/offset enabled, size disabled with hint
      await tester.tap(find.byKey(const ValueKey('reading-line-style-solid')));
      await tester.pumpAndSettle();
      expect(latest.readingLineStyleEnum, ReadingLineStyle.solid);
      expect(opacitySlider().onChanged, isNotNull);
      expect(thicknessSlider().onChanged, isNotNull);
      expect(sizeSlider().onChanged, isNull);
      expect(offsetSlider().onChanged, isNotNull);
      expect(find.text('实线模式不适用'), findsOneWidget);
    });

    testWidgets('reset button restores default parameters', (tester) async {
      BookStyle latest = BookStyle(
        readingLineStyle: ReadingLineStyle.dashed.code,
        readingLineOpacity: 0.9,
        readingLineThickness: 2.5,
        readingLineSize: 12.0,
        readingLineOffset: 6.0,
      );

      await tester.pumpWidget(
        _wrapTestApp(
          ReadingLineSettingsPanel(
            initialBookStyle: latest,
            isEInkOverride: false,
            previewBackgroundColor: Colors.black,
            previewTextColor: Colors.white,
            onBack: () {},
            onStyleChanged: (updated) => latest = updated,
          ),
          themeMode: ThemeMode.dark,
        ),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.byKey(const ValueKey('reading-line-reset-btn')));
      await tester.pumpAndSettle();

      expect(latest.readingLineStyleEnum, ReadingLineStyle.dashed);
      expect(latest.readingLineOpacity, BookStyle.defaultReadingLineOpacity);
      expect(latest.readingLineThickness, BookStyle.defaultReadingLineThickness);
      expect(latest.readingLineSize, BookStyle.defaultReadingLineSize);
      expect(latest.readingLineOffset, BookStyle.defaultReadingLineOffset);
    });

    testWidgets('renders cleanly in E-INK mode with zero border radius preview card',
        (tester) async {
      await tester.pumpWidget(
        _wrapTestApp(
          ReadingLineSettingsSection(
            initialBookStyle: BookStyle(
              readingLineStyle: ReadingLineStyle.dotted.code,
              readingLineOpacity: 0.8,
              readingLineThickness: 1.5,
              readingLineSize: 5.0,
              readingLineOffset: 2.0,
            ),
            isEInkOverride: true,
            onStyleChanged: (_) {},
          ),
        ),
      );
      await tester.pumpAndSettle();

      final previewContainer = tester.widget<Container>(
        find.byKey(const ValueKey('reading-line-preview-card')),
      );
      final decoration = previewContainer.decoration as BoxDecoration;
      expect(decoration.color, Colors.white);
      expect(decoration.borderRadius, BorderRadius.zero);
    });
  });

  group('ReadingLineQuickRow', () {
    testWidgets('triggers style selection and customize callback', (tester) async {
      ReadingLineStyle? selected;
      bool opened = false;

      await tester.pumpWidget(
        _wrapTestApp(
          ReadingLineQuickRow(
            bookStyle: BookStyle(),
            isEInkOverride: false,
            onSelectStyle: (s) => selected = s,
            onOpenDetail: () => opened = true,
          ),
        ),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.byKey(const ValueKey('reading-line-style-dashed')));
      await tester.pumpAndSettle();
      expect(selected, ReadingLineStyle.dashed);

      await tester.tap(find.byKey(const ValueKey('reading-line-customize-btn')));
      await tester.pumpAndSettle();
      expect(opened, isTrue);
    });
  });
}
