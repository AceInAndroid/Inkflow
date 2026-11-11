import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;

void main() {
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
}
