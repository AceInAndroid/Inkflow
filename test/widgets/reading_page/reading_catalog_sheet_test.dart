import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/book.dart';
import 'package:anx_reader/models/book_notes_state.dart';
import 'package:anx_reader/models/toc_item.dart';
import 'package:anx_reader/page/book_player/epub_player.dart';
import 'package:anx_reader/providers/book_notes.dart';
import 'package:anx_reader/providers/book_toc.dart';
import 'package:anx_reader/widgets/reading_page/reading_catalog_sheet.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

Book _sampleBook() => Book(
      id: 99,
      title: '测试书籍',
      coverPath: '',
      filePath: '',
      lastReadPosition: '',
      readingPercentage: 0.42,
      author: '测试作者',
      isDeleted: false,
      rating: 0,
      createTime: DateTime(2026),
      updateTime: DateTime(2026),
    );

void main() {
  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    await Prefs().initPrefs();
    await L10n.delegate.load(const Locale('zh'));
  });

  testWidgets(
      'ReadingCatalogSheet renders 3 tabs and prefills initial search query',
      (tester) async {
    final book = _sampleBook();
    final key = GlobalKey<EpubPlayerState>();

    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          bookTocProvider.overrideWith(() => _FakeBookToc([
                TocItem(
                  id: '1',
                  href: 'ch1.xhtml',
                  label: '第一章 开始',
                  level: 0,
                  startPage: 1,
                  startPercentage: 0.10,
                  subitems: const [],
                ),
              ])),
          bookNotesControllerProvider(book).overrideWith(
            () => _FakeBookNotesController(),
          ),
        ],
        child: MaterialApp(
          locale: const Locale('zh'),
          localizationsDelegates: L10n.localizationsDelegates,
          supportedLocales: L10n.supportedLocales,
          home: Scaffold(
            body: ReadingCatalogSheet(
              book: book,
              epubPlayerKey: key,
              hideAppBarAndBottomBar: (_) {},
              onClose: () {},
              initialTab: ReadingCatalogTab.search,
              initialSearchQuery: '关键词',
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('测试书籍'), findsWidgets);
    expect(find.text('目录'), findsOneWidget);
    expect(find.text('搜本书'), findsWidgets);
    expect(find.text('笔记与书签'), findsOneWidget);
    final field = tester
        .widget<TextField>(find.byKey(const ValueKey('catalog-search-input')));
    expect(field.controller?.text, '关键词');

    // Switch to Contents tab
    await tester.tap(find.text('目录'));
    await tester.pumpAndSettle();
    expect(find.text('第一章 开始'), findsOneWidget);

    // Switch to Notes & Bookmarks tab
    await tester.tap(find.text('笔记与书签'));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('catalog-note-filter-ideas')),
        findsOneWidget);
    expect(find.byKey(const ValueKey('catalog-note-filter-highlights')),
        findsOneWidget);
    expect(find.byKey(const ValueKey('catalog-note-filter-bookmarks')),
        findsOneWidget);
  });
}

class _FakeBookToc extends BookToc {
  _FakeBookToc(this._items);
  final List<TocItem> _items;
  @override
  List<TocItem> build() => _items;
}

class _FakeBookNotesController extends BookNotesController {
  @override
  Future<BookNotesState> build(Book book) async => BookNotesState(
        book: book,
        allNotes: const [],
        visibleNotes: const [],
        selectedNoteIds: const {},
        showBookmarks: true,
        enabledTypeColors: const {},
        viewSortMode: const NotesSortMode(
          field: NotesSortField.createdTime,
          direction: SortDirection.desc,
        ),
        exportSortMode: const NotesSortMode(
          field: NotesSortField.createdTime,
          direction: SortDirection.desc,
        ),
      );
}
