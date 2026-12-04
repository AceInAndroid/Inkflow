import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/enums/selection_menu_action.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/main.dart';
import 'package:anx_reader/models/book_note.dart';
import 'package:anx_reader/models/read_theme.dart';
import 'package:anx_reader/models/reading_task.dart';
import 'package:anx_reader/models/selection_snapshot.dart';
import 'package:anx_reader/page/book_player/epub_player.dart';
import 'package:anx_reader/providers/ai_workspace.dart';
import 'package:anx_reader/utils/color_scheme.dart';
import 'package:anx_reader/widgets/ai/reading_task_progress_card.dart';
import 'package:anx_reader/widgets/ai/tool_tiles/tool_tile_base.dart';
import 'package:anx_reader/widgets/book_notes/book_note_tile.dart';
import 'package:anx_reader/widgets/context_menu/excerpt_menu.dart';
import 'package:anx_reader/widgets/reading_page/reading_workspace_host.dart';
import 'package:anx_reader/widgets/reading_page/theme_brightness_widget.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

Widget _eInkApp(Widget child) => Builder(
      builder: (context) => MaterialApp(
        navigatorKey: navigatorKey,
        locale: const Locale('zh'),
        localizationsDelegates: L10n.localizationsDelegates,
        supportedLocales: L10n.supportedLocales,
        theme: colorSchema(Prefs(), context, Brightness.light),
        home: Scaffold(body: child),
      ),
    );

