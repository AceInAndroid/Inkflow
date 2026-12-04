import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:pointer_interceptor/pointer_interceptor.dart';

/// Keeps the reader and companion mounted in the same slots at every width.
/// Changing presentation changes constraints, never the reading WebView.
class ReadingWorkspaceHost extends StatelessWidget {
  const ReadingWorkspaceHost({
    super.key,
    required this.reader,
    required this.panel,
    required this.visible,
    required this.expanded,
    this.atBottom = false,
    this.eInkMode = false,
    this.panelWidth = 0,
    this.panelHeight = 280,
    this.onResize,
    this.onDismissBackdrop,
  });

  final Widget reader;
  final Widget panel;
  final bool visible;
  final bool expanded;
  final bool atBottom;
  final bool eInkMode;
  final double panelWidth;
  final double panelHeight;
  final ValueChanged<double>? onResize;
  final VoidCallback? onDismissBackdrop;

  static bool usesSplit(double width) => width >= 840;

  static double effectiveWidth(double width, double preferred) =>
      (preferred > 0 ? preferred : width * .4)
          .clamp(360.0, math.min(520.0, width - 400));

  @override
  Widget build(BuildContext context) => LayoutBuilder(
        builder: (context, constraints) {
          final wide = usesSplit(constraints.maxWidth);
          final keyboard = MediaQuery.viewInsetsOf(context).bottom;
          final availableHeight =
              math.max(0.0, constraints.maxHeight - keyboard);
          final width = wide && !atBottom
              ? effectiveWidth(constraints.maxWidth, panelWidth)
              : constraints.maxWidth;
          final height = wide
              ? atBottom
                  ? math.min(
                      availableHeight,
                      panelHeight
                          .clamp(200.0, math.max(200.0, availableHeight - 320))
                          .toDouble())
                  : availableHeight
              : availableHeight * (expanded || keyboard > 0 ? 1 : .56);
          return Stack(
            children: [
              Positioned.fill(
                right: visible && wide && !atBottom ? width : 0,
                bottom: visible && wide && atBottom ? height + keyboard : 0,
                child: reader,
              ),
              if (visible && !wide && !expanded && keyboard <= 0)
                Positioned(
                  top: 0,
                  left: 0,
                  right: 0,
                  bottom: height + keyboard,
                  child: PointerInterceptor(
                    child: GestureDetector(
                      key: const ValueKey('reading-workspace-mobile-backdrop'),
                      behavior: HitTestBehavior.opaque,
                      onTap: onDismissBackdrop,
                      onHorizontalDragStart: (_) {},
                      onHorizontalDragUpdate: (_) {},
                      onHorizontalDragEnd: (_) {},
                      onVerticalDragStart: (_) {},
                      onVerticalDragUpdate: (_) {},
                      onVerticalDragEnd: (_) {},
                      onLongPressStart: (_) {},
                      child: ColoredBox(
                        color: eInkMode
                            ? Colors.transparent
                            : Colors.black.withAlpha(28),
                      ),
                    ),
                  ),
                ),
              Positioned(
                right: 0,
                bottom: keyboard,
                width: width,
                height: height,
                child: Offstage(
                  offstage: !visible,
                  child: TickerMode(
                    enabled: visible,
                    child: Material(
                      color: eInkMode
                          ? Colors.white
                          : Theme.of(context).colorScheme.surface,
                      surfaceTintColor: eInkMode ? Colors.transparent : null,
                      elevation: (wide || eInkMode) ? 0 : 8,
                      child: DecoratedBox(
                        decoration: eInkMode
                            ? BoxDecoration(
                                border: Border(
                                  left: wide && !atBottom
                                      ? const BorderSide(
                                          color: Colors.black,
                                          width: 1.5,
                                        )
                                      : BorderSide.none,
                                  top: !wide || atBottom
                                      ? const BorderSide(
                                          color: Colors.black,
                                          width: 1.5,
                                        )
                                      : BorderSide.none,
                                ),
                              )
                            : const BoxDecoration(),
                        child: SafeArea(
                          top: !wide && (expanded || keyboard > 0),
                          child: Padding(
                            padding: EdgeInsets.only(
                              left: wide && !atBottom ? 1 : 0,
                              top: !wide || atBottom ? 1 : 0,
                            ),
                            child: panel,
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
              ),
              if (visible && wide)
                Positioned(
                  right: atBottom ? 0 : width - 4,
                  bottom: atBottom ? height + keyboard - 4 : keyboard,
                  width: atBottom ? constraints.maxWidth : 8,
                  height: atBottom ? 8 : height,
                  child: MouseRegion(
                    cursor: atBottom
                        ? SystemMouseCursors.resizeRow
                        : SystemMouseCursors.resizeColumn,
                    child: GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onPanUpdate: onResize == null
                          ? null
                          : (details) => onResize!(
                              atBottom ? -details.delta.dy : -details.delta.dx),
                      child: Center(
                        child: atBottom
                            ? Divider(
                                height: eInkMode ? 1.5 : 1,
                                thickness: eInkMode ? 1.5 : 1,
                                color: eInkMode ? Colors.black : null,
                              )
                            : VerticalDivider(
                                width: eInkMode ? 1.5 : 1,
                                thickness: eInkMode ? 1.5 : 1,
                                color: eInkMode ? Colors.black : null,
                              ),
                      ),
                    ),
                  ),
                ),
            ],
          );
        },
      );
}
