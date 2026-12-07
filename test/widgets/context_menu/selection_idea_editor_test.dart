import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/selection_snapshot.dart';
import 'package:anx_reader/providers/ai_workspace.dart';
import 'package:anx_reader/widgets/context_menu/selection_idea_editor.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

SelectionSnapshot _sampleSelection({
  String text = '阅读是与作者的深度对话。',
  String cfi = 'epubcfi(/6/4!/4/2:0)',
}) =>
    SelectionSnapshot(
      sessionId: 10,
      revision: 1,
      rangeType: SelectionRangeType.sentence,
      trigger: SelectionTrigger.longPress,
      text: text,
      cfi: cfi,
      contextText: '上下文片段',
      chapterIndex: 0,
      canMovePrevious: true,
      canMoveNext: true,
      supportsRangeSelection: true,
    );

Widget _wrap(Widget child, {bool zh = true, bool eink = false}) => MaterialApp(
      locale: Locale(zh ? 'zh' : 'en'),
      localizationsDelegates: L10n.localizationsDelegates,
      supportedLocales: L10n.supportedLocales,
      home: MediaQuery(
        data: MediaQueryData(disableAnimations: eink),
        child: Scaffold(body: child),
      ),
    );

void main() {
  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    await Prefs().initPrefs();
    await L10n.delegate.load(const Locale('zh'));
    await L10n.delegate.load(const Locale('en'));
  });

  testWidgets(
      'idea editor supports quick intent tags and per-CFI draft retention',
      (tester) async {
    final controller = AiWorkspaceController(bookId: 2);
    addTearDown(controller.dispose);
    final sel = _sampleSelection();
    controller.updateSelection(sel);
    controller.openSelectionPanel(SelectionPanelPage.note);

    var saved = 0;
    await tester.pumpWidget(_wrap(SelectionIdeaEditor(
      controller: controller,
      target: sel,
      chapterTitle: '第一章',
      editorUnavailable: false,
      onSave: () => saved++,
    )));
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const ValueKey('idea-tag-keyPoint')));
    await tester.pump();
    expect(controller.selectionNoteDraft, startsWith('【重点】'));
    expect(controller.ideaDraftForCfi(sel.cfi), startsWith('【重点】'));

    await tester.enterText(find.byType(TextFormField), '【重点】 很重要的观点');
    expect(controller.ideaDraftForCfi(sel.cfi), '【重点】 很重要的观点');

    // Reopen panel for the same CFI restores the draft
    controller.returnToSelection();
    controller.openSelectionPanel(SelectionPanelPage.note);
    expect(controller.selectionNoteDraft, '【重点】 很重要的观点');

    await tester.tap(find.widgetWithText(FilledButton, '保存'));
    expect(saved, 1);
  });
}