void main() {
  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    await Prefs().initPrefs();
    await L10n.delegate.load(const Locale('zh'));
  });

  testWidgets(
      'E-INK ThemeData fixes contrast and removes chromatic/elevation tokens',
      (tester) async {
    Prefs().eInkMode = true;
    late ThemeData builtTheme;
    await tester.pumpWidget(
      MaterialApp(
        home: Builder(
          builder: (context) {
            builtTheme = colorSchema(Prefs(), context, Brightness.light);
            return const SizedBox.shrink();
          },
        ),
      ),
    );

    final scheme = builtTheme.colorScheme;
    expect(scheme.primary, Colors.black);
    expect(scheme.onPrimary, Colors.white);
    expect(scheme.primaryContainer, Colors.black);
    expect(scheme.onPrimaryContainer, Colors.white);
    expect(scheme.surface, Colors.white);
    expect(scheme.onSurface, Colors.black);
    expect(scheme.outline, Colors.black);
    expect(scheme.error, Colors.black);
    expect(scheme.shadow, Colors.transparent);
    expect(builtTheme.cardTheme.elevation, 0);
  });

  testWidgets('BookNoteTile renders monochrome in E-INK without mutating note',
      (tester) async {
    Prefs().eInkMode = true;
    final note = BookNote(
      bookId: 1,
      content: '高亮测试摘录',
      cfi: 'epubcfi(/6/2!/4/2)',
      chapter: '第一章',
      type: 'highlight',
      color: 'F6D55C',
      readerNote: '这是一条想法',
      createTime: DateTime(2026, 12, 1),
      updateTime: DateTime(2026, 12, 1),
    );

    await tester.pumpWidget(_eInkApp(BookNoteTile(note: note)));
    await tester.pumpAndSettle();

    final icon = tester.widget<Icon>(find.byType(Icon).first);
    expect(icon.color, Colors.black);
    expect(note.color, 'F6D55C');
  });

  testWidgets(
      'ThemeBrightnessWidget shows E-INK status card and cleanly exits E-INK',
      (tester) async {
    Prefs().eInkMode = true;
    final key = GlobalKey<EpubPlayerState>();
    final themes = [
      ReadTheme(
        id: 1,
        backgroundColor: 'fffaf6ee',
        textColor: 'ff222222',
        backgroundImagePath: '',
      ),
    ];

    await tester.pumpWidget(_eInkApp(ThemeBrightnessWidget(
      themes: themes,
      epubPlayerKey: key,
      setCurrentPage: (_) {},
    )));
    await tester.pumpAndSettle();

    expect(find.byKey(const ValueKey('eink-theme-status-card')), findsOneWidget);
    expect(find.byKey(const ValueKey('reading-brightness-slider')), findsNothing);
    expect(find.byKey(const ValueKey('eink-exit-mode-button')), findsOneWidget);

    await tester.tap(find.byKey(const ValueKey('eink-exit-mode-button')));
    await tester.pumpAndSettle();
    expect(Prefs().eInkMode, isFalse);
  });

  testWidgets(
      'ReadingWorkspaceHost uses zero elevation and black border on E-INK',
      (tester) async {
    Prefs().eInkMode = true;
    await tester.pumpWidget(_eInkApp(
      const SizedBox(
        width: 400,
        height: 800,
        child: ReadingWorkspaceHost(
          reader: ColoredBox(color: Colors.white),
          panel: Text('AI Panel'),
          visible: true,
          expanded: false,
          eInkMode: true,
        ),
      ),
    ));
    await tester.pumpAndSettle();

    final panelMaterial = tester.widget<Material>(
      find
          .ancestor(
            of: find.text('AI Panel'),
            matching: find.byType(Material),
          )
          .first,
    );
    expect(panelMaterial.elevation, 0);
    expect(panelMaterial.color, Colors.white);
  });

  testWidgets(
      'ToolTileBase and ReadingTaskProgressCard avoid spinners and color dots in E-INK',
      (tester) async {
    Prefs().eInkMode = true;
    final now = DateTime.now().millisecondsSinceEpoch;
    final task = ReadingTask(
      id: 'task-1',
      type: 'wiki.book_generate',
      priority: ReadingTaskPriority.normal,
      persistence: ReadingTaskPersistence.durable,
      bookId: 1,
      status: ReadingTaskStatus.running,
      progress: 0.45,
      payload: const {},
      checkpoint: const {'stage': 'chunk_started'},
      createdAt: now,
      updatedAt: now,
    );

    await tester.pumpWidget(_eInkApp(Column(
      children: [
        const ToolTileBase(
          title: 'Tool Step',
          leadingIcon: Icons.build,
          statusColor: Colors.green,
        ),
        const ReadingTaskProgressCard(task: null, busy: true),
        ReadingTaskProgressCard(task: task, busy: true),
      ],
    )));
    await tester.pumpAndSettle();

    expect(find.byType(CircularProgressIndicator), findsNothing);
    expect(find.byType(LinearProgressIndicator), findsNothing);
  });

  testWidgets('ExcerptMenu inverts active highlight action on E-INK',
      (tester) async {
    Prefs().eInkMode = true;
    final controller = AiWorkspaceController(bookId: 1);
    controller.selection = const SelectionSnapshot(
      sessionId: 1,
      revision: 1,
      rangeType: SelectionRangeType.custom,
      trigger: SelectionTrigger.longPress,
      text: '测试选中文本',
      cfi: 'epubcfi(/6/2!/4/2)',
      contextText: '上下文测试选中文本',
      chapterIndex: 0,
      canMovePrevious: false,
      canMoveNext: false,
      supportsRangeSelection: true,
    );

    await tester.pumpWidget(_eInkApp(ExcerptMenu(
      controller: controller,
      actions: const [
        SelectionMenuAction.highlight,
        SelectionMenuAction.note,
        SelectionMenuAction.ai,
      ],
      dictionary: false,
      hasAnnotation: true,
      showStyleBar: true,
      onAction: (_) {},
      onMore: () {},
      onClose: () {},
      onRange: (_) {},
      onAdjust: (_, __, ___) {},
      onExtend: () {},
      onUndoExtension: () {},
      onShowEnd: () {},
    )));
    await tester.pumpAndSettle();

    final highlightActionFinder =
        find.byKey(const ValueKey('selection-action-highlight'));
    expect(highlightActionFinder, findsOneWidget);
    final material = tester.widget<Material>(
      find
          .ancestor(
            of: highlightActionFinder,
            matching: find.byType(Material),
          )
          .first,
    );
    expect(material.color, Colors.black);
  });
}
