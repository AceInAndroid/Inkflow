import 'package:flutter/material.dart';

class NoteTypeOption {
  final String type;
  final IconData icon;

  const NoteTypeOption({
    required this.type,
    required this.icon,
  });
}

/// Curated 5-color reading palette (WeRead-inspired soft tones).
/// Legacy hex colors already saved in SQLite continue rendering as-is.
const List<String> notesColors = [
  'F6D55C', // Warm yellow (default for highlighter)
  'F28B82', // Coral red (default for squiggly)
  '7BC96F', // Soft green
  '64B5F6', // Sky blue (default for straight underline)
  'C59CE8', // Soft purple
];

const List<NoteTypeOption> notesType = [
  NoteTypeOption(
    type: 'highlight',
    icon: Icons.brush_outlined,
  ),
  NoteTypeOption(
    type: 'underline',
    icon: Icons.format_underlined,
  ),
  NoteTypeOption(
    type: 'underline.dashed',
    icon: Icons.horizontal_rule,
  ),
  NoteTypeOption(
    type: 'underline.wavy',
    icon: Icons.waves,
  ),
];

String defaultColorForAnnotationType(String type) => switch (type) {
      'underline' => '64B5F6',
      'squiggly' => 'F28B82',
      _ => 'F6D55C',
    };
