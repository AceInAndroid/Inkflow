import 'package:anx_reader/widgets/context_menu/selection_action_policy.dart';
import 'package:anx_reader/enums/selection_menu_action.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('touch restores mark and note ahead of a stored action order', () {
    final order = SelectionMenuAction.decodeOrder([
      'lookupOrTranslate',
      'ai',
      'copy',
      'highlight',
      'note',
    ]);
    final policy = SelectionActionPolicy.forSelection(
      'A passage with several words.',
      aiEnabled: true,
      vocabularyEnabled: true,
      footnote: false,
      prioritizeMarkAndNote: true,
      actionOrder: order,
    );
    expect(policy.primaryActions, [
      SelectionMenuAction.highlight,
      SelectionMenuAction.note,
      SelectionMenuAction.lookupOrTranslate,
    ]);
    expect(policy.moreActions.take(2), [
      SelectionMenuAction.ai,
      SelectionMenuAction.copy,
    ]);
    expect(policy.moreActions, isNot(contains(SelectionMenuAction.highlight)));
    expect(policy.moreActions, isNot(contains(SelectionMenuAction.note)));
  });

  test('touch priority respects disabled actions and footnote eligibility', () {
    SelectionActionPolicy policy({required bool footnote}) =>
        SelectionActionPolicy.forSelection(
          'A passage with several words.',
          aiEnabled: true,
          vocabularyEnabled: true,
          footnote: footnote,
          prioritizeMarkAndNote: true,
          enabledActions: SelectionMenuAction.values.toSet()
            ..remove(SelectionMenuAction.note),
        );
    final text = policy(footnote: false);
    final footnote = policy(footnote: true);
    expect(text.primaryActions.first, SelectionMenuAction.highlight);
    expect(footnote.primaryActions,
        isNot(contains(SelectionMenuAction.highlight)));
    for (final result in [text, footnote]) {
      expect([...result.primaryActions, ...result.moreActions],
          isNot(contains(SelectionMenuAction.note)));
    }
  });

  test('word selection shows five actions in default order', () {
    final policy = SelectionActionPolicy.forSelection(
      'reading',
      aiEnabled: true,
      vocabularyEnabled: true,
      footnote: false,
    );

    expect(policy.isDictionaryLookup, isTrue);
    expect(policy.primaryActions, [
      SelectionMenuAction.copy,
      SelectionMenuAction.highlight,
      SelectionMenuAction.note,
      SelectionMenuAction.lookupOrTranslate,
      SelectionMenuAction.ai,
    ]);
    expect(policy.moreActions, contains(SelectionMenuAction.addToVocabulary));
    expect(policy.moreActions, contains(SelectionMenuAction.saveDifficulty));
  });

  test(
      'passage selection shows five actions in default order',
      () {
    final policy = SelectionActionPolicy.forSelection(
      'A selected sentence with several words.',
      aiEnabled: true,
      vocabularyEnabled: true,
      footnote: false,
    );

    expect(policy.isDictionaryLookup, isFalse);
    expect(policy.primaryActions, [
      SelectionMenuAction.copy,
      SelectionMenuAction.highlight,
      SelectionMenuAction.note,
      SelectionMenuAction.lookupOrTranslate,
      SelectionMenuAction.ai,
    ]);
  });

  test('disabled capabilities and footnotes remove unavailable actions', () {
    final policy = SelectionActionPolicy.forSelection(
      '词语',
      aiEnabled: false,
      vocabularyEnabled: false,
      footnote: true,
    );

    expect(policy.primaryActions, isNot(contains(SelectionMenuAction.ai)));
    expect(
      policy.primaryActions,
      isNot(contains(SelectionMenuAction.addToVocabulary)),
    );
    expect(policy.moreActions, isNot(contains(SelectionMenuAction.note)));
    expect(
      policy.moreActions,
      isNot(contains(SelectionMenuAction.saveDifficulty)),
    );
  });

  test('user configuration hides actions and controls their order', () {
    final policy = SelectionActionPolicy.forSelection(
      'A selected sentence with several words.',
      aiEnabled: true,
      vocabularyEnabled: true,
      footnote: false,
      actionOrder: const [
        SelectionMenuAction.copy,
        SelectionMenuAction.note,
        SelectionMenuAction.ai,
        SelectionMenuAction.webSearch,
        SelectionMenuAction.paragraphTranslate,
        SelectionMenuAction.saveDifficulty,
        SelectionMenuAction.lookupOrTranslate,
        SelectionMenuAction.addToVocabulary,
        SelectionMenuAction.narrate,
        SelectionMenuAction.share,
      ],
      enabledActions: SelectionMenuAction.values
          .where((action) =>
              action != SelectionMenuAction.webSearch &&
              action != SelectionMenuAction.paragraphTranslate &&
              action != SelectionMenuAction.saveDifficulty)
          .toSet(),
    );

    expect(policy.primaryActions, [
      SelectionMenuAction.copy,
      SelectionMenuAction.note,
      SelectionMenuAction.ai,
      SelectionMenuAction.lookupOrTranslate,
      SelectionMenuAction.narrate,
    ]);
    expect(policy.moreActions, isNot(contains(SelectionMenuAction.webSearch)));
    expect(
      policy.moreActions,
      isNot(contains(SelectionMenuAction.paragraphTranslate)),
    );
    expect(
      policy.moreActions,
      isNot(contains(SelectionMenuAction.saveDifficulty)),
    );
  });
}
