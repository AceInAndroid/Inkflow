import 'dart:math' as math;

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/book_style.dart';
import 'package:anx_reader/page/reading_page.dart';
import 'package:flutter/material.dart';

String readingLineStyleLabel(BuildContext context, ReadingLineStyle style) {
  final l = L10n.of(context);
  switch (style) {
    case ReadingLineStyle.none:
      return l.readingLineStyleOff;
    case ReadingLineStyle.dotted:
      return l.readingLineStyleDotted;
    case ReadingLineStyle.dashed:
      return l.readingLineStyleDashed;
    case ReadingLineStyle.solid:
      return l.readingLineStyleSolid;
  }
}

/// Compact row inside the reader's bottom Layout (`StyleWidget`) panel.
class ReadingLineQuickRow extends StatelessWidget {
  const ReadingLineQuickRow({
    super.key,
    required this.bookStyle,
    required this.onSelectStyle,
    required this.onOpenDetail,
    this.isEInkOverride,
  });

  final BookStyle bookStyle;
  final ValueChanged<ReadingLineStyle> onSelectStyle;
  final VoidCallback onOpenDetail;
  final bool? isEInkOverride;

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final isEInk = isEInkOverride ?? Prefs().isEInkMode;
    final cs = Theme.of(context).colorScheme;
    final current = bookStyle.readingLineStyleEnum;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      mainAxisSize: MainAxisSize.min,
      children: [
        Row(
          children: [
            Icon(
              Icons.format_underlined_rounded,
              size: 18,
              color: isEInk ? Colors.black : cs.onSurfaceVariant,
            ),
            const SizedBox(width: 6),
            Text(
              l.readingLineTitle,
              style: TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w600,
                color: isEInk ? Colors.black : cs.onSurface,
              ),
            ),
            const Spacer(),
            InkWell(
              key: const ValueKey('reading-line-customize-btn'),
              onTap: onOpenDetail,
              borderRadius: BorderRadius.circular(isEInk ? 0 : 8),
              child: Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                decoration: isEInk
                    ? BoxDecoration(
                        color: Colors.white,
                        border: Border.all(color: Colors.black, width: 1.2),
                      )
                    : BoxDecoration(
                        color: current != ReadingLineStyle.none
                            ? cs.primary.withValues(alpha: 0.12)
                            : cs.surfaceContainerHighest
                                .withValues(alpha: 0.65),
                        borderRadius: BorderRadius.circular(8),
                      ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      l.readingLineCustomize,
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.w600,
                        color: isEInk
                            ? Colors.black
                            : (current != ReadingLineStyle.none
                                ? cs.primary
                                : cs.onSurfaceVariant),
                      ),
                    ),
                    const SizedBox(width: 2),
                    Icon(
                      Icons.chevron_right_rounded,
                      size: 16,
                      color: isEInk
                          ? Colors.black
                          : (current != ReadingLineStyle.none
                              ? cs.primary
                              : cs.onSurfaceVariant),
                    ),
                  ],
                ),
              ),
            ),
          ],
        ),
        const SizedBox(height: 6),
        ReadingLineStyleSelector(
          current: current,
          isEInk: isEInk,
          compact: true,
          onSelected: onSelectStyle,
        ),
      ],
    );
  }
}

/// Full interactive bottom sub-panel opened from `StyleWidget` via `setCurrentPage`,
/// keeping the upper reading surface visible for real-time 60fps preview.
class ReadingLineSettingsPanel extends StatefulWidget {
  const ReadingLineSettingsPanel({
    super.key,
    required this.onBack,
    this.initialBookStyle,
    this.onStyleChanged,
    this.isEInkOverride,
    this.previewBackgroundColor,
    this.previewTextColor,
  });

  final VoidCallback onBack;
  final BookStyle? initialBookStyle;
  final ValueChanged<BookStyle>? onStyleChanged;
  final bool? isEInkOverride;
  final Color? previewBackgroundColor;
  final Color? previewTextColor;

  @override
  State<ReadingLineSettingsPanel> createState() =>
      _ReadingLineSettingsPanelState();
}

class _ReadingLineSettingsPanelState extends State<ReadingLineSettingsPanel> {
  late BookStyle _bookStyle;

