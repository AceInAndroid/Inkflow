import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/constants/note_annotations.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/providers/ai_workspace.dart';
import 'package:flutter/material.dart';

/// Picks a draft style, or delegates a committed edit to the owning reader.
class SelectionMarkStylePicker extends StatelessWidget {
  const SelectionMarkStylePicker(
      {super.key,
      required this.controller,
      this.compact = false,
      this.onType,
      this.onColor});

  final AiWorkspaceController controller;
  final bool compact;
  final ValueChanged<String>? onType;
  final ValueChanged<String>? onColor;

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final eink = Prefs().eInkMode;
    final min = eink ? 56.0 : 48.0;
    final scheme = Theme.of(context).colorScheme;
    final actualType = controller.selectionMarkType;
    final type = switch (actualType) {
      'squiggly' => 'underline.wavy',
      _
          when actualType.startsWith('underline.') &&
              !notesType.any((option) => option.type == actualType) =>
        'underline',
      _ => actualType,
    };
    final color = controller.selectionStyleColor ??
        controller.selectionEditingAnnotation?.color ??
        Prefs().annotationColor;
    final disabled = controller.selectionBusy;
    return Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Wrap(spacing: 8, runSpacing: 8, children: [
            for (final option in notesType)
              Semantics(
                  selected: option.type == type,
                  child: OutlinedButton(
                    key: ValueKey('mark-style-${option.type}'),
                    style: OutlinedButton.styleFrom(
                      minimumSize: Size(min, min),
                      padding: const EdgeInsets.symmetric(
                          horizontal: 8, vertical: 6),
                      foregroundColor: eink ? Colors.black : scheme.onSurface,
                      side: BorderSide(
                          color: option.type == type
                              ? (eink ? Colors.black : scheme.primary)
                              : scheme.outline,
                          width: option.type == type ? 2 : 1),
                    ),
                    onPressed: disabled
                        ? null
                        : () {
                            if (onType != null) {
                              if (type != option.type) onType!(option.type);
                              return;
                            }
                            controller.selectionStyleType = option.type;
                            controller.setSelectionFeedback();
                          },
                    child: Column(mainAxisSize: MainAxisSize.min, children: [
                      CustomPaint(
                        size: const Size(34, 12),
                        painter: _MarkSample(option.type,
                            eink ? Colors.black : scheme.onSurface),
                      ),
                      const SizedBox(height: 4),
                      Text(
                          switch (option.type) {
                            'underline' => l.selectionSolidUnderline,
                            'underline.dashed' => l.selectionDashedUnderline,
                            'underline.wavy' => l.selectionWavyUnderline,
                            _ => l.selectionHighlightStyle,
                          },
                          textAlign: TextAlign.center),
                    ]),
                  )),
          ]),
          if (!eink) ...[
            const SizedBox(height: 8),
            Wrap(spacing: 8, runSpacing: 8, children: [
              for (final value in notesColors)
                Tooltip(
                    message: switch (value) {
                      '66CCFF' => l.selectionColorBlue,
                      'FF0000' => l.selectionColorRed,
                      '00FF00' => l.selectionColorGreen,
                      'EB3BFF' => l.selectionColorPurple,
                      _ => l.selectionColorYellow,
                    },
                    child: OutlinedButton(
                      key: ValueKey('mark-color-$value'),
                      style:
                          OutlinedButton.styleFrom(minimumSize: Size(min, min)),
                      onPressed: disabled ||
                              (onColor != null && color.toUpperCase() == value)
                          ? null
                          : () {
                              if (onColor != null) return onColor!(value);
                              controller.selectionStyleColor = value;
                              controller.setSelectionFeedback();
                            },
                      child: Row(mainAxisSize: MainAxisSize.min, children: [
                        Icon(
                            color.toUpperCase() == value
                                ? Icons.check_circle
                                : Icons.circle,
                            color: Color(int.parse('ff$value', radix: 16)),
                            size: 20),
                        if (!compact) const SizedBox(width: 4),
                        if (!compact)
                          Text(switch (value) {
                            '66CCFF' => l.selectionColorBlue,
                            'FF0000' => l.selectionColorRed,
                            '00FF00' => l.selectionColorGreen,
                            'EB3BFF' => l.selectionColorPurple,
                            _ => l.selectionColorYellow,
                          }),
                      ]),
                    )),
            ]),
          ],
        ]);
  }
}

class _MarkSample extends CustomPainter {
  const _MarkSample(this.type, this.color);

  final String type;
  final Color color;

  @override
  void paint(Canvas canvas, Size size) {
    final paint = Paint()..color = color;
    final y = size.height / 2;
    switch (type) {
      case 'highlight':
        canvas.drawRect(
            Offset.zero & size, paint..color = color.withValues(alpha: .25));
        paint.color = color;
        paint.strokeWidth = 2;
        canvas.drawLine(Offset(4, y), Offset(size.width - 4, y), paint);
      case 'underline.dashed':
        paint.strokeWidth = 2.5;
        for (var i = 0; i < 4; i++) {
          canvas.drawLine(Offset(i * 9, y), Offset(i * 9 + 7, y), paint);
        }
      case 'underline.wavy':
        final path = Path()..moveTo(0, y);
        final step = size.width / 6;
        for (var i = 0; i < 6; i++) {
          path.quadraticBezierTo(
              (i + .5) * step, y + (i.isEven ? -5 : 5), (i + 1) * step, y);
        }
        canvas.drawPath(
            path,
            paint
              ..style = PaintingStyle.stroke
              ..strokeWidth = 2.5);
      default:
        canvas.drawLine(
            Offset(0, y), Offset(size.width, y), paint..strokeWidth = 2.5);
    }
  }

  @override
  bool shouldRepaint(_MarkSample oldDelegate) =>
      type != oldDelegate.type || color != oldDelegate.color;
}
