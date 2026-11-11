import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

/// Private files, outside reading data and the preference backup mechanism.
class WallpaperStore {
  WallpaperStore(this.directory);
  final Directory directory;
  static Future<WallpaperStore> open() async => WallpaperStore(
        Directory(p.join((await getApplicationSupportDirectory()).path,
            'wallpaper_workshop')),
      );
  Future<void> _ensure() => directory.create(recursive: true);

  Future<Map<String, dynamic>> _read(String name) async {
    final file = File(p.join(directory.path, name));
    if (!await file.exists()) return {};
    final data = jsonDecode(await file.readAsString());
    if (data is! Map || data['version'] != 1) {
      throw const FormatException('不支持的壁纸草稿版本');
    }
    return Map<String, dynamic>.from(data);
  }

  Future<void> _write(String name, Map<String, dynamic> data) async {
    await _ensure();
    final file = File(p.join(directory.path, '$name.tmp'));
    await file.writeAsString(jsonEncode({'version': 1, ...data}), flush: true);
    await file.rename(p.join(directory.path, name));
  }

  Future<List<WallpaperDocument>> drafts() async {
    final data = await _read('drafts.json');
    return (data['items'] as List? ?? [])
        .map(
          (item) => WallpaperDocument.fromJson(
              Map<String, dynamic>.from(item as Map)),
        )
        .toList();
  }

  Future<void> saveDraft(WallpaperDocument document) async {
    final items = await drafts();
    items.removeWhere((item) => item.id == document.id);
    items.insert(0, document);
    await _write(
        'drafts.json', {'items': items.map((item) => item.toJson()).toList()});
  }

  Future<List<WallpaperArtwork>> gallery() async {
    final data = await _read('gallery.json');
    return (data['items'] as List? ?? [])
        .map(
          (item) =>
              WallpaperArtwork.fromJson(Map<String, dynamic>.from(item as Map)),
        )
        .toList();
  }

  Future<WallpaperArtwork> saveArtwork(
      WallpaperDocument document, Uint8List png) async {
    final items = await gallery();
    await _ensure();
    final now = DateTime.now();
    final path =
        p.join(directory.path, 'artwork_${now.microsecondsSinceEpoch}.png');
    await File(path).writeAsBytes(png, flush: true);
    final artwork =
        WallpaperArtwork(path: path, createdAt: now, document: document);
    items.insert(0, artwork);
    await _write(
        'gallery.json', {'items': items.map((item) => item.toJson()).toList()});
    return artwork;
  }

  Future<String> importAsset(String source, {required bool font}) async {
    final extension = p.extension(source).toLowerCase();
    if (font && !{'.ttf', '.otf'}.contains(extension)) {
      throw const FormatException('请选择 TTF 或 OTF 字体');
    }
    final file = File(source);
    final length = await file.length();
    if (length == 0 || length > 40 * 1024 * 1024) {
      throw const FormatException('文件为空或大于 40 MB');
    }
    await _ensure();
    final path = p.join(directory.path,
        '${font ? 'font' : 'image'}_${DateTime.now().microsecondsSinceEpoch}$extension');
    await file.copy(path);
    return path;
  }
}