  @override
  void initState() {
    super.initState();
    _bookStyle = (widget.initialBookStyle ?? Prefs().bookStyle).copyWith();
  }

  void _apply(BookStyle updated) {
    setState(() {
      _bookStyle = updated;
    });
    if (widget.onStyleChanged != null) {
      widget.onStyleChanged!(updated);
    } else {
      final merged = Prefs().bookStyle.copyWith(
            readingLineStyle: updated.readingLineStyle,
            readingLineOpacity: updated.readingLineOpacity,
            readingLineThickness: updated.readingLineThickness,
            readingLineSize: updated.readingLineSize,
            readingLineOffset: updated.readingLineOffset,
          );
      Prefs().saveBookStyleToPrefs(merged);
      epubPlayerKey.currentState?.updateReadingLines(merged);
    }
  }

  void _resetDefaults() {
    final currentStyle = _bookStyle.readingLineStyleEnum;
    final nextStyle = currentStyle == ReadingLineStyle.none
        ? ReadingLineStyle.dotted.code
        : currentStyle.code;
    _apply(_bookStyle.copyWith(
      readingLineStyle: nextStyle,
      readingLineOpacity: BookStyle.defaultReadingLineOpacity,
      readingLineThickness: BookStyle.defaultReadingLineThickness,
      readingLineSize: BookStyle.defaultReadingLineSize,
      readingLineOffset: BookStyle.defaultReadingLineOffset,
    ));
  }

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final isEInk = widget.isEInkOverride ?? Prefs().isEInkMode;
    final cs = Theme.of(context).colorScheme;

    return Container(
      padding: const EdgeInsets.fromLTRB(16, 6, 16, 12),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              InkWell(
                key: const ValueKey('reading-line-back-btn'),
                onTap: widget.onBack,
                borderRadius: BorderRadius.circular(isEInk ? 0 : 8),
                child: Padding(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 4, vertical: 4),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(
                        Icons.chevron_left_rounded,
                        size: 20,
                        color: isEInk ? Colors.black : cs.primary,
                      ),
                      Text(
                        l.readingLineBackToLayout,
                        style: TextStyle(
                          fontSize: 13,
                          fontWeight: FontWeight.w600,
                          color: isEInk ? Colors.black : cs.primary,
                        ),
                      ),
                    ],
                  ),
                ),
              ),
              Expanded(
                child: Text(
                  l.readingLineSettingsTitle,
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontSize: 15,
                    fontWeight: FontWeight.w700,
                    color: isEInk ? Colors.black : cs.onSurface,
                  ),
                ),
              ),
              TextButton(
                key: const ValueKey('reading-line-reset-btn'),
                onPressed: _resetDefaults,
                style: TextButton.styleFrom(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                  minimumSize: Size.zero,
                  tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  foregroundColor: isEInk ? Colors.black : cs.primary,
                ),
                child: Text(
                  l.readingLineReset,
                  style: const TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          _ReadingLineControlsBody(
            bookStyle: _bookStyle,
            isEInk: isEInk,
            compact: true,
            previewBackgroundColor: widget.previewBackgroundColor,
            previewTextColor: widget.previewTextColor,
            onChanged: _apply,
          ),
        ],
      ),
    );
  }
}

/// Embeddable section for `StyleSettings` (appears in both reader "More Settings -> Style"
/// and global "Settings -> Reading -> Style").
class ReadingLineSettingsSection extends StatefulWidget {
  const ReadingLineSettingsSection({
    super.key,
    this.initialBookStyle,
    this.onStyleChanged,
    this.isEInkOverride,
    this.previewBackgroundColor,
    this.previewTextColor,
  });

  final BookStyle? initialBookStyle;
  final ValueChanged<BookStyle>? onStyleChanged;
  final bool? isEInkOverride;
  final Color? previewBackgroundColor;
  final Color? previewTextColor;

  @override
  State<ReadingLineSettingsSection> createState() =>
      _ReadingLineSettingsSectionState();
}

