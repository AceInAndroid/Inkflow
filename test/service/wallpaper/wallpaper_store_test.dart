import 'dart:convert';
import 'dart:io';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/service/wallpaper/builtin_wallpapers.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:image/image.dart' as image;
import 'package:path/path.dart' as p;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Directory temp;
  late WallpaperStore store;
  setUp(() async {
    temp = await Directory.systemTemp.createTemp('anx_wallpaper_test_');
    store = WallpaperStore(Directory(p.join(temp.path, 'workshop')));
  });
  tearDown(() async => temp.delete(recursive: true));

  test('draft edits persist by identity and survive a reopened store',
      () async {
    const first = WallpaperDocument(id: 'one', title: '宁静致远');
    await store.saveDraft(first);
    await store.saveDraft(const WallpaperDocument(
        id: 'two', template: WallpaperTemplate.badge, name: '张三'));
    await store.saveDraft(first.copyWith(title: '开卷有益', landscape: true));
    final documents = await WallpaperStore(store.directory).drafts();
    expect(documents.map((document) => document.id), ['one', 'two']);
    expect(documents.first.title, '开卷有益');
    expect(documents.first.landscape, isTrue);
    expect(
        jsonDecode(await File(p.join(store.directory.path, 'drafts.json'))
            .readAsString())['version'],
        1);
  });

  test('imported assets survive removal of the original source', () async {
    final source = File(p.join(temp.path, 'font.ttf'));
    await source.writeAsBytes([1, 2, 3]);
    final imported = await store.importAsset(source.path, font: true);
    await source.delete();
    expect(await File(imported).readAsBytes(), [1, 2, 3]);
    expect(p.isWithin(store.directory.path, imported), isTrue);
  });

  test('replacing a photo resets and persists its crop coordinates', () async {
    const original = WallpaperDocument(
      id: 'photo',
      imagePath: 'old.png',
      imageScale: 2,
      imageOffsetX: .5,
      imageOffsetY: -.5,
    );
    final replacement = original.copyWith(
      imagePath: 'new.png',
      imageScale: 1,
      imageOffsetX: 0,
      imageOffsetY: 0,
    );
    await store.saveDraft(replacement);
    final restored = (await WallpaperStore(store.directory).drafts()).single;
    expect(restored.imagePath, 'new.png');
    expect(restored.imageScale, 1.0);
    expect(restored.imageOffsetX, 0.0);
    expect(restored.imageOffsetY, 0.0);
  });

  test('gallery stores the generated file and its complete editing document',
      () async {
    const document = WallpaperDocument(
        id: 'one', imageScale: 2, imageOffsetX: .5, seal: '读');
    final artwork = await store.saveArtwork(
        document, Uint8List.fromList([137, 80, 78, 71]));
    final gallery = await WallpaperStore(store.directory).gallery();
    expect(gallery.single.path, artwork.path);
    expect(gallery.single.document.imageScale, 2);
    expect(gallery.single.document.imageOffsetX, .5);
    expect(await File(artwork.path).readAsBytes(), [137, 80, 78, 71]);
  });

  test('unknown schema cannot silently overwrite existing local drafts',
      () async {
    await store.directory.create(recursive: true);
    final file = File(p.join(store.directory.path, 'drafts.json'));
    const original = '{"version":99,"items":[]}';
    await file.writeAsString(original);
    await expectLater(store.saveDraft(const WallpaperDocument(id: 'one')),
        throwsFormatException);
    expect(await file.readAsString(), original);
  });

  test('untrusted document numeric values are clamped before rendering', () {
    final document = WallpaperDocument.fromJson({
      'id': 'one',
      'fontSize': 100000,
      'spacing': -10,
      'contrast': double.nan,
      'imageScale': 0,
    });
    expect(document.fontSize, 260);
    expect(document.spacing, 0);
    expect(document.contrast, 1);
    expect(document.imageScale, 1);
  });

  test('built-ins are unique grayscale portraits, staged outside the gallery',
      () async {
    final catalog = await BuiltinWallpaper.load();
    expect(catalog.map((item) => item.id).toSet(), hasLength(8));
    expect(catalog.map((item) => item.category).toSet(), {'自然', '猫', '极简'});
    for (final item in catalog) {
      final prepared = await store.stageBuiltin(item);
      final bytes = await File(prepared.path).readAsBytes();
      final dimensions = image.PngDecoder().startDecode(bytes)!;
      expect((dimensions.width, dimensions.height), (1440, 1920));
      expect(bytes[25], 0, reason: 'PNG grayscale color type');
      expect(prepared.document.imagePath, prepared.path);
      expect(p.isWithin(store.directory.path, prepared.path), isTrue);
    }
    expect(await store.gallery(), isEmpty);
  });

  test(
      'batch import preserves the existing gallery and skips incompatible files',
      () async {
    final catalog = await BuiltinWallpaper.load();
    final asset = await rootBundle.load(catalog.first.asset);
    final source = File(p.join(temp.path, '本地图.png'));
    await source.writeAsBytes(Uint8List.sublistView(asset));
    final invalid = File(p.join(temp.path, 'invalid.png'));
    await invalid.writeAsBytes([1, 2, 3]);
    final existing = await store.saveArtwork(
        const WallpaperDocument(id: 'old'), Uint8List(5));
    final result = await store.importPortraits([invalid.path, source.path]);
    expect(result, (imported: 1, skipped: 1));
    await source.delete();
    final gallery = await WallpaperStore(store.directory).gallery();
    expect(gallery, hasLength(2));
    expect(gallery.first.document.id, startsWith('import-'));
    expect(gallery.last.document.id, 'old');
    expect(gallery.last.path, existing.path);
    expect(gallery.first.document.title, '本地图');
    expect(gallery.first.document.template, WallpaperTemplate.photo);
    expect(await File(gallery.first.path).readAsBytes(),
        Uint8List.sublistView(asset));
  });

  test(
      'folder import copies privately, rejects bad data and deduplicates by content',
      () async {
    final catalog = await BuiltinWallpaper.load();
    final local = await store.stageBuiltin(catalog.first);
    final existing = await File(local.path).readAsBytes();
    await store.saveArtwork(const WallpaperDocument(id: 'existing'), existing);
    final other =
        Uint8List.sublistView(await rootBundle.load(catalog.last.asset));
    final documents = [
      (id: '1', name: '已有.png'),
      (id: '2', name: '新图.png'),
      (id: '3', name: '副本.png'),
      (id: '4', name: '损坏.png'),
    ];
    Future<Uint8List?> read(String id) async => switch (id) {
          '1' => existing,
          '2' || '3' => other,
          _ => Uint8List(5),
        };
    final first = await store.importPortraitFolder(documents, read);
    expect((first.imported, first.skipped), (1, 1));
    expect(first.artworks.map((item) => item.document.id).first, 'existing');
    expect(
        first.artworks
            .every((item) => p.isWithin(store.directory.path, item.path)),
        isTrue);
    final second = await WallpaperStore(store.directory)
        .importPortraitFolder(documents, read);
    expect(second.imported, 0);
    expect(second.artworks.map((item) => item.path),
        first.artworks.map((item) => item.path));
    expect(await store.gallery(), hasLength(2));
  });

  const pack = String.fromEnvironment('AOC_WALLPAPER_PACK');
  test('all 48 prepared personal PNGs can be imported together', () async {
    final paths = Directory(pack)
        .listSync()
        .whereType<File>()
        .map((file) => file.path)
        .where((path) => path.endsWith('.png'))
        .toList();
    expect(paths, hasLength(48));
    expect(await store.importPortraits(paths), (imported: 48, skipped: 0));
    expect(await store.gallery(), hasLength(48));
  }, skip: pack.isEmpty);
}
