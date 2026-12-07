import 'dart:async';
import 'dart:convert';
import 'dart:math';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';
import 'package:http/http.dart' as http;

class OnlineWallpaper {
  const OnlineWallpaper._(
      this.title, this.category, this.credit, this.imageHash, this.thumbHash);

  final String title;
  final String category;
  final String credit;
  final String imageHash;
  final String thumbHash;
}

class OnlineWallpaperSection {
  const OnlineWallpaperSection._(this.name, this.count,
      {String? first, List<OnlineWallpaper>? legacy})
      : _first = first,
        _legacy = legacy;

  final String? name;
  final int count;
  final String? _first;
  final List<OnlineWallpaper>? _legacy;
}

class OnlineWallpaperBatch {
  const OnlineWallpaperBatch._(this.items, this._loaded, this._next);

  final List<OnlineWallpaper> items;
  final int _loaded;
  final String? _next;
}

class _MissingPagedCatalog implements Exception {
  const _MissingPagedCatalog();
}

/// The catalog supplies metadata and digests, not URLs or local file names.
class OnlineWallpapers {
  OnlineWallpapers({http.Client Function()? openClient})
      : _openClient = openClient ?? http.Client.new;

  static final _base = Uri.https('img.zhangbing.tech', '/wallpapers/');
  static final _digest = RegExp(r'^[a-f0-9]{64}$');
  static const _catalogTimeout = Duration(seconds: 15);
  static const _pageSize = 32;
  final http.Client Function() _openClient;

  /// The first section is the unfiltered gallery; the rest are categories.
  Future<List<OnlineWallpaperSection>> load() async {
    final Uint8List bytes;
    try {
      bytes = await _get('v2/catalog.json', 'application/json', 128 * 1024,
          allowMissingCatalog: true);
    } on _MissingPagedCatalog {
      return _loadLegacy();
    }
    final json = _decode(bytes, 2);
    final all = _section(json, null);
    final groups = json['categories'];
    if (groups is! List) throw const FormatException('无效的在线壁纸分类');
    final sections = [all];
    final names = <String>{};
    var remaining = all.count;
    for (final group in groups) {
      if (group is! Map<String, dynamic>) {
        throw const FormatException('无效的在线壁纸分类');
      }
      final name = _text(group['name'], 24);
      final section = _section(group, name);
      if (section.count == 0 || section.count > remaining || !names.add(name)) {
        throw const FormatException('无效的在线壁纸分类');
      }
      remaining -= section.count;
      sections.add(section);
    }
    if (remaining != 0) throw const FormatException('无效的在线壁纸数量');
    return List.unmodifiable(sections);
  }

  OnlineWallpaperSection _section(Map<String, dynamic> json, String? name) {
    final count = json['count'];
    if (count is! int || count < 0) {
      throw const FormatException('无效的在线壁纸数量');
    }
    return OnlineWallpaperSection._(name, count,
        first: _pageHash(json['first'], required: count > 0));
  }

  Future<OnlineWallpaperBatch> loadPage(OnlineWallpaperSection section,
      {OnlineWallpaperBatch? after}) async {
    final loaded = after?._loaded ?? 0;
    final size = min(_pageSize, section.count - loaded);
    if (size <= 0) throw const FormatException('没有下一页');
    final legacy = section._legacy;
    if (legacy != null) {
      return OnlineWallpaperBatch._(
          List.unmodifiable(legacy.getRange(loaded, loaded + size)),
          loaded + size,
          null);
    }
    final cursor = after == null ? section._first : after._next;
    if (cursor == null) throw const FormatException('缺少在线壁纸分页');
    final bytes =
        await _get('v2/pages/$cursor.json', 'application/json', 32 * 1024);
    if (sha256.convert(bytes).toString() != cursor) {
      throw const FormatException('在线壁纸分页校验失败');
    }
    final json = _decode(bytes, 2);
    final entries = json['items'];
    if (entries is! List || entries.length != size) {
      throw const FormatException('无效的在线壁纸分页');
    }
    final items = _parseItems(entries);
    if (section.name != null &&
        items.any((item) => item.category != section.name)) {
      throw const FormatException('无效的在线壁纸分类');
    }
    final next =
        _pageHash(json['next'], required: loaded + size < section.count);
    return OnlineWallpaperBatch._(items, loaded + size, next);
  }

