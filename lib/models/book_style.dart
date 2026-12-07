import 'dart:convert';

enum ReadingLineStyle {
  none('none'),
  dotted('dotted'),
  dashed('dashed'),
  solid('solid');

  const ReadingLineStyle(this.code);
  final String code;

  static ReadingLineStyle fromCode(String? code) {
    switch (code) {
      case 'dotted':
        return ReadingLineStyle.dotted;
      case 'dashed':
        return ReadingLineStyle.dashed;
      case 'solid':
        return ReadingLineStyle.solid;
      case 'none':
      default:
        return ReadingLineStyle.none;
    }
  }
}

class BookStyle {
  static const String defaultReadingLineStyle = 'none';
  static const double defaultReadingLineOpacity = 0.35;
  static const double minReadingLineOpacity = 0.05;
  static const double maxReadingLineOpacity = 1.0;

  static const double defaultReadingLineThickness = 1.0;
  static const double minReadingLineThickness = 0.5;
  static const double maxReadingLineThickness = 3.0;

  static const double defaultReadingLineSize = 6.0;
  static const double minReadingLineSize = 2.0;
  static const double maxReadingLineSize = 16.0;

  static const double defaultReadingLineOffset = 2.0;
  static const double minReadingLineOffset = 0.0;
  static const double maxReadingLineOffset = 8.0;

  double fontSize;
  String fontFamily;
  double fontWeight;
  double lineHeight;
  double letterSpacing;
  double wordSpacing;
  double paragraphSpacing;
  double sideMargin;
  double topMargin;
  double bottomMargin;
  double indent;
  int maxColumnCount;
  double headingFontSize;
  double columnThreshold;
  String readingLineStyle;
  double readingLineOpacity;
  double readingLineThickness;
  double readingLineSize;
  double readingLineOffset;

  BookStyle({
    this.fontSize = 1.4,
    this.fontFamily = 'Arial',
    this.fontWeight = 400,
    this.lineHeight = 1.8,
    this.letterSpacing = 0.0,
    this.wordSpacing = 0.0,
    this.paragraphSpacing = 1.0,
    this.sideMargin = 6.0,
    this.topMargin = 90.0,
    this.bottomMargin = 50.0,
    this.indent = 0,
    this.maxColumnCount = 0,
    this.headingFontSize = 1.0,
    this.columnThreshold = 720.0,
    this.readingLineStyle = defaultReadingLineStyle,
    this.readingLineOpacity = defaultReadingLineOpacity,
    this.readingLineThickness = defaultReadingLineThickness,
    this.readingLineSize = defaultReadingLineSize,
    this.readingLineOffset = defaultReadingLineOffset,
  });

  ReadingLineStyle get readingLineStyleEnum =>
      ReadingLineStyle.fromCode(readingLineStyle);

  BookStyle copyWith({
    double? fontSize,
    String? fontFamily,
    double? fontWeight,
    double? lineHeight,
    double? letterSpacing,
    double? wordSpacing,
    double? paragraphSpacing,
    double? sideMargin,
    double? topMargin,
    double? bottomMargin,
    double? indent,
    int? maxColumnCount,
    double? headingFontSize,
    double? columnThreshold,
    String? readingLineStyle,
    double? readingLineOpacity,
    double? readingLineThickness,
    double? readingLineSize,
    double? readingLineOffset,
  }) {
    return BookStyle(
      fontSize: fontSize ?? this.fontSize,
      fontFamily: fontFamily ?? this.fontFamily,
      fontWeight: fontWeight ?? this.fontWeight,
      lineHeight: lineHeight ?? this.lineHeight,
      letterSpacing: letterSpacing ?? this.letterSpacing,
      wordSpacing: wordSpacing ?? this.wordSpacing,
      paragraphSpacing: paragraphSpacing ?? this.paragraphSpacing,
      sideMargin: sideMargin ?? this.sideMargin,
      topMargin: topMargin ?? this.topMargin,
      bottomMargin: bottomMargin ?? this.bottomMargin,
      indent: indent ?? this.indent,
      maxColumnCount: maxColumnCount ?? this.maxColumnCount,
      headingFontSize: headingFontSize ?? this.headingFontSize,
      columnThreshold: columnThreshold ?? this.columnThreshold,
      readingLineStyle: readingLineStyle ?? this.readingLineStyle,
      readingLineOpacity: readingLineOpacity ?? this.readingLineOpacity,
      readingLineThickness: readingLineThickness ?? this.readingLineThickness,
      readingLineSize: readingLineSize ?? this.readingLineSize,
      readingLineOffset: readingLineOffset ?? this.readingLineOffset,
    );
  }

