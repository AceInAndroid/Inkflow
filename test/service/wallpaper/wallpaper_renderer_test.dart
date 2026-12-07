import 'dart:io';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_renderer.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:image/image.dart' as image;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  Future<void> savePreview(String name, List<int> bytes) async {
    const path = String.fromEnvironment('WALLPAPER_PREVIEW_DIR');
    if (path.isEmpty) return;
    await Directory(path).create(recursive: true);
    await File('$path/$name.png').writeAsBytes(bytes);
  }

  setUpAll(() async {
    await (FontLoader('MaShanZheng')
          ..addFont(rootBundle.load('assets/fonts/MaShanZheng-Regular.ttf')))
        .load();
    await (FontLoader('SourceHanSerif')
          ..addFont(
              rootBundle.load('assets/fonts/SourceHanSerifSC-Regular.otf')))
        .load();
  });

  test('all templates render exact portrait dimensions and visible content',
      () async {
    for (final template in WallpaperTemplate.values
        .where((t) => t != WallpaperTemplate.photo)) {
      final png = await WallpaperRenderer.render(WallpaperDocument(
        id: template.name,
        template: template,
        title: '宁静致远',
        name: '张三',
        company: '阅读工作室',
        role: '读者',
        footer: '好好读书',
      ));
      final raster = image.decodePng(png)!;
      await savePreview(template.name, png);
      expect(raster.width, 1440);
      expect(raster.height, 1920);
      expect(raster.getPixel(0, 0).r, 255);
      var dark = 0;
      for (var y = 80; y < raster.height - 80; y += 8) {
        for (var x = 80; x < raster.width - 80; x += 8) {
          final pixel = raster.getPixel(x, y);
          expect(pixel.r, pixel.g);
          expect(pixel.g, pixel.b);
          if (pixel.r < 100) dark++;
        }
      }
      expect(dark, greaterThan(30), reason: template.name);
    }
  });

  test('full-screen photo fills the portrait with no title or default framing',
      () async {
    final directory =
        await Directory.systemTemp.createTemp('anx_wallpaper_fill_');
    addTearDown(() => directory.delete(recursive: true));
    final source = image.Image(width: 12, height: 12);
    for (final pixel in source) {
      pixel.setRgb(50, 50, 50);
    }
    final file = File('${directory.path}/photo.png');
    await file.writeAsBytes(image.encodePng(source));
    final png = await WallpaperRenderer.render(WallpaperDocument(
      id: 'portrait-photo',
      template: WallpaperTemplate.photo,
      title: 'not painted',
      imagePath: file.path,
      border: false,
    ));
    final raster = image.decodePng(png)!;
    expect((raster.width, raster.height), (1440, 1920));
    expect(raster.getPixel(0, 0).r, 50);
    expect(raster.getPixel(720, 960).r, 50);
    expect(raster.getPixel(1439, 1919).r, 50);
  });

  test('long vertical Unicode text and landscape output remain renderable',
      () async {
    final png = await WallpaperRenderer.render(WallpaperDocument(
      id: 'long',
      title: List.filled(4, '读书破万卷，下笔如有神。📖\n纸上得来终觉浅，绝知此事要躬行。\n').join(),
      landscape: true,
      signature: '读书人',
      spacing: 60,
    ));
    final raster = image.decodePng(png)!;
    await savePreview('long_calligraphy', png);
    expect(raster.width, 1920);
    expect(raster.height, 1440);
    // The wide layout must not paint beyond its content frame.
    for (var y = 80; y < 1360; y += 20) {
      expect(raster.getPixel(70, y).r, 255);
      expect(raster.getPixel(1850, y).r, 255);
    }
  });

  test('grayscale, contrast, and optional dithering preserve opaque output',
      () {
    final source = image.Image(width: 8, height: 8, numChannels: 4);
    for (final pixel in source) {
      pixel.setRgba(pixel.x * 32, pixel.y * 32, 100, 100);
    }
    final png = Uint8List.fromList(image.encodePng(source));
    final gray = image.decodePng(processWallpaperPng(png, contrast: 2))!;
    for (final pixel in gray) {
      expect(pixel.r, pixel.g);
      expect(pixel.g, pixel.b);
      expect(pixel.a, 255);
    }
    final dither = image.decodePng(processWallpaperPng(png, dither: true))!;
    expect(dither.map((pixel) => pixel.r.toInt()).toSet(), {0, 255});
  });

  test('invalid PNG input is rejected', () {
    expect(() => processWallpaperPng(Uint8List.fromList([1, 2, 3])),
        throwsFormatException);
  });

  test('photo decoding preserves aspect ratio and bounds large inputs',
      () async {
    final directory =
        await Directory.systemTemp.createTemp('anx_wallpaper_photo_');
    try {
      final file = File('${directory.path}/wide.png');
      await file.writeAsBytes(
          image.encodePng(image.Image(width: 4000, height: 1000)));
      final photo = await WallpaperRenderer.loadPhoto(file.path);
      try {
        expect(photo.width, 1920);
        expect(photo.height, 480);
      } finally {
        photo.dispose();
      }
    } finally {
      await directory.delete(recursive: true);
    }
  });
}
