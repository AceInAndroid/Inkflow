import 'dart:io';
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:image/image.dart' as image;

class WallpaperRenderer {
  static final Map<String, Future<String>> _fonts = {};

  static Future<ui.Image> loadPhoto(String path) async {
    final buffer =
        await ui.ImmutableBuffer.fromUint8List(await File(path).readAsBytes());
    ui.ImageDescriptor? descriptor;
    ui.Codec? codec;
    try {
      descriptor = await ui.ImageDescriptor.encoded(buffer);
      final ratio =
          math.min(1.0, 1920 / math.max(descriptor.width, descriptor.height));
      codec = await descriptor.instantiateCodec(
        targetWidth: math.max(1, (descriptor.width * ratio).round()),
        targetHeight: math.max(1, (descriptor.height * ratio).round()),
      );
      return (await codec.getNextFrame()).image;
    } finally {
      codec?.dispose();
      descriptor?.dispose();
      buffer.dispose();
    }
  }

  static Future<String?> loadFont(String? path) async {
    if (path == null) return null;
    return _fonts.putIfAbsent(path, () async {
      final bytes = await File(path).readAsBytes();
      final family = 'WallpaperFont_${path.hashCode.toUnsigned(32)}';
      await (FontLoader(family)
            ..addFont(Future.value(ByteData.sublistView(bytes))))
          .load();
      return family;
    });
  }

  static Future<Uint8List> render(WallpaperDocument document) async {
    final font = await loadFont(document.fontPath);
    ui.Image? photo;
    if (document.imagePath != null) {
      photo = await loadPhoto(document.imagePath!);
    }
    final recorder = ui.PictureRecorder();
    final canvas = Canvas(recorder);
    final size = Size(document.width.toDouble(), document.height.toDouble());
    WallpaperPainter(document, photo: photo, customFont: font)
        .paint(canvas, size);
    final picture = recorder.endRecording();
    try {
      final raster = await picture.toImage(document.width, document.height);
      try {
        final data = await raster.toByteData(format: ui.ImageByteFormat.png);
        if (data == null) throw StateError('无法生成图片');
        return await compute(_finishImage, {
          'png': data.buffer.asUint8List(),
          'contrast': document.contrast,
          'dither': document.dither,
        });
      } finally {
        raster.dispose();
      }
    } finally {
      picture.dispose();
      photo?.dispose();
    }
  }
}

/// Converts all content to grayscale. Ordered dithering keeps memory bounded.
Uint8List _finishImage(Map<String, Object> args) =>
    processWallpaperPng(args['png'] as Uint8List,
        contrast: args['contrast'] as double, dither: args['dither'] as bool);

@visibleForTesting
Uint8List processWallpaperPng(Uint8List png,
    {double contrast = 1, bool dither = false}) {
  final raster = image.decodePng(png);
  if (raster == null) throw const FormatException('无效的 PNG 图片');
  const matrix = [0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5];
  for (final pixel in raster) {
    final luminance = (pixel.r * .299 + pixel.g * .587 + pixel.b * .114);
    final gray = ((luminance - 127.5) * contrast + 127.5).clamp(0, 255).round();
    final value = dither
        ? (gray > (matrix[(pixel.y % 4) * 4 + pixel.x % 4] + .5) * 16 ? 255 : 0)
        : gray;
    pixel.setRgba(value, value, value, 255);
  }
  return Uint8List.fromList(image.encodePng(raster));
}

class WallpaperPainter extends CustomPainter {
  WallpaperPainter(this.document, {this.photo, this.customFont});
  final WallpaperDocument document;
  final ui.Image? photo;
  final String? customFont;
  final Paint _ink = Paint()..color = Colors.black;

  @override
  void paint(Canvas canvas, Size size) {
    canvas.drawColor(Colors.white, BlendMode.src);
    final frame = Offset.zero & size;
    if (document.template == WallpaperTemplate.photo) _photo(canvas, frame);
    if (document.border) {
      canvas.drawRect(
          frame.deflate(48),
          Paint()
            ..color = Colors.black
            ..style = PaintingStyle.stroke
            ..strokeWidth = 4);
    }
    switch (document.template) {
      case WallpaperTemplate.badge:
        _badge(canvas, size);
      case WallpaperTemplate.calligraphy:
        _calligraphy(canvas, size);
      case WallpaperTemplate.poster:
        _poster(canvas, size);
      case WallpaperTemplate.photo:
        break;
    }
  }

  void _text(
    Canvas canvas,
    String value,
    Rect box,
    double fontSize, {
    String? family,
    TextAlign align = TextAlign.center,
    FontWeight weight = FontWeight.normal,
    double letterSpacing = 0,
  }) {
    if (value.isEmpty) return;
    TextPainter layout(double size) => TextPainter(
          text: TextSpan(
              text: value,
              style: TextStyle(
                color: Colors.black,
                fontFamily: family ?? customFont ?? 'SourceHanSerif',
                fontFamilyFallback: const ['SourceHanSerif'],
                fontSize: size,
                fontWeight: weight,
                height: 1.35,
                letterSpacing: letterSpacing,
              )),
          textDirection: TextDirection.ltr,
          textAlign: align,
        )..layout(minWidth: box.width, maxWidth: box.width);
    var painter = layout(fontSize);
    while (painter.height > box.height && fontSize > 12) {
      painter.dispose();
      fontSize *= .9;
      painter = layout(fontSize);
    }
    canvas.save();
    canvas.clipRect(box);
    painter.paint(
        canvas, Offset(box.left, box.top + (box.height - painter.height) / 2));
    canvas.restore();
    painter.dispose();
  }

