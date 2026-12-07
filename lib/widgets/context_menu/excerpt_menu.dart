import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/enums/selection_menu_action.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/selection_snapshot.dart';
import 'package:anx_reader/providers/ai_workspace.dart';
import 'package:flutter/material.dart';
import 'package:anx_reader/widgets/context_menu/selection_mark_style_picker.dart';

String selectionActionLabel(BuildContext context, SelectionMenuAction action,
    {bool dictionary = false, bool generating = false}) {
  final l = L10n.of(context);
  return switch (action) {
    SelectionMenuAction.highlight => l.selectionHighlight,
    SelectionMenuAction.lookupOrTranslate =>
      dictionary ? l.contextMenuLookup : l.contextMenuTranslate,
    SelectionMenuAction.ai =>
      generating ? l.selectionStopAndExplain : l.selectionExplain,
    SelectionMenuAction.bringToQuestion => l.selectionBringToQuestion,
    SelectionMenuAction.addToVocabulary => l.contextMenuAddToVocabulary,
    SelectionMenuAction.copy => l.contextMenuCopy,
    SelectionMenuAction.webSearch => l.contextMenuWebSearch,
    SelectionMenuAction.paragraphTranslate => l.contextMenuParagraphTranslate,
    SelectionMenuAction.narrate => l.contextMenuNarrate,
    SelectionMenuAction.saveDifficulty => l.selectionMenuSaveDifficulty,
    SelectionMenuAction.note => l.contextMenuWriteIdea,
    SelectionMenuAction.share => l.contextMenuShare,
  };
}

IconData selectionActionIcon(SelectionMenuAction action) => switch (action) {
      SelectionMenuAction.highlight => Icons.border_color_outlined,
      SelectionMenuAction.lookupOrTranslate => Icons.menu_book_outlined,
      SelectionMenuAction.ai => Icons.auto_awesome_outlined,
      SelectionMenuAction.bringToQuestion => Icons.chat_bubble_outline,
      SelectionMenuAction.addToVocabulary => Icons.library_add_outlined,
      SelectionMenuAction.copy => Icons.copy,
      SelectionMenuAction.webSearch => Icons.language,
      SelectionMenuAction.paragraphTranslate => Icons.translate,
      SelectionMenuAction.narrate => Icons.headphones,
      SelectionMenuAction.saveDifficulty => Icons.inventory_2_outlined,
      SelectionMenuAction.note => Icons.edit_note,
      SelectionMenuAction.share => Icons.share_outlined,
    };

/// Pure presentation of the shared selection session. No lookup or persistence
/// starts as a side effect of building or updating this toolbar.
class ExcerptMenu extends StatelessWidget {
  const ExcerptMenu({
    super.key,
    required this.controller,
    required this.actions,
    required this.dictionary,
    required this.onAction,
    required this.onMore,
    required this.onClose,
    required this.onRange,
    required this.onAdjust,
    required this.onExtend,
    required this.onUndoExtension,
    required this.onShowEnd,
    this.onMarkStyle,
    this.onMarkColor,
    this.onDeleteMark,
    this.generating = false,
    this.compact = false,
  });

  final AiWorkspaceController controller;
  final List<SelectionMenuAction> actions;
  final bool dictionary;
  final bool generating;
  final bool compact;
  final ValueChanged<SelectionMenuAction> onAction;
  final VoidCallback onMore;
  final VoidCallback onClose;
  final ValueChanged<SelectionRangeType> onRange;
  final void Function(String endpoint, int direction, String unit) onAdjust;
  final VoidCallback onExtend;
  final VoidCallback onUndoExtension;
  final VoidCallback onShowEnd;
  final ValueChanged<String>? onMarkStyle;
  final ValueChanged<String>? onMarkColor;
  final VoidCallback? onDeleteMark;

