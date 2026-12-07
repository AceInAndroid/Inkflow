import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/service/wallpaper/builtin_wallpapers.dart';
import 'package:anx_reader/service/wallpaper/online_wallpapers.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/services.dart';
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

  /// Preview staging is independent of the user's generated-work index.
  Future<WallpaperArtwork> stageBuiltin(BuiltinWallpaper builtin) async {
    final data = await rootBundle.load(builtin.asset);
    await _ensure();
    final file = File(p.join(directory.path, 'builtin_${builtin.id}.png'));
    await file.writeAsBytes(
        data.buffer.asUint8List(data.offsetInBytes, data.lengthInBytes),
        flush: true);
    return WallpaperArtwork(
      path: file.path,
      createdAt: DateTime.now(),
      document: WallpaperDocument(
        id: 'builtin-${builtin.id}',
        title: builtin.title,
        template: WallpaperTemplate.photo,
        imagePath: file.path,
        border: false,
      ),
    );
  }

  /// Imports ready-to-apply portraits in one index update. Other sizes can
  /// be fitted through the photo editor instead.
  Future<({int imported, int skipped})> importPortraits(
      List<String> paths) async {
    if (paths.length > 64) throw const FormatException('每次最多导入 64 张');
    final items = await gallery();
    await _ensure();
    final imported = <WallpaperArtwork>[];
    try {
      for (final path in paths) {
        final bytes = await _readReadyPortrait(path);
        if (bytes == null) continue;
        final now = DateTime.now();
        final id = 'import-${now.microsecondsSinceEpoch}-${imported.length}';
        final target = p.join(directory.path, '$id.png');
        imported.add(WallpaperArtwork(
          path: target,
          createdAt: now,
          document: WallpaperDocument(
            id: id,
            title: p.basenameWithoutExtension(path),
            template: WallpaperTemplate.photo,
            imagePath: target,
            border: false,
          ),
        ));
        await File(target).writeAsBytes(bytes, flush: true);
      }
      if (imported.isNotEmpty) {
        await _write('gallery.json', {
          'items':
              [...imported, ...items].map((item) => item.toJson()).toList(),
        });
      }
    } catch (_) {
      for (final artwork in imported) {
        try {
          await File(artwork.path).delete();
        } on FileSystemException {
          // Preserve the original failure if cleanup fails too.
        }
      }
      rethrow;
    }
    return (imported: imported.length, skipped: paths.length - imported.length);
  }

  /// Import SAF documents incrementally, without keeping a permission grant or
  /// duplicating existing local artwork. The caller owns the document grants.
  Future<({List<WallpaperArtwork> artworks, int imported, int skipped})>
      importPortraitFolder(
    Iterable<({String id, String name})> documents,
    Future<Uint8List?> Function(String) read,
  ) async {
    final items = await gallery();
    final byHash = <String, WallpaperArtwork>{};
    for (final item in items.where((item) => !item.document.landscape)) {
      final file = File(item.path);
      try {
        if (await file.length() > _maxPortraitBytes) continue;
        final hash = await sha256.bind(file.openRead()).first;
        byHash[hash.toString()] = item;
      } on FileSystemException {
        // Stale gallery entries are not reusable.
      }
    }
    final imported = <WallpaperArtwork>[];
    final selected = <String, WallpaperArtwork>{};
    var skipped = 0;
    await _ensure();
    try {
      for (final document in documents) {
        final bytes = await read(document.id);
        if (bytes == null || !await _validPortrait(bytes)) {
          skipped++;
          continue;
        }
        final hash = sha256.convert(bytes).toString();
        final existing = byHash[hash];
        if (existing != null) {
          selected[hash] = existing;
          continue;
        }
        final id = 'folder-$hash';
        final target = p.join(directory.path, '$id.png');
        final artwork = WallpaperArtwork(
          path: target,
          createdAt: DateTime.now(),
          document: WallpaperDocument(
            id: id,
            title: p.basenameWithoutExtension(document.name),
            template: WallpaperTemplate.photo,
            imagePath: target,
            border: false,
          ),
        );
        imported.add(artwork);
        await File(target).writeAsBytes(bytes, flush: true);
        byHash[hash] = selected[hash] = artwork;
      }
      if (imported.isNotEmpty) {
        final ids = imported.map((item) => item.document.id).toSet();
        await _write('gallery.json', {
          'items': [
            ...imported,
            ...items.where((item) => !ids.contains(item.document.id))
          ].map((item) => item.toJson()).toList(),
        });
      }
    } catch (_) {
      for (final artwork in imported) {
        try {
          await File(artwork.path).delete();
        } on FileSystemException {
          // Preserve the original failure.
        }
      }
      rethrow;
    }
    return (
      artworks: selected.values.toList(),
      imported: imported.length,
      skipped: skipped
    );
  }

  Future<WallpaperArtwork?> downloadedWallpaper(OnlineWallpaper item) async {
    for (final artwork in await gallery()) {
      if (artwork.document.id == 'online-${item.imageHash}' &&
          await File(artwork.path).exists()) {
        return artwork;
      }
    }
    return null;
  }

  Future<WallpaperArtwork> saveOnlineWallpaper(
      OnlineWallpaper item, Uint8List bytes) async {
    if (sha256.convert(bytes).toString() != item.imageHash ||
        !await _validPortrait(bytes)) {
      throw const FormatException('无法保存无效的壁纸');
    }
    final items = await gallery();
    final id = 'online-${item.imageHash}';
    final target = File(p.join(directory.path, '$id.png'));
    await _ensure();
    final tmp = File('${target.path}.tmp');
    try {
      await tmp.writeAsBytes(bytes, flush: true);
      await tmp.rename(target.path);
    } finally {
      if (await tmp.exists()) await tmp.delete();
    }
    final artwork = WallpaperArtwork(
      path: target.path,
      createdAt: DateTime.now(),
      document: WallpaperDocument(
        id: id,
        title: item.title,
        template: WallpaperTemplate.photo,
        imagePath: target.path,
        border: false,
      ),
    );
    final hadItem = items.any((entry) => entry.document.id == id);
    try {
      await _write('gallery.json', {
        'items': [artwork, ...items.where((entry) => entry.document.id != id)]
            .map((entry) => entry.toJson())
            .toList(),
      });
    } catch (_) {
      if (!hadItem && await target.exists()) await target.delete();
      rethrow;
    }
    return artwork;
  }

  static const _maxPortraitBytes = 4 * 1024 * 1024;

  static Future<Uint8List?> _readReadyPortrait(String path) async {
    try {
      final buffer = await File(path).openRead(0, _maxPortraitBytes + 1).fold(
          BytesBuilder(copy: false), (buffer, chunk) => buffer..add(chunk));
      final bytes = buffer.takeBytes();
      return await _validPortrait(bytes) ? bytes : null;
    } on Exception {
      return null;
    }
  }

  static Future<bool> _validPortrait(Uint8List bytes) async {
    try {
      const header = [137, 80, 78, 71, 13, 10, 26, 10];
      if (bytes.length < 24 || bytes.length > _maxPortraitBytes) return false;
      for (var i = 0; i < header.length; i++) {
        if (bytes[i] != header[i]) return false;
      }
      final data = ByteData.sublistView(bytes);
      if (data.getUint32(16) != 1440 || data.getUint32(20) != 1920) {
        return false;
      }
      final encoded = await ui.ImmutableBuffer.fromUint8List(bytes);
      try {
        final descriptor = await ui.ImageDescriptor.encoded(encoded);
        try {
          if (descriptor.width != 1440 || descriptor.height != 1920) {
            return false;
          }
          final codec = await descriptor.instantiateCodec(
              targetWidth: 8, targetHeight: 8);
          try {
            if (codec.frameCount != 1) return false;
            (await codec.getNextFrame()).image.dispose();
          } finally {
            codec.dispose();
          }
        } finally {
          descriptor.dispose();
        }
      } finally {
        encoded.dispose();
      }
      return true;
    } on Exception {
      return false;
    }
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