  void _photo(Canvas canvas, Rect rect) {
    if (photo == null) return;
    final imageSize = Size(photo!.width.toDouble(), photo!.height.toDouble());
    final fitted = applyBoxFit(BoxFit.cover, imageSize, rect.size);
    final cropWidth = fitted.source.width / document.imageScale;
    final cropHeight = fitted.source.height / document.imageScale;
    final x = (imageSize.width - cropWidth) * (document.imageOffsetX + 1) / 2;
    final y = (imageSize.height - cropHeight) * (document.imageOffsetY + 1) / 2;
    canvas.drawImageRect(
        photo!, Rect.fromLTWH(x, y, cropWidth, cropHeight), rect, Paint());
  }

  void _badge(Canvas canvas, Size size) {
    final w = size.width, h = size.height;
    _text(canvas, document.company,
        Rect.fromLTWH(100, h * .06, w - 200, h * .12), 74);
    final photoRect = Rect.fromCenter(
        center: Offset(w / 2, h * .38), width: w * .33, height: h * .3);
    if (photo != null) {
      _photo(canvas, photoRect);
    } else {
      canvas.drawRect(photoRect, Paint()..color = const Color(0xffeeeeee));
      _text(canvas, '照片', photoRect, 48);
    }
    _text(canvas, document.name, Rect.fromLTWH(100, h * .57, w - 200, h * .13),
        128,
        weight: FontWeight.bold);
    _text(canvas, document.role, Rect.fromLTWH(100, h * .71, w - 200, h * .09),
        66);
    canvas.drawLine(
        Offset(150, h * .83), Offset(w - 150, h * .83), _ink..strokeWidth = 3);
    _text(canvas, document.footer,
        Rect.fromLTWH(120, h * .85, w - 240, h * .09), 40);
  }

  void _calligraphy(Canvas canvas, Size size) {
    final body = Rect.fromLTWH(120, 140, size.width - 240, size.height - 420);
    final family = customFont ?? 'MaShanZheng';
    if (!document.vertical) {
      _text(canvas, document.title, body, document.fontSize,
          family: family, letterSpacing: document.spacing);
    } else {
      final glyphs = document.title.characters.toList();
      var fontSize = document.fontSize;
      List<List<String>> columns(double cell) {
        final maxRows = math.max(1, (body.height / cell).floor());
        final result = <List<String>>[[]];
        for (final glyph in glyphs) {
          if (glyph == '\n' || result.last.length >= maxRows) result.add([]);
          if (glyph != '\n') result.last.add(glyph);
        }
        return result;
      }

      var cell = fontSize + document.spacing;
      var groups = columns(cell);
      while (groups.length * cell > body.width && fontSize > 24) {
        fontSize *= .9;
        cell = fontSize + document.spacing;
        groups = columns(cell);
      }
      if (groups.length * cell > body.width) {
        final scale = body.width / (groups.length * cell);
        cell *= scale;
        fontSize *= scale;
      }
      final right = body.center.dx + groups.length * cell / 2;
      for (var column = 0; column < groups.length; column++) {
        final top = body.center.dy - groups[column].length * cell / 2;
        for (var row = 0; row < groups[column].length; row++) {
          _text(
              canvas,
              groups[column][row],
              Rect.fromLTWH(
                right - (column + 1) * cell,
                top + row * cell,
                cell,
                cell,
              ),
              fontSize,
              family: family);
        }
      }
    }
    _text(canvas, document.signature,
        Rect.fromLTWH(120, size.height - 255, size.width - 350, 100), 48,
        family: family, align: TextAlign.right);
    if (document.seal.isNotEmpty) {
      final seal = Rect.fromLTWH(size.width - 205, size.height - 260, 95, 95);
      canvas.drawRect(
          seal,
          Paint()
            ..color = Colors.black
            ..style = PaintingStyle.stroke
            ..strokeWidth = 5);
      _text(canvas, document.seal, seal.deflate(8), 48, family: family);
    }
  }

  void _poster(Canvas canvas, Size size) {
    final w = size.width, h = size.height;
    if (photo != null) {
      _photo(canvas, Rect.fromLTWH(100, h * .12, w - 200, h * .48));
    }
    _text(canvas, document.title, Rect.fromLTWH(110, h * .64, w - 220, h * .14),
        document.fontSize);
    _text(canvas, document.subtitle,
        Rect.fromLTWH(120, h * .8, w - 240, h * .12), 48);
  }

  @override
  bool shouldRepaint(covariant WallpaperPainter oldDelegate) =>
      oldDelegate.document != document ||
      oldDelegate.photo != photo ||
      oldDelegate.customFont != customFont;
}