class _ReadingLineSettingsSectionState
    extends State<ReadingLineSettingsSection> {
  late BookStyle _bookStyle;

  @override
  void initState() {
    super.initState();
    _bookStyle = (widget.initialBookStyle ?? Prefs().bookStyle).copyWith();
  }

  void _apply(BookStyle updated) {
    setState(() {
      _bookStyle = updated;
    });
    if (widget.onStyleChanged != null) {
      widget.onStyleChanged!(updated);
    } else {
      final merged = Prefs().bookStyle.copyWith(
            readingLineStyle: updated.readingLineStyle,
            readingLineOpacity: updated.readingLineOpacity,
            readingLineThickness: updated.readingLineThickness,
            readingLineSize: updated.readingLineSize,
            readingLineOffset: updated.readingLineOffset,
          );
      Prefs().saveBookStyleToPrefs(merged);
      epubPlayerKey.currentState?.updateReadingLines(merged);
    }
  }

  void _resetDefaults() {
    final currentStyle = _bookStyle.readingLineStyleEnum;
    final nextStyle = currentStyle == ReadingLineStyle.none
        ? ReadingLineStyle.dotted.code
        : currentStyle.code;
    _apply(_bookStyle.copyWith(
      readingLineStyle: nextStyle,
      readingLineOpacity: BookStyle.defaultReadingLineOpacity,
      readingLineThickness: BookStyle.defaultReadingLineThickness,
      readingLineSize: BookStyle.defaultReadingLineSize,
      readingLineOffset: BookStyle.defaultReadingLineOffset,
    ));
  }

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final isEInk = widget.isEInkOverride ?? Prefs().isEInkMode;
    final cs = Theme.of(context).colorScheme;

    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 6),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              Icon(
                Icons.format_underlined_rounded,
                size: 20,
                color: isEInk ? Colors.black : cs.onSurfaceVariant,
              ),
              const SizedBox(width: 10),
              Text(
                l.readingLineTitle,
                style: TextStyle(
                  fontSize: 15,
                  fontWeight: FontWeight.w600,
                  color: isEInk ? Colors.black : cs.onSurface,
                ),
              ),
              const Spacer(),
              TextButton(
                key: const ValueKey('reading-line-section-reset-btn'),
                onPressed: _resetDefaults,
                style: TextButton.styleFrom(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                  minimumSize: Size.zero,
                  tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  foregroundColor: isEInk ? Colors.black : cs.primary,
                ),
                child: Text(
                  l.readingLineReset,
                  style: const TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          _ReadingLineControlsBody(
            bookStyle: _bookStyle,
            isEInk: isEInk,
            compact: false,
            previewBackgroundColor: widget.previewBackgroundColor,
            previewTextColor: widget.previewTextColor,
            onChanged: _apply,
          ),
        ],
      ),
    );
  }
}

class _ReadingLineControlsBody extends StatelessWidget {
  const _ReadingLineControlsBody({
    required this.bookStyle,
    required this.isEInk,
    required this.compact,
    required this.onChanged,
    this.previewBackgroundColor,
    this.previewTextColor,
  });

  final BookStyle bookStyle;
  final bool isEInk;
  final bool compact;
  final ValueChanged<BookStyle> onChanged;
  final Color? previewBackgroundColor;
  final Color? previewTextColor;

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final styleEnum = bookStyle.readingLineStyleEnum;
    final enabled = styleEnum != ReadingLineStyle.none;
    final sizeApplicable = styleEnum == ReadingLineStyle.dotted ||
        styleEnum == ReadingLineStyle.dashed;

    final String sizeLabel = styleEnum == ReadingLineStyle.dotted
        ? l.readingLineDotSpacing
        : styleEnum == ReadingLineStyle.dashed
            ? l.readingLineDashSize
            : l.readingLineSize;

