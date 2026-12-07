import 'dart:math' as math;

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/models/selection_snapshot.dart';
import 'package:anx_reader/page/reading_page.dart';
import 'package:anx_reader/providers/ai_workspace.dart';
import 'package:anx_reader/service/dictionary/reading_lookup_candidate_resolver.dart';
import 'package:anx_reader/utils/env_var.dart';
import 'package:anx_reader/utils/platform_utils.dart';
import 'package:anx_reader/widgets/context_menu/excerpt_menu.dart';
import 'package:anx_reader/widgets/context_menu/selection_action_policy.dart';
import 'package:flutter/material.dart';
import 'package:pointer_interceptor/pointer_interceptor.dart';

/// Installs one toolbar per reader. Subsequent DOM range revisions update the
/// workspace controller and keep the toolbar near the current selection.
Future<void> showContextMenu(
  BuildContext context,
  double left,
  double top,
  double right,
  double bottom,
  String annoContent,
  String annoCfi,
  int? annoId,
  bool footnote,
  Axis axis, {
  String? contextText,
  SelectionSnapshot? selectionSnapshot,
  bool offlineDictionaryMode = false,
  bool inlineMarkEditing = false,
  Object? markAnchor,
  double? markProgress,
  bool Function()? isCurrentRequest,
}) async {
  final player = epubPlayerKey.currentState;
  final page = readingPageKey.currentState;
  if (player == null ||
      page == null ||
      !context.mounted ||
      isCurrentRequest?.call() == false) {
    return;
  }
  final controller = page.aiWorkspaceController;
  final snapshot = selectionSnapshot ??
      SelectionSnapshot(
        sessionId: -(annoId ?? 0) - 1,
        rangeType: SelectionRangeType.custom,
        trigger: SelectionTrigger.contextMenu,
        text: annoContent,
        cfi: annoCfi,
        contextText: contextText,
        chapterIndex: -1,
        canMovePrevious: false,
        canMoveNext: false,
        supportsRangeSelection: false,
        sourceProgress: markProgress,
        visibleFromProgress: markProgress,
      );
  final bounds = Rect.fromLTRB(left, top, right, bottom);
  Rect? hitLine;
  if (markAnchor
      case {
        'left': final num left,
        'top': final num top,
        'right': final num right,
        'bottom': final num bottom,
      }) {
    final rect = Rect.fromLTRB(
        left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble());
    if (rect.isFinite && !rect.isEmpty) hitLine = rect;
  }
  if (!controller.updateSelection(snapshot,
      annotationId: annoId,
      footnote: footnote,
      bounds: bounds.isFinite && !bounds.isEmpty ? bounds : null,
      supportsMarkEditing: inlineMarkEditing,
      markAnchor: hitLine,
      dockAtTop: bottom > .72,
      nearbyMenu: !Prefs().eInkMode &&
          (snapshot.pointerType == 'mouse' ||
              (snapshot.pointerType == 'unknown' && AnxPlatform.isDesktop)))) {
    return;
  }
  player.setSelectionClearLocked(controller.selectionPanelPage != null);
  final annotationId = controller.selectionAnnotationId;
  if (annotationId != null) {
    // Frozen result editors belong to their source, never a newly selected mark.
    page.loadSelectionAnnotation(snapshot, annotationId);
  }
  if (player.contextMenuEntry?.mounted == true) return;
  final overlay = Overlay.of(context);
  final entry = OverlayEntry(
      builder: (context) => ListenableBuilder(
            listenable: controller,
            builder: (context, _) {
              if (!controller.selectionDockVisible ||
                  controller.selectionHandleDragging ||
                  controller.selection == null) {
                return const SizedBox.shrink();
              }
              final renderBox = epubPlayerKey.currentContext?.findRenderObject()
                  as RenderBox?;
              final origin =
                  renderBox?.localToGlobal(Offset.zero) ?? Offset.zero;
              final size = renderBox?.size ?? MediaQuery.sizeOf(context);
              final width = math.min(
                  controller.selectionUsesMouse ? 440.0 : 640.0,
                  size.width - 16);
              final selected = controller.selection!;
              final candidate = ReadingLookupCandidateResolver.resolve(
                  selected.text,
                  selection: selected);
              final policy = SelectionActionPolicy.forSelection(selected.text,
                  aiEnabled: EnvVar.enableAIFeature,
                  vocabularyEnabled: Prefs().bottomNavigatorShowVocabulary,
                  footnote: controller.selectionFootnote,
                  prioritizeMarkAndNote: !controller.selectionUsesMouse,
                  actionOrder: Prefs().selectionMenuActionOrder,
                  enabledActions: Prefs().enabledSelectionMenuActions,
                  candidate: candidate);
              final keyboard = MediaQuery.viewInsetsOf(context).bottom;
              final safe = MediaQuery.paddingOf(context);
              final compact = !controller.selectionUsesMouse;
              final menu = PointerInterceptor(
                child: SingleChildScrollView(
                  child: ExcerptMenu(
                    controller: controller,
                    actions: policy.primaryActions,
                    dictionary: policy.isDictionaryLookup,
                    generating: page.selectionAiGenerating,
                    compact: compact,
                    onAction: page.handleSelectionAction,
                    onMore: () =>
                        page.openSelectionPanel(SelectionPanelPage.more),
                    onClose: page.finishSelection,
                    onRange: player.changeSelectionRange,
                    onAdjust: player.adjustSelectionBoundary,
                    onExtend: player.extendSelectionPage,
                    onUndoExtension: player.undoSelectionExtension,
                    onShowEnd: player.showSelectionEnd,
                    onMarkStyle: page.changeInlineMarkStyle,
                    onMarkColor: (color) =>
                        page.changeInlineMarkStyle(null, color),
                    onDeleteMark: page.deleteSelectedMark,
                  ),
                ),
              );
              final anchor = controller.selectionBounds;
              final screen = MediaQuery.sizeOf(context);
              final topEdge = math.max(origin.dy, safe.top) + 8;
              final bottomEdge = math.min(origin.dy + size.height,
                      screen.height - math.max(safe.bottom, keyboard)) -
                  8;
              if (compact &&
                  anchor != null &&
                  bottomEdge - topEdge >= 56 &&
                  size.width > 16) {
                return Positioned.fill(
                  child: CustomSingleChildLayout(
                    delegate: SelectionPopoverLayout(
                      viewport: Rect.fromLTRB(origin.dx + 8, topEdge,
                          origin.dx + size.width - 8, bottomEdge),
                      anchor: origin.dy + anchor.top * size.height,
                      anchorBottom: origin.dy + anchor.bottom * size.height,
                      anchorCenter: origin.dx + anchor.center.dx * size.width,
                      gap: Prefs().isEInkMode ? 32 : 16,
                      avoidAnchor: controller.selectionEditsMark,
                    ),
                    child: menu,
                  ),
                );
              }
              // Keep the old dock for mouse sessions or missing selection geometry.
              final atTop = controller.selectionDockAtTop;
              final nearbyTop = controller.selectionUsesMouse
                  ? origin.dy +
                      math.min(size.height * .55, bottom * size.height + 12)
                  : origin.dy + safe.top + 8;
              return Positioned(
                left: origin.dx + (size.width - width) / 2,
                top: atTop || controller.selectionUsesMouse ? nearbyTop : null,
                bottom: !atTop && !controller.selectionUsesMouse
                    ? math.max(
                            safe.bottom,
                            MediaQuery.sizeOf(context).height -
                                origin.dy -
                                size.height) +
                        keyboard +
                        8
                    : null,
                width: width,
                child: ConstrainedBox(
                  constraints: BoxConstraints(
                      maxHeight: math.max(
                          80, size.height - keyboard - safe.vertical - 24)),
                  child: menu,
                ),
              );
            },
          ));
  player.contextMenuEntry = entry;
  overlay.insert(entry);
}