  @override
  Widget build(BuildContext context) {
    final selection = controller.selection;
    if (selection == null) return const SizedBox.shrink();
    final l = L10n.of(context);
    final minimum = Prefs().eInkMode ? 56.0 : 48.0;
    final adjusting = controller.selectionToolPage == SelectionToolPage.range;
    final styling = controller.selectionToolPage == SelectionToolPage.style;
    final busy = controller.selectionBusy || selection.resolvingRange;
    final markType = controller.selectionMarkType;
    final style = OutlinedButton.styleFrom(
        minimumSize: Size(minimum, minimum),
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 8));
    final styleButton = TextButton(
      key: const ValueKey('selection-style'),
      style: TextButton.styleFrom(minimumSize: Size(minimum, minimum)),
      onPressed: busy
          ? null
          : () => controller.setSelectionToolPage(
              styling ? SelectionToolPage.actions : SelectionToolPage.style),
      child: Text(l.selectionQuickStyle),
    );
    final inheritedTheme = Theme.of(context);
    final theme = Prefs().eInkMode
        ? inheritedTheme.copyWith(
            colorScheme: const ColorScheme.light(
                primary: Colors.black,
                onPrimary: Colors.white,
                secondary: Colors.black,
                onSecondary: Colors.white,
                secondaryContainer: Colors.white,
                onSecondaryContainer: Colors.black,
                surface: Colors.white,
                onSurface: Colors.black,
                outline: Colors.black,
                error: Colors.black),
          )
        : inheritedTheme;
    return Theme(
        data: theme,
        child: Material(
          color: Prefs().eInkMode
              ? Colors.white
              : Theme.of(context).colorScheme.surface,
          shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(Prefs().eInkMode ? 0 : 8),
              side: BorderSide(
                  color: Prefs().eInkMode
                      ? Colors.black
                      : Theme.of(context).colorScheme.outline)),
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: controller.selectionEditsMark
                ? _markEditor(context, minimum, busy)
                : Column(mainAxisSize: MainAxisSize.min, children: [
                    if (!compact)
                      Row(children: [
                        Expanded(
                            child: Text(selection.text,
                                maxLines: 2, overflow: TextOverflow.ellipsis)),
                        IconButton(
                            tooltip: l.selectionContinue,
                            constraints: BoxConstraints(
                                minWidth: minimum, minHeight: minimum),
                            onPressed: onClose,
                            icon: const Icon(Icons.close)),
                      ]),
                    if (!compact) const SizedBox(height: 8),
                    if (selection.supportsRangeSelection &&
                        (!compact || adjusting)) ...[
                      Wrap(spacing: 8, runSpacing: 8, children: [
                        for (final type in [
                          SelectionRangeType.character,
                          SelectionRangeType.word,
                          SelectionRangeType.sentence,
                          SelectionRangeType.paragraph
                        ])
                          OutlinedButton(
                            key: ValueKey('selection-range-${type.name}'),
                            style: style.copyWith(
                                side: selection.rangeType == type
                                    ? WidgetStatePropertyAll(BorderSide(
                                        width: 2,
                                        color: theme.colorScheme.primary))
                                    : null),
                            onPressed: controller.selectionBusy
                                ? null
                                : () => onRange(type),
                            child: Text(switch (type) {
                              SelectionRangeType.character =>
                                l.selectionQuickCharacter,
                              SelectionRangeType.word => l.selectionQuickWord,
                              SelectionRangeType.sentence =>
                                l.selectionQuickSentence,
                              _ => l.selectionQuickParagraph,
                            }),
                          ),
                        if (!compact)
                          TextButton(
                            key: const ValueKey('selection-fine-tune'),
                            style: TextButton.styleFrom(
                                minimumSize: Size(minimum, minimum)),
                            onPressed: controller.selectionBusy
                                ? null
                                : () => controller.setSelectionToolPage(
                                    adjusting
                                        ? SelectionToolPage.actions
                                        : SelectionToolPage.range),
                            child: Text(l.selectionFineTune),
                          ),
                      ]),
                      const SizedBox(height: 8),
                    ],
                    Wrap(spacing: 8, runSpacing: 8, children: [
                      for (final action in actions) ...[
                        if (compact)
                          TextButton(
                            key: ValueKey('selection-action-${action.name}'),
                            style: TextButton.styleFrom(
                                minimumSize: Size(minimum, minimum),
                                padding:
                                    const EdgeInsets.symmetric(horizontal: 6)),
                            onPressed: busy ? null : () => onAction(action),
                            child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Icon(selectionActionIcon(action), size: 18),
                                  Text(
                                    action == SelectionMenuAction.highlight &&
                                            markType.startsWith('underline')
                                        ? l.selectionUnderline
                                        : selectionActionLabel(context, action,
                                            dictionary: dictionary,
                                            generating: generating),
                                    textAlign: TextAlign.center,
                                  ),
                                ]),
                          )
                        else
                          OutlinedButton(
                            key: ValueKey('selection-action-${action.name}'),
                            style: style,
                            onPressed: busy ? null : () => onAction(action),
                            child: Text(
                                action == SelectionMenuAction.highlight &&
                                        markType.startsWith('underline')
                                    ? l.selectionUnderline
                                    : selectionActionLabel(context, action,
                                        dictionary: dictionary,
                                        generating: generating),
                                textAlign: TextAlign.center),
                          ),
                        if (!compact && action == SelectionMenuAction.highlight)
                          styleButton,
                      ],
                      if (compact &&
                          actions.contains(SelectionMenuAction.highlight))
                        styleButton,
                      if (compact && selection.supportsRangeSelection)
                        IconButton(
                          key: const ValueKey('selection-fine-tune'),
                          constraints: BoxConstraints(
                              minWidth: minimum, minHeight: minimum),
                          tooltip: l.selectionFineTune,
                          onPressed: busy
                              ? null
                              : () => controller.setSelectionToolPage(
                                    adjusting
                                        ? SelectionToolPage.actions
                                        : SelectionToolPage.range,
                                  ),
                          icon: const Icon(Icons.tune),
                        ),
                      if (compact)
                        IconButton(
                          constraints: BoxConstraints(
                              minWidth: minimum, minHeight: minimum),
                          tooltip: l.contextMenuMore,
                          onPressed: busy ? null : onMore,
                          icon: const Icon(Icons.more_horiz),
                        )
                      else
                        OutlinedButton(
                            style: style,
                            onPressed: busy ? null : onMore,
                            child: Text(l.contextMenuMore)),
                      if (compact)
                        IconButton(
                          constraints: BoxConstraints(
                              minWidth: minimum, minHeight: minimum),
                          tooltip: l.selectionContinue,
                          onPressed: onClose,
                          icon: const Icon(Icons.close),
                        ),
                    ]),
                    if (selection.resolvingRange || selection.wordFallback)
                      Padding(
                          padding: const EdgeInsets.only(top: 8),
                          child: Text(selection.resolvingRange
                              ? l.selectionResolvingWord
                              : l.selectionWordFallback)),
                    if (styling) ...[
                      const Divider(height: 24),
                      SelectionMarkStylePicker(
                          controller: controller, compact: compact),
                    ],
                    if (adjusting) ...[
                      const Divider(height: 24),
                      Wrap(spacing: 8, runSpacing: 8, children: [
                        for (final endpoint in ['start', 'end'])
                          ChoiceChip(
                              visualDensity: Prefs().eInkMode
                                  ? const VisualDensity(vertical: 4)
                                  : VisualDensity.standard,
                              side: Prefs().eInkMode
                                  ? const BorderSide(color: Colors.black)
                                  : null,
                              label: Text(endpoint == 'start'
                                  ? l.selectionAdjustStart
                                  : l.selectionAdjustEnd),
                              materialTapTargetSize:
                                  MaterialTapTargetSize.padded,
                              selected:
                                  controller.selectionEndpoint == endpoint,
                              onSelected: (_) =>
                                  controller.setSelectionRangeOptions(
                                      endpoint: endpoint)),
                        SizedBox(
                            height: minimum,
                            child: DropdownButton<String>(
                              value: controller.selectionUnit,
                              itemHeight: minimum,
                              items: [
                                DropdownMenuItem(
                                    value: 'character',
                                    child: Text(l.selectionUnitCharacter)),
                                DropdownMenuItem(
                                    value: 'word',
                                    child: Text(l.selectionUnitWord)),
                                DropdownMenuItem(
                                    value: 'sentence',
                                    child: Text(l.selectionUnitSentence)),
                              ],
                              onChanged: (value) => controller
                                  .setSelectionRangeOptions(unit: value),
                            )),
                      ]),
                      Wrap(spacing: 8, runSpacing: 8, children: [
                        for (final direction in [-1, 1])
                          OutlinedButton.icon(
                              style: style,
                              onPressed: _canAdjust(selection, direction)
                                  ? () => onAdjust(controller.selectionEndpoint,
                                      direction, controller.selectionUnit)
                                  : null,
                              icon: Icon(direction < 0
                                  ? Icons.chevron_left
                                  : Icons.chevron_right),
                              label: Text(direction < 0
                                  ? l.selectionMoveEarlier
                                  : l.selectionMoveLater)),
                        OutlinedButton(
                            style: style,
                            onPressed:
                                selection.canExtendNextPage ? onExtend : null,
                            child: Text(selection.flow == 'scrolled'
                                ? l.selectionExtendScreen
                                : l.selectionExtendPage)),
                        if (selection.canUndoExtension)
                          OutlinedButton(
                              style: style,
                              onPressed: onUndoExtension,
                              child: Text(l.selectionUndoExtension)),
                        OutlinedButton(
                            style: style,
                            onPressed: selection.canShowSelectionEnd
                                ? onShowEnd
                                : null,
                            child: Text(l.selectionShowEnd)),
                      ]),
                      if (!selection.canExtendNextPage)
                        Padding(
                            padding: const EdgeInsets.only(top: 8),
                            child: Text(selection.extensionUnavailableReason ==
                                    'chapterEnd'
                                ? l.selectionChapterEnd
                                : l.selectionExtensionUnsupported)),
                    ],
                    if (controller.selectionBusy)
                      Padding(
                          padding: const EdgeInsets.only(top: 8),
                          child: Text(l.selectionSaving)),
                    if (controller.selectionError case final error?)
                      Padding(
                          padding: const EdgeInsets.only(top: 8),
                          child: Text(error,
                              style: TextStyle(
                                  color: Theme.of(context).colorScheme.error))),
                  ]),
          ),
        ));
  }

  Widget _markEditor(BuildContext context, double minimum, bool busy) {
    final l = L10n.of(context);
    final mark = controller.selectionEditingAnnotation;
    final unavailable = busy || mark == null;
    final hasNote = mark?.readerNote?.trim().isNotEmpty ?? false;
    final style = TextButton.styleFrom(minimumSize: Size(minimum, minimum));
    return Column(mainAxisSize: MainAxisSize.min, children: [
      if (mark != null)
        SelectionMarkStylePicker(
          controller: controller,
          compact: true,
          onType: onMarkStyle,
          onColor: onMarkColor,
        ),
      Wrap(spacing: 4, children: [
        if (actions.contains(SelectionMenuAction.copy))
          IconButton(
            key: const ValueKey('selection-copy-mark'),
            constraints: BoxConstraints(minWidth: minimum, minHeight: minimum),
            tooltip: l.contextMenuCopy,
            onPressed:
                unavailable ? null : () => onAction(SelectionMenuAction.copy),
            icon: const Icon(Icons.copy, size: 18),
          ),
        TextButton.icon(
          key: const ValueKey('selection-delete-mark'),
          style: style,
          onPressed: unavailable ? null : onDeleteMark,
          icon: const Icon(Icons.delete_outline, size: 18),
          label: Text(l.selectionDeleteMark),
        ),
        TextButton.icon(
          key: const ValueKey('selection-edit-thought'),
          style: style,
          onPressed:
              unavailable ? null : () => onAction(SelectionMenuAction.note),
          icon: const Icon(Icons.edit_note, size: 18),
          label:
              Text(hasNote ? l.selectionEditThought : l.contextMenuWriteIdea),
        ),
        IconButton(
          constraints: BoxConstraints(minWidth: minimum, minHeight: minimum),
          tooltip: l.contextMenuMore,
          onPressed: unavailable ? null : onMore,
          icon: const Icon(Icons.more_horiz),
        ),
        IconButton(
          constraints: BoxConstraints(minWidth: minimum, minHeight: minimum),
          tooltip: l.selectionContinue,
          onPressed: busy ? null : onClose,
          icon: const Icon(Icons.close),
        ),
      ]),
      if (controller.selectionError case final error?)
        Text(error)
      else if (busy)
        Text(mark == null ? l.selectionLoadingMark : l.selectionSaving),
    ]);
  }

  bool _canAdjust(SelectionSnapshot selection, int direction) =>
      controller.selectionEndpoint == 'start'
          ? direction < 0
              ? selection.canAdjustStartPrevious
              : selection.canAdjustStartNext
          : direction < 0
              ? selection.canAdjustEndPrevious
              : selection.canAdjustEndNext;
}