    final sliderTheme = isEInk
        ? SliderTheme.of(context).copyWith(
            activeTrackColor: Colors.black,
            inactiveTrackColor: Colors.black26,
            thumbColor: Colors.black,
            overlayColor: Colors.black12,
            disabledActiveTrackColor: Colors.black26,
            disabledInactiveTrackColor: Colors.black12,
            disabledThumbColor: Colors.black38,
            trackHeight: 2.5,
          )
        : SliderTheme.of(context).copyWith(
            trackHeight: 3.0,
            thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 7.5),
            overlayShape: const RoundSliderOverlayShape(overlayRadius: 15),
          );

    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        ReadingLineStyleSelector(
          current: styleEnum,
          isEInk: isEInk,
          compact: compact,
          onSelected: (next) {
            onChanged(bookStyle.copyWith(readingLineStyle: next.code));
          },
        ),
        SizedBox(height: compact ? 8 : 10),
        ReadingLinePreviewCard(
          bookStyle: bookStyle,
          isEInk: isEInk,
          compact: compact,
          backgroundColorOverride: previewBackgroundColor,
          textColorOverride: previewTextColor,
        ),
        SizedBox(height: compact ? 6 : 10),
        SliderTheme(
          data: sliderTheme,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              _ReadingLineSliderRow(
                sliderKey: const ValueKey('reading-line-opacity-slider'),
                label: l.readingLineOpacity,
                valueText: '${(bookStyle.readingLineOpacity * 100).round()}%',
                value: bookStyle.readingLineOpacity.clamp(
                  BookStyle.minReadingLineOpacity,
                  BookStyle.maxReadingLineOpacity,
                ),
                min: BookStyle.minReadingLineOpacity,
                max: BookStyle.maxReadingLineOpacity,
                divisions: 19,
                enabled: enabled,
                isEInk: isEInk,
                compact: compact,
                onChanged: (v) {
                  final snapped = (v * 20).round() / 20;
                  onChanged(bookStyle.copyWith(readingLineOpacity: snapped));
                },
              ),
              _ReadingLineSliderRow(
                sliderKey: const ValueKey('reading-line-thickness-slider'),
                label: l.readingLineThickness,
                valueText: '${bookStyle.readingLineThickness.toStringAsFixed(1)} px',
                value: bookStyle.readingLineThickness.clamp(
                  BookStyle.minReadingLineThickness,
                  BookStyle.maxReadingLineThickness,
                ),
                min: BookStyle.minReadingLineThickness,
                max: BookStyle.maxReadingLineThickness,
                divisions: 25,
                enabled: enabled,
                isEInk: isEInk,
                compact: compact,
                onChanged: (v) {
                  final snapped = (v * 10).round() / 10;
                  onChanged(bookStyle.copyWith(readingLineThickness: snapped));
                },
              ),
              _ReadingLineSliderRow(
                sliderKey: const ValueKey('reading-line-size-slider'),
                label: sizeLabel,
                valueText: styleEnum == ReadingLineStyle.solid
                    ? l.readingLineSizeSolidHint
                    : '${bookStyle.readingLineSize.toStringAsFixed(1)} px',
                value: bookStyle.readingLineSize.clamp(
                  BookStyle.minReadingLineSize,
                  BookStyle.maxReadingLineSize,
                ),
                min: BookStyle.minReadingLineSize,
                max: BookStyle.maxReadingLineSize,
                divisions: 28,
                enabled: sizeApplicable,
                isEInk: isEInk,
                compact: compact,
                onChanged: (v) {
                  final snapped = (v * 2).round() / 2;
                  onChanged(bookStyle.copyWith(readingLineSize: snapped));
                },
              ),
              _ReadingLineSliderRow(
                sliderKey: const ValueKey('reading-line-offset-slider'),
                label: l.readingLineOffset,
                valueText: '${bookStyle.readingLineOffset.toStringAsFixed(1)} px',
                value: bookStyle.readingLineOffset.clamp(
                  BookStyle.minReadingLineOffset,
                  BookStyle.maxReadingLineOffset,
                ),
                min: BookStyle.minReadingLineOffset,
                max: BookStyle.maxReadingLineOffset,
                divisions: 16,
                enabled: enabled,
                isEInk: isEInk,
                compact: compact,
                onChanged: (v) {
                  final snapped = (v * 2).round() / 2;
                  onChanged(bookStyle.copyWith(readingLineOffset: snapped));
                },
              ),
            ],
          ),
        ),
      ],
    );
  }
}

class ReadingLineStyleSelector extends StatelessWidget {
  const ReadingLineStyleSelector({
    super.key,
    required this.current,
    required this.isEInk,
    required this.onSelected,
    this.compact = false,
  });

