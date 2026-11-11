import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/enums/book_sync_status.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/book.dart';
import 'package:anx_reader/models/tag.dart';
import 'package:anx_reader/page/device_desktop/device_desktop_shell.dart';
import 'package:anx_reader/page/home_page/bookshelf_page.dart';
import 'package:anx_reader/providers/book_list.dart';
import 'package:anx_reader/providers/sync.dart';
import 'package:anx_reader/providers/tags.dart';
import 'package:anx_reader/widgets/bookshelf/book_sync_status_icon.dart';
import 'package:anx_reader/widgets/bookshelf/spining_sync_icon.dart';
import 'package:anx_reader/widgets/bookshelf/sync_button.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _EmptyBooks extends BookList {
  @override
  Future<List<List<Book>>> build() async => [];

  @override
  Future<void> refresh() async => state = const AsyncData([]);
}

class _EmptyTags extends TagList {
  @override
  Future<List<Tag>> build() async => [];
}

void main() {
  final container = ProviderContainer(overrides: [
    bookListProvider.overrideWith(_EmptyBooks.new),
    tagListProvider.overrideWith(_EmptyTags.new),
  ]);
  tearDownAll(container.dispose);

  setUp(() async {
    SharedPreferences.setMockInitialValues({'deviceDisplayProfile': 'eink'});
    await Prefs().initPrefs();
  });

  testWidgets('shelf status labels have readable contrast before and after tap',
      (tester) async {
    await tester.pumpWidget(UncontrolledProviderScope(
      container: container,
      child: const MaterialApp(
        locale: Locale('en'),
        localizationsDelegates: L10n.localizationsDelegates,
        supportedLocales: L10n.supportedLocales,
        home: DeviceDesktopShell(bookshelf: BookshelfPage(desktopLayout: true)),
      ),
    ));
    await tester.pumpAndSettle();
    final reading = find.byType(FilterChip).at(1);
    final label = find.descendant(of: reading, matching: find.byType(Text));
    void expectReadable() {
      final chip = tester.widget<FilterChip>(reading);
      final paragraph = tester.renderObject<RenderParagraph>(label);
      final foreground = paragraph.text.style!.color!;
      final background = chip.selected
          ? chip.selectedColor ??
              Theme.of(tester.element(reading)).colorScheme.secondaryContainer
          : chip.backgroundColor!;
      final light = foreground.computeLuminance();
      final dark = background.computeLuminance();
      final contrast = light > dark
          ? (light + .05) / (dark + .05)
          : (dark + .05) / (light + .05);
      expect(contrast, greaterThanOrEqualTo(7));
    }

    expectReadable();
    await tester.tap(reading);
    await tester.pumpAndSettle();
    expect(tester.widget<FilterChip>(reading).selected, isTrue);
    expectReadable();
    await tester.tap(reading);
    await tester.pumpAndSettle();
    expect(tester.widget<FilterChip>(reading).selected, isFalse);
    expectReadable();
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('eink sync indicators remain visible without continuous frames',
      (tester) async {
    await tester.pumpWidget(UncontrolledProviderScope(
      container: container,
      child: const MaterialApp(
        home: Scaffold(
            body: Column(children: [
          SyncButton(),
          BookSyncStatusIcon(syncStatus: BookSyncStatusEnum.checking),
          BookSyncStatusIcon(syncStatus: BookSyncStatusEnum.downloading),
          BookSyncStatusIcon(syncStatus: BookSyncStatusEnum.uploading),
        ])),
      ),
    ));
    final state = container.read(syncProvider);
    container
        .read(syncProvider.notifier)
        .changeState(state.copyWith(isSyncing: true));
    await tester.pump();
    await tester.pump(const Duration(seconds: 2));
    expect(find.byIcon(Icons.sync), findsWidgets);
    expect(find.byType(SpiningSyncIcon), findsNothing);
    expect(find.byType(CircularProgressIndicator), findsNothing);
    expect(tester.binding.hasScheduledFrame, isFalse);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('standard display retains animated coloured sync status',
      (tester) async {
    SharedPreferences.setMockInitialValues(
        {'deviceDisplayProfile': 'standard'});
    await Prefs().initPrefs();
    await tester.pumpWidget(UncontrolledProviderScope(
      container: container,
      child: const MaterialApp(
        home: Scaffold(
            body: Column(children: [
          SyncButton(),
          BookSyncStatusIcon(syncStatus: BookSyncStatusEnum.downloading),
        ])),
      ),
    ));
    final state = container.read(syncProvider);
    container
        .read(syncProvider.notifier)
        .changeState(state.copyWith(isSyncing: true));
    await tester.pump();
    await tester.pump(const Duration(seconds: 2));
    expect(find.byType(SpiningSyncIcon), findsNWidgets(2));
    expect(tester.binding.hasScheduledFrame, isTrue);
    expect(
        tester
            .widgetList<Icon>(find.byType(Icon))
            .any((icon) => icon.color == Colors.blue),
        isTrue);
    await tester.pumpWidget(const SizedBox());
    expect(tester.takeException(), isNull);
  });
}