  Future<List<OnlineWallpaperSection>> _loadLegacy() async {
    final bytes = await _get('v1/catalog.json', 'application/json', 128 * 1024);
    final json = _decode(bytes, 1);
    final entries = json['items'];
    if (entries is! List || entries.length > 256) {
      throw const FormatException('无效的在线壁纸列表');
    }
    final items = _parseItems(entries);
    final groups = <String, List<OnlineWallpaper>>{};
    for (final item in items) {
      (groups[item.category] ??= []).add(item);
    }
    return List.unmodifiable([
      OnlineWallpaperSection._(null, items.length, legacy: items),
      for (final group in groups.entries)
        OnlineWallpaperSection._(group.key, group.value.length,
            legacy: group.value),
    ]);
  }

  Map<String, dynamic> _decode(Uint8List bytes, int version) {
    final json = jsonDecode(utf8.decode(bytes));
    if (json is! Map<String, dynamic> || json['version'] != version) {
      throw const FormatException('不支持的在线图库版本');
    }
    return json;
  }

  String? _pageHash(Object? hash, {required bool required}) {
    if (!required && hash == null) return null;
    if (!required || hash is! String || !_digest.hasMatch(hash)) {
      throw const FormatException('无效的在线壁纸分页地址');
    }
    return hash;
  }

  String _text(Object? value, int max) {
    if (value is! String ||
        value.trim().isEmpty ||
        value.length > max ||
        RegExp(r'[\x00-\x1f\x7f]').hasMatch(value)) {
      throw const FormatException('无效的在线壁纸信息');
    }
    return value.trim();
  }

  List<OnlineWallpaper> _parseItems(List<dynamic> entries) {
    final seen = <String>{};
    return List.unmodifiable(entries.map((entry) {
      if (entry is! Map<String, dynamic>) {
        throw const FormatException('无效的在线壁纸条目');
      }
      final image = _text(entry['imageSha256'], 64);
      final thumb = _text(entry['thumbnailSha256'], 64);
      if (!_digest.hasMatch(image) ||
          !_digest.hasMatch(thumb) ||
          !seen.add(image)) {
        throw const FormatException('无效或重复的在线壁纸编号');
      }
      return OnlineWallpaper._(
          _text(entry['title'], 80),
          _text(entry['category'], 24),
          _text(entry['credit'], 100),
          image,
          thumb);
    }));
  }

  Future<Uint8List> thumbnail(OnlineWallpaper item) =>
      _png('thumbs', item.thumbHash, 512 * 1024, 360, 480);

  Future<Uint8List> download(OnlineWallpaper item) =>
      _png('images', item.imageHash, 4 * 1024 * 1024, 1440, 1920);

  Future<Uint8List> _png(
      String directory, String digest, int limit, int width, int height) async {
    final bytes = await _get('v1/$directory/$digest.png', 'image/png', limit,
        timeout: Duration(seconds: directory == 'images' ? 120 : 30));
    if (bytes.length < 24 || sha256.convert(bytes).toString() != digest) {
      throw const FormatException('壁纸校验失败');
    }
    final header = ByteData.sublistView(bytes);
    if (header.getUint32(0) != 0x89504e47 ||
        header.getUint32(4) != 0x0d0a1a0a ||
        header.getUint32(12) != 0x49484452 ||
        header.getUint32(16) != width ||
        header.getUint32(20) != height) {
      throw const FormatException('壁纸尺寸或格式无效');
    }
    return bytes;
  }

  Future<Uint8List> _get(String path, String type, int limit,
      {Duration timeout = _catalogTimeout,
      bool allowMissingCatalog = false}) async {
    final client = _openClient();
    Future<Uint8List> read() async {
      final request = http.Request('GET', _base.resolve(path))
        ..followRedirects = false
        ..headers['User-Agent'] = 'Anx-Reader-Wallpaper/1.0'
        ..headers['Accept'] = type;
      final response = await client.send(request);
      if (allowMissingCatalog && response.statusCode == 404) {
        throw const _MissingPagedCatalog();
      }
      if (response.statusCode != 200 ||
          response.headers['content-type']?.split(';').first.trim() != type ||
          (response.contentLength ?? 0) > limit) {
        throw const FormatException('图库响应无效');
      }
      final buffer = BytesBuilder(copy: false);
      await for (final chunk in response.stream) {
        if (buffer.length + chunk.length > limit) {
          throw const FormatException('图库响应过大');
        }
        buffer.add(chunk);
      }
      return buffer.takeBytes();
    }

    try {
      return await read().timeout(timeout);
    } finally {
      client.close();
    }
  }
}
