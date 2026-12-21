import 'dart:convert';

import 'package:anx_reader/models/book_style.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  group('BookStyle reading line serialization', () {
    test('defaults to disabled with valid visual defaults', () {
      final style = BookStyle();
      expect(style.readingLineStyle, 'none');
      expect(style.readingLineStyleEnum, ReadingLineStyle.none);
      expect(style.readingLineOpacity, BookStyle.defaultReadingLineOpacity);
      expect(style.readingLineThickness, BookStyle.defaultReadingLineThickness);
      expect(style.readingLineSize, BookStyle.defaultReadingLineSize);
      expect(style.readingLineOffset, BookStyle.defaultReadingLineOffset);
    });

    test('deserializes legacy JSON without reading line keys safely', () {
      const legacyJson = '''
      {
        "fontSize": 1.6,
        "fontFamily": "Songti",
        "fontWeight": 400,
        "lineHeight": 1.9,
        "letterSpacing": 0.5,
        "wordSpacing": 0.0,
        "paragraphSpacing": 1.2,
        "sideMargin": 8.0,
        "topMargin": 80.0,
        "bottomMargin": 50.0,
        "indent": 2.0,
        "maxColumnCount": 1,
        "headingFontSize": 1.1,
        "columnThreshold": 720.0
      }
      ''';

      final parsed = BookStyle.fromJson(legacyJson);
      expect(parsed.fontSize, 1.6);
      expect(parsed.fontFamily, 'Songti');
      expect(parsed.readingLineStyleEnum, ReadingLineStyle.none);
      expect(parsed.readingLineOpacity, BookStyle.defaultReadingLineOpacity);
      expect(parsed.readingLineThickness, BookStyle.defaultReadingLineThickness);
      expect(parsed.readingLineSize, BookStyle.defaultReadingLineSize);
      expect(parsed.readingLineOffset, BookStyle.defaultReadingLineOffset);
    });

    test('round-trips all reading line properties cleanly', () {
      final original = BookStyle(
        fontFamily: 'Custom "Serif"',
        readingLineStyle: ReadingLineStyle.dashed.code,
        readingLineOpacity: 0.65,
        readingLineThickness: 1.8,
        readingLineSize: 9.5,
        readingLineOffset: 3.5,
      );

      final encoded = original.toJson();
      final decoded = BookStyle.fromJson(encoded);

      expect(decoded.fontFamily, 'Custom "Serif"');
      expect(decoded.readingLineStyleEnum, ReadingLineStyle.dashed);
      expect(decoded.readingLineOpacity, 0.65);
      expect(decoded.readingLineThickness, 1.8);
      expect(decoded.readingLineSize, 9.5);
      expect(decoded.readingLineOffset, 3.5);
    });

    test('clamps out-of-range values and sanitizes unknown style codes', () {
      final raw = jsonEncode({
        'fontSize': 1.4,
        'fontFamily': 'Arial',
        'fontWeight': 400,
        'lineHeight': 1.8,
        'letterSpacing': 0.0,
        'wordSpacing': 0.0,
        'paragraphSpacing': 1.0,
        'sideMargin': 6.0,
        'topMargin': 90.0,
        'bottomMargin': 50.0,
        'readingLineStyle': 'wavy-unknown',
        'readingLineOpacity': 5.0,
        'readingLineThickness': 0.01,
        'readingLineSize': '99.5',
        'readingLineOffset': -3.0,
      });

      final parsed = BookStyle.fromJson(raw);
      expect(parsed.readingLineStyleEnum, ReadingLineStyle.none);
      expect(parsed.readingLineOpacity, BookStyle.maxReadingLineOpacity);
      expect(parsed.readingLineThickness, BookStyle.minReadingLineThickness);
      expect(parsed.readingLineSize, BookStyle.maxReadingLineSize);
      expect(parsed.readingLineOffset, BookStyle.minReadingLineOffset);
    });

    test('copyWith updates only targeted reading line fields', () {
      final base = BookStyle(
        readingLineStyle: ReadingLineStyle.dotted.code,
        readingLineOpacity: 0.5,
        readingLineThickness: 1.2,
        readingLineSize: 8.0,
        readingLineOffset: 2.5,
      );

      final updated = base.copyWith(
        readingLineStyle: ReadingLineStyle.solid.code,
        readingLineOffset: 4.0,
      );

      expect(updated.readingLineStyleEnum, ReadingLineStyle.solid);
      expect(updated.readingLineOpacity, 0.5);
      expect(updated.readingLineThickness, 1.2);
      expect(updated.readingLineSize, 8.0);
      expect(updated.readingLineOffset, 4.0);
    });
  });
}
