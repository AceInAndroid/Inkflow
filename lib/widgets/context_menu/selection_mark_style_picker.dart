import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/constants/note_annotations.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/providers/ai_workspace.dart';
import 'package:flutter/material.dart';

/// Edits only the pending mark. The invoking save action owns persistence.
class SelectionMarkStylePicker extends StatelessWidget {
  const SelectionMarkStylePicker({super.key, required this.controller});

  final AiWorkspaceController controller;

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final eink = Prefs().eInkMode;
    final min = eink ? 56.0 : 48.0;
    final type = controller.selectionStyleType ??
        controller.selectionEditingAnnotation?.type ??
        Prefs().annotationType;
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
              OutlinedButton(
                key: ValueKey('mark-style-${option.type}'),
                style: OutlinedButton.styleFrom(
                  minimumSize: Size(min, min),
                  side: type == option.type
                      ? BorderSide(
                          color: eink
                              ? Colors.black
                              : Theme.of(context).colorScheme.primary,
                          width: 2)
                      : null,
                ),
                onPressed: disabled
                    ? null
                    : () {
                        controller.selectionStyleType = option.type;
                        controller.setSelectionFeedback();
                      },
                child: Row(mainAxisSize: MainAxisSize.min, children: [
                  if (type == option.type) ...[
                    const Icon(Icons.check, size: 18),
                    const SizedBox(width: 4)
                  ],
                  Text(
                      switch (option.type) {
                        'underline' => l.selectionSolidUnderline,
                        'underline.dashed' => l.selectionDashedUnderline,
                        'underline.wavy' => l.selectionWavyUnderline,
                        _ => l.selectionHighlightStyle,
                      },
                      style: TextStyle(
                        decoration: option.type.startsWith('underline')
                            ? TextDecoration.underline
                            : null,
                        decorationStyle: switch (option.type) {
                          'underline.dashed' => TextDecorationStyle.dashed,
                          'underline.wavy' => TextDecorationStyle.wavy,
                          _ => TextDecorationStyle.solid,
                        },
                        decorationThickness: 2,
                      )),
                ]),
              ),
          ]),
          if (!eink) ...[
            const SizedBox(height: 8),
            Wrap(spacing: 8, runSpacing: 8, children: [
              for (final value in notesColors)
                OutlinedButton(
                  key: ValueKey('mark-color-$value'),
                  style: OutlinedButton.styleFrom(minimumSize: Size(min, min)),
                  onPressed: disabled
                      ? null
                      : () {
                          controller.selectionStyleColor = value;
                          controller.setSelectionFeedback();
                        },
                  child: Row(mainAxisSize: MainAxisSize.min, children: [
                    Icon(color == value ? Icons.check_circle : Icons.circle,
                        color: Color(int.parse('ff$value', radix: 16)),
                        size: 20),
                    const SizedBox(width: 4),
                    Text(switch (value) {
                      '66CCFF' => l.selectionColorBlue,
                      'FF0000' => l.selectionColorRed,
                      '00FF00' => l.selectionColorGreen,
                      'EB3BFF' => l.selectionColorPurple,
                      _ => l.selectionColorYellow,
                    }),
                  ]),
                ),
            ]),
          ],
        ]);
  }
}