  final ReadingLineStyle current;
  final bool isEInk;
  final ValueChanged<ReadingLineStyle> onSelected;
  final bool compact;

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return Row(
      children: [
        for (final style in ReadingLineStyle.values) ...[
          Expanded(
            child: _StyleOptionPill(
              key: ValueKey('reading-line-style-${style.code}'),
              style: style,
              label: readingLineStyleLabel(context, style),
              selected: current == style,
              isEInk: isEInk,
              compact: compact,
              colorScheme: cs,
              onTap: () => onSelected(style),
            ),
          ),
          if (style != ReadingLineStyle.values.last) const SizedBox(width: 6),
        ],
      ],
    );
  }
}

class _StyleOptionPill extends StatelessWidget {
  const _StyleOptionPill({
    super.key,
    required this.style,
    required this.label,
    required this.selected,
    required this.isEInk,
    required this.compact,
    required this.colorScheme,
    required this.onTap,
  });

  final ReadingLineStyle style;
  final String label;
  final bool selected;
  final bool isEInk;
  final bool compact;
  final ColorScheme colorScheme;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final Color bgColor;
    final Color fgColor;
    final Border? border;
    final BorderRadius radius;

    if (isEInk) {
      bgColor = selected ? Colors.black : Colors.white;
      fgColor = selected ? Colors.white : Colors.black;
      border = Border.all(color: Colors.black, width: 1.2);
      radius = BorderRadius.zero;
    } else {
      bgColor = selected
          ? colorScheme.primaryContainer
          : colorScheme.surfaceContainerHighest.withValues(alpha: 0.45);
      fgColor = selected
          ? colorScheme.onPrimaryContainer
          : colorScheme.onSurfaceVariant;
      border = Border.all(
        color: selected
            ? colorScheme.primary.withValues(alpha: 0.55)
            : colorScheme.outlineVariant.withValues(alpha: 0.45),
        width: selected ? 1.2 : 0.8,
      );
      radius = BorderRadius.circular(10);
    }