class SelectionPopoverLayout extends SingleChildLayoutDelegate {
  const SelectionPopoverLayout({
    required this.viewport,
    required this.anchor,
    required this.anchorBottom,
    required this.anchorCenter,
    this.gap = 16,
    this.avoidAnchor = false,
  });

  final Rect viewport;
  final double anchor;
  final double anchorBottom;
  final double anchorCenter;

  final double gap;
  final bool avoidAnchor;
  double get _above => anchor - gap - viewport.top;
  double get _below => viewport.bottom - anchorBottom - gap;

  @override
  BoxConstraints getConstraintsForChild(BoxConstraints constraints) {
    final width = math.min(440.0, viewport.width);
    final available = math.max(_above, _below);
    return BoxConstraints.tightFor(width: width).copyWith(
        maxHeight: math.min(viewport.height,
            avoidAnchor ? math.max(0, available) : math.max(120, available)));
  }

  @override
  Offset getPositionForChild(Size size, Size childSize) {
    final y = _above >= childSize.height ||
            (_below < childSize.height && _above >= _below)
        ? anchor - gap - childSize.height
        : anchorBottom + gap;
    return Offset(
      (anchorCenter - childSize.width / 2)
          .clamp(viewport.left, viewport.right - childSize.width),
      y.clamp(viewport.top, viewport.bottom - childSize.height),
    );
  }

  @override
  bool shouldRelayout(SelectionPopoverLayout oldDelegate) =>
      viewport != oldDelegate.viewport ||
      anchor != oldDelegate.anchor ||
      anchorBottom != oldDelegate.anchorBottom ||
      anchorCenter != oldDelegate.anchorCenter ||
      avoidAnchor != oldDelegate.avoidAnchor ||
      gap != oldDelegate.gap;
}