  Map<String, Object> toMap() {
    return {
      'fontSize': fontSize,
      'fontFamily': fontFamily,
      'fontWeight': fontWeight,
      'lineHeight': lineHeight,
      'letterSpacing': letterSpacing,
      'wordSpacing': wordSpacing,
      'paragraphSpacing': paragraphSpacing,
      'sideMargin': sideMargin,
      'topMargin': topMargin,
      'bottomMargin': bottomMargin,
      'indent': indent,
      'maxColumnCount': maxColumnCount,
      'headingFontSize': headingFontSize,
      'columnThreshold': columnThreshold,
      'readingLineStyle': ReadingLineStyle.fromCode(readingLineStyle).code,
      'readingLineOpacity': readingLineOpacity.clamp(
        minReadingLineOpacity,
        maxReadingLineOpacity,
      ),
      'readingLineThickness': readingLineThickness.clamp(
        minReadingLineThickness,
        maxReadingLineThickness,
      ),
      'readingLineSize': readingLineSize.clamp(
        minReadingLineSize,
        maxReadingLineSize,
      ),
      'readingLineOffset': readingLineOffset.clamp(
        minReadingLineOffset,
        maxReadingLineOffset,
      ),
    };
  }

  String toJson() => jsonEncode(toMap());

  static double _parseClampedDouble(
    dynamic raw, {
    required double fallback,
    required double min,
    required double max,
  }) {
    if (raw == null) return fallback;
    double? parsed;
    if (raw is num) {
      parsed = raw.toDouble();
    } else if (raw is String) {
      parsed = double.tryParse(raw);
    }
    if (parsed == null || parsed.isNaN || parsed.isInfinite) {
      return fallback;
    }
    return parsed.clamp(min, max).toDouble();
  }

  factory BookStyle.fromJson(String json) {
    Map<String, dynamic> data = jsonDecode(json);
    double fontsSize = data['fontSize'] is String
        ? double.parse(data['fontSize'])
        : (data['fontSize'] as num).toDouble();
    double paragraphSpacing = data['paragraphSpacing'] is String
        ? double.parse(data['paragraphSpacing'])
        : (data['paragraphSpacing'] as num).toDouble();
    double fontWeight = data['fontWeight'] == null
        ? 400
        : data['fontWeight'] is String
            ? double.parse(data['fontWeight'])
            : (data['fontWeight'] as num).toDouble();

    if (fontsSize > 3 || fontsSize < 0.5) {
      fontsSize = 1.4;
    }
    if (paragraphSpacing > 3 || paragraphSpacing < 0) {
      paragraphSpacing = 1.5;
    }

    return BookStyle(
      fontSize: fontsSize,
      fontFamily: data['fontFamily'],
      fontWeight: fontWeight,
      lineHeight: data['lineHeight'] is String
          ? double.parse(data['lineHeight'])
          : (data['lineHeight'] as num).toDouble(),
      letterSpacing: data['letterSpacing'] is String
          ? double.parse(data['letterSpacing'])
          : (data['letterSpacing'] as num).toDouble(),
      wordSpacing: data['wordSpacing'] is String
          ? double.parse(data['wordSpacing'])
          : (data['wordSpacing'] as num).toDouble(),
      paragraphSpacing: paragraphSpacing,
      sideMargin: data['sideMargin'] is String
          ? double.parse(data['sideMargin'])
          : (data['sideMargin'] as num).toDouble(),
      topMargin: data['topMargin'] is String
          ? double.parse(data['topMargin'])
          : (data['topMargin'] as num).toDouble(),
      bottomMargin: data['bottomMargin'] is String
          ? double.parse(data['bottomMargin'])
          : (data['bottomMargin'] as num).toDouble(),
      indent: data['indent'] == null
          ? 0
          : data['indent'] is String
              ? double.parse(data['indent'])
              : (data['indent'] as num).toDouble(),
      maxColumnCount: data['maxColumnCount'] == null
          ? 0
          : data['maxColumnCount'] is String
              ? int.parse(data['maxColumnCount'])
              : (data['maxColumnCount'] as num).toInt(),
      headingFontSize: data['headingFontSize'] == null
          ? 1.5
          : data['headingFontSize'] is String
              ? double.parse(data['headingFontSize'])
              : (data['headingFontSize'] as num).toDouble(),
      columnThreshold: data['columnThreshold'] == null
          ? 720.0
          : data['columnThreshold'] is String
              ? double.parse(data['columnThreshold'])
              : (data['columnThreshold'] as num).toDouble(),
      readingLineStyle:
          ReadingLineStyle.fromCode(data['readingLineStyle']?.toString()).code,
      readingLineOpacity: _parseClampedDouble(
        data['readingLineOpacity'],
        fallback: defaultReadingLineOpacity,
        min: minReadingLineOpacity,
        max: maxReadingLineOpacity,
      ),
      readingLineThickness: _parseClampedDouble(
        data['readingLineThickness'],
        fallback: defaultReadingLineThickness,
        min: minReadingLineThickness,
        max: maxReadingLineThickness,
      ),
      readingLineSize: _parseClampedDouble(
        data['readingLineSize'],
        fallback: defaultReadingLineSize,
        min: minReadingLineSize,
        max: maxReadingLineSize,
      ),
      readingLineOffset: _parseClampedDouble(
        data['readingLineOffset'],
        fallback: defaultReadingLineOffset,
        min: minReadingLineOffset,
        max: maxReadingLineOffset,
      ),
    );
  }
}