    return Material(
      color: bgColor,
      borderRadius: radius,
      child: InkWell(
        onTap: onTap,
        borderRadius: radius,
        child: Container(
          padding: EdgeInsets.symmetric(
            horizontal: 4,
            vertical: compact ? 6 : 8,
          ),
          decoration: BoxDecoration(
            border: border,
            borderRadius: radius,
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              SizedBox(
                width: 28,
                height: 8,
                child: CustomPaint(
                  painter: _ReadingLineSwatchPainter(
                    style: style,
                    color: fgColor,
                    isEInk: isEInk,
                  ),
                ),
              ),
              const SizedBox(height: 3),
              Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  fontSize: compact ? 11.5 : 12,
                  fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                  color: fgColor,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _ReadingLineSwatchPainter extends CustomPainter {
  const _ReadingLineSwatchPainter({
    required this.style,
    required this.color,
    required this.isEInk,
  });

  final ReadingLineStyle style;
  final Color color;
  final bool isEInk;

  @override
  void paint(Canvas canvas, Size size) {
    final cy = size.height / 2;
    if (style == ReadingLineStyle.none) {
      final paint = Paint()
        ..color = color.withValues(alpha: isEInk ? 1.0 : 0.65)
        ..strokeWidth = 1.4
        ..strokeCap = isEInk ? StrokeCap.butt : StrokeCap.round;
      canvas.drawLine(
        Offset(size.width * 0.25, size.height * 0.85),
        Offset(size.width * 0.75, size.height * 0.15),
        paint,
      );
      return;
    }

    _drawStyledGuideSegment(
      canvas: canvas,
      startX: 1,
      endX: size.width - 1,
      y: cy,
      style: style,
      color: color,
      opacity: 1.0,
      thickness: 1.6,
      patternSize: style == ReadingLineStyle.dotted ? 4.2 : 5.5,
      isEInk: isEInk,
    );
  }

  @override
  bool shouldRepaint(covariant _ReadingLineSwatchPainter oldDelegate) {
    return oldDelegate.style != style ||
        oldDelegate.color != color ||
        oldDelegate.isEInk != isEInk;
  }
}

class ReadingLinePreviewCard extends StatelessWidget {
  const ReadingLinePreviewCard({
    super.key,
    required this.bookStyle,
    required this.isEInk,
    this.compact = false,
    this.backgroundColorOverride,
    this.textColorOverride,
  });

  final BookStyle bookStyle;
  final bool isEInk;
  final bool compact;
  final Color? backgroundColorOverride;
  final Color? textColorOverride;

  Color _parseThemeColor(String hex, Color fallback) {
    try {
      final cleaned = hex.replaceFirst('#', '');
      final normalized = cleaned.length == 6 ? 'ff$cleaned' : cleaned;
      return Color(int.parse(normalized, radix: 16));
    } catch (_) {
      return fallback;
    }
  }

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final cs = Theme.of(context).colorScheme;

    final Color bg;
    final Color fg;
    if (isEInk) {
      bg = Colors.white;
      fg = Colors.black;
    } else if (backgroundColorOverride != null && textColorOverride != null) {
      bg = backgroundColorOverride!;
      fg = textColorOverride!;
    } else {
      final theme = Prefs().effectiveReadTheme;
      bg = backgroundColorOverride ??
          _parseThemeColor(theme.backgroundColor, cs.surfaceContainerLow);
      fg = textColorOverride ?? _parseThemeColor(theme.textColor, cs.onSurface);
    }

    final borderRadius = isEInk ? BorderRadius.zero : BorderRadius.circular(10);
    final borderColor = isEInk
        ? Colors.black
        : cs.outlineVariant.withValues(alpha: 0.55);

    final fontSize = compact ? 13.0 : 14.0;
    final lineTextStyle = TextStyle(
      fontSize: fontSize,
      height: 1.9,
      color: fg,
    );

    return Container(
      key: const ValueKey('reading-line-preview-card'),
      width: double.infinity,
      padding: EdgeInsets.symmetric(
        horizontal: 12,
        vertical: compact ? 8 : 10,
      ),
      decoration: BoxDecoration(
        color: bg,
        borderRadius: borderRadius,
        border: Border.all(
          color: borderColor,
          width: isEInk ? 1.2 : 0.9,
        ),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          _UnderlinedPreviewLine(
            text: l.readingLinePreviewSample1,
            textStyle: lineTextStyle,
            bookStyle: bookStyle,
            lineColor: fg,
            isEInk: isEInk,
          ),
          const SizedBox(height: 2),
          _UnderlinedPreviewLine(
            text: l.readingLinePreviewSample2,
            textStyle: lineTextStyle,
            bookStyle: bookStyle,
            lineColor: fg,
            isEInk: isEInk,
            widthFactor: 0.78,
          ),
        ],
      ),
    );
  }
}

class _UnderlinedPreviewLine extends StatelessWidget {
  const _UnderlinedPreviewLine({
    required this.text,
    required this.textStyle,
    required this.bookStyle,
    required this.lineColor,
    required this.isEInk,
    this.widthFactor = 1.0,
  });

  final String text;
  final TextStyle textStyle;
  final BookStyle bookStyle;
  final Color lineColor;
  final bool isEInk;
  final double widthFactor;

  @override
  Widget build(BuildContext context) {
    return FractionallySizedBox(
      widthFactor: widthFactor,
      alignment: Alignment.centerLeft,
      child: CustomPaint(
        foregroundPainter: _ReadingLineSamplePainter(
          bookStyle: bookStyle,
          lineColor: lineColor,
          isEInk: isEInk,
        ),
        child: Padding(
          padding: EdgeInsets.only(bottom: bookStyle.readingLineOffset.clamp(0, 8)),
          child: Text(
            text,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: textStyle,
          ),
        ),
      ),
    );
  }
}

class _ReadingLineSamplePainter extends CustomPainter {
  const _ReadingLineSamplePainter({
    required this.bookStyle,
    required this.lineColor,
    required this.isEInk,
  });

  final BookStyle bookStyle;
  final Color lineColor;
  final bool isEInk;

  @override
  void paint(Canvas canvas, Size size) {
    final style = bookStyle.readingLineStyleEnum;
    if (style == ReadingLineStyle.none || size.width <= 1) return;

    final y = size.height - 2.0;
    _drawStyledGuideSegment(
      canvas: canvas,
      startX: 0,
      endX: size.width,
      y: y,
      style: style,
      color: isEInk ? Colors.black : lineColor,
      opacity: bookStyle.readingLineOpacity,
      thickness: bookStyle.readingLineThickness,
      patternSize: bookStyle.readingLineSize,
      isEInk: isEInk,
    );
  }

  @override
  bool shouldRepaint(covariant _ReadingLineSamplePainter oldDelegate) {
    return oldDelegate.bookStyle.readingLineStyle !=
            bookStyle.readingLineStyle ||
        oldDelegate.bookStyle.readingLineOpacity !=
            bookStyle.readingLineOpacity ||
        oldDelegate.bookStyle.readingLineThickness !=
            bookStyle.readingLineThickness ||
        oldDelegate.bookStyle.readingLineSize != bookStyle.readingLineSize ||
        oldDelegate.bookStyle.readingLineOffset !=
            bookStyle.readingLineOffset ||
        oldDelegate.lineColor != lineColor ||
        oldDelegate.isEInk != isEInk;
  }
}

void _drawStyledGuideSegment({
  required Canvas canvas,
  required double startX,
  required double endX,
  required double y,
  required ReadingLineStyle style,
  required Color color,
  required double opacity,
  required double thickness,
  required double patternSize,
  required bool isEInk,
}) {
  if (style == ReadingLineStyle.none || endX <= startX) return;
  final effectiveColor =
      color.withValues(alpha: opacity.clamp(0.05, 1.0).toDouble());

  if (style == ReadingLineStyle.solid) {
    final paint = Paint()
      ..color = effectiveColor
      ..strokeWidth = thickness
      ..strokeCap = StrokeCap.butt;
    canvas.drawLine(Offset(startX, y), Offset(endX, y), paint);
    return;
  }

  if (style == ReadingLineStyle.dotted) {
    final pitch = math.max(thickness + 1.8, patternSize);
    final radius = thickness / 2;
    final paint = Paint()
      ..color = effectiveColor
      ..style = PaintingStyle.fill;
    for (double x = startX + radius; x <= endX - radius; x += pitch) {
      canvas.drawCircle(Offset(x, y), radius, paint);
    }
    return;
  }

  // dashed
  final dash = patternSize;
  final gap = math.max(2.5, patternSize * 0.65);
  final paint = Paint()
    ..color = effectiveColor
    ..strokeWidth = thickness
    ..strokeCap = isEInk ? StrokeCap.butt : StrokeCap.round;
  double x = startX;
  while (x < endX) {
    final next = math.min(x + dash, endX);
    canvas.drawLine(Offset(x, y), Offset(next, y), paint);
    x += dash + gap;
  }
}

class _ReadingLineSliderRow extends StatelessWidget {
  const _ReadingLineSliderRow({
    required this.sliderKey,
    required this.label,
    required this.valueText,
    required this.value,
    required this.min,
    required this.max,
    required this.divisions,
    required this.enabled,
    required this.isEInk,
    required this.compact,
    required this.onChanged,
  });

  final Key sliderKey;
  final String label;
  final String valueText;
  final double value;
  final double min;
  final double max;
  final int divisions;
  final bool enabled;
  final bool isEInk;
  final bool compact;
  final ValueChanged<double> onChanged;

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final labelColor = isEInk
        ? (enabled ? Colors.black : Colors.black45)
        : (enabled
            ? cs.onSurface
            : cs.onSurface.withValues(alpha: 0.42));
    final valueColor = isEInk
        ? (enabled ? Colors.black : Colors.black45)
        : (enabled
            ? cs.onSurfaceVariant
            : cs.onSurfaceVariant.withValues(alpha: 0.42));

    return SizedBox(
      height: compact ? 34 : 38,
      child: Row(
        children: [
          SizedBox(
            width: 64,
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontSize: 12.5,
                fontWeight: FontWeight.w500,
                color: labelColor,
              ),
            ),
          ),
          Expanded(
            child: Slider(
              key: sliderKey,
              value: value.clamp(min, max).toDouble(),
              min: min,
              max: max,
              divisions: divisions,
              onChanged: enabled ? onChanged : null,
            ),
          ),
          ConstrainedBox(
            constraints: const BoxConstraints(minWidth: 52, maxWidth: 96),
            child: Text(
              valueText,
              textAlign: TextAlign.right,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontSize: 11.5,
                fontFeatures: const [FontFeature.tabularFigures()],
                color: valueColor,
              ),
            ),
          ),
        ],
      ),
    );
  }
}
