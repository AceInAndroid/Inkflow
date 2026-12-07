import 'dart:convert';
import 'dart:io';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/service/wallpaper/online_wallpapers.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final original = File('assets/wallpapers/lotus.png').readAsBytesSync();
  final digest = sha256.convert(original).toString();
  final sample = {
    'title': '枯莲清影',
    'category': '自然',
    'credit': '工坊原创',
    'imageSha256': digest,
    'thumbnailSha256': 'b' * 64,
  };
  http.Response catalog(List<Object?> items, {int version = 1}) =>
      http.Response.bytes(
          utf8.encode(jsonEncode({
            'version': version,
            'items': items,
          })),
          200,
          headers: {'content-type': 'application/json; charset=utf-8'});
  http.Response png(List<int> bytes) =>
      http.Response.bytes(bytes, 200, headers: {'content-type': 'image/png'});
  Future<OnlineWallpaper> loadOne(OnlineWallpapers library) async =>
      (await library.loadPage((await library.load()).first)).items.single;

  test('use only the first-party HTTPS origin and keep an offline copy',
      () async {
    final fetched = <String>[];
    final library = OnlineWallpapers(
        openClient: () => MockClient((request) async {
              expect(request.url.origin, 'https://img.zhangbing.tech');
              expect(request.followRedirects, isFalse);
              expect(request.headers['authorization'], isNull);
              final path = request.url.path;
              fetched.add(path);
              if (path == '/wallpapers/v2/catalog.json') {
                return http.Response('', 404);
              }
              if (path.endsWith('/catalog.json')) {
                return catalog([
                  {...sample, 'url': 'https://untrusted.example/'}
                ]);
              }
              expect(path, '/wallpapers/v1/images/$digest.png');
              return png(original);
            }));
    final item = await loadOne(library);
    expect(fetched,
        ['/wallpapers/v2/catalog.json', '/wallpapers/v1/catalog.json']);
    final directory =
        await Directory.systemTemp.createTemp('online-wallpaper-');
    addTearDown(() => directory.delete(recursive: true));
    final store = WallpaperStore(directory);
    final existing = await store.saveArtwork(
        const WallpaperDocument(id: 'existing'), original);
    expect(await store.downloadedWallpaper(item), isNull);
    final bytes = await library.download(item);
    await store.saveOnlineWallpaper(item, bytes);
    await store.saveOnlineWallpaper(item, bytes);
    final reopened = WallpaperStore(directory);
    final saved = (await reopened.downloadedWallpaper(item))!;
    expect(await File(saved.path).readAsBytes(), original);
    expect(saved.document.title, sample['title']);
    expect((await reopened.gallery()).map((artwork) => artwork.path),
        [saved.path, existing.path]);
    await expectLater(store.saveOnlineWallpaper(item, original.sublist(0, 20)),
        throwsFormatException);
    expect((await reopened.gallery()).length, 2);
    expect(fetched.length, 3);
  });

  test('reject malformed catalog, duplicate IDs and unknown versions',
      () async {
    for (final response in [
      catalog([sample, sample]),
      catalog([sample], version: 2),
      catalog([
        {...sample, 'imageSha256': '../photo.png'}
      ]),
      catalog([
        {...sample, 'credit': ''}
      ]),
      catalog(List.filled(257, sample)),
    ]) {
      final library = OnlineWallpapers(
          openClient: () => MockClient((request) async =>
              request.url.path.contains('/v2/')
                  ? http.Response('', 404)
                  : response));
      await expectLater(library.load(), throwsFormatException);
    }
  });

  test('reject redirects, wrong media, oversized and tampered images',
      () async {
    final tampered = original.toList()..last ^= 1;
    for (final response in [
      http.Response('', 302,
          headers: {'location': 'https://untrusted.example'}),
      http.Response('', 200, headers: {'content-type': 'text/html'}),
      png(List.filled(4 * 1024 * 1024 + 1, 0)),
      png(tampered),
    ]) {
      final library = OnlineWallpapers(
          openClient: () =>
              MockClient((request) async => switch (request.url.path) {
                    '/wallpapers/v2/catalog.json' => http.Response('', 404),
                    '/wallpapers/v1/catalog.json' => catalog([sample]),
                    _ => response,
                  }));
      final item = await loadOne(library);
      await expectLater(library.download(item), throwsFormatException);
    }
  });

  test('traverse a large v2 catalog with one bounded request per page',
      () async {
    final responses = <String, http.Response>{};
    final items = List.generate(
        1031,
        (i) => {
              ...sample,
              'imageSha256': i.toRadixString(16).padLeft(64, '0'),
            });
    String? next;
    for (var i = ((items.length - 1) ~/ 32) * 32; i >= 0; i -= 32) {
      final bytes = utf8.encode(jsonEncode({
        'version': 2,
        'items': items.skip(i).take(32).toList(),
        'next': next,
      }));
      next = sha256.convert(bytes).toString();
      responses['/wallpapers/v2/pages/$next.json'] = http.Response.bytes(
          bytes, 200,
          headers: {'content-type': 'application/json'});
    }
    responses['/wallpapers/v2/catalog.json'] = http.Response.bytes(
        utf8.encode(jsonEncode({
          'version': 2,
          'count': items.length,
          'first': next,
          'categories': [
            {'name': '自然', 'count': items.length, 'first': next}
          ],
        })),
        200,
        headers: {'content-type': 'application/json'});
    final requests = <String>[];
    final library = OnlineWallpapers(
        openClient: () => MockClient((request) async {
              requests.add(request.url.path);
              return responses[request.url.path]!;
            }));
    final sections = await library.load();
    expect(sections.map((section) => section.count), [1031, 1031]);
    expect(requests, ['/wallpapers/v2/catalog.json']);
    final actual = <String>[];
    OnlineWallpaperBatch? last;
    while (actual.length < sections.first.count) {
      final count = requests.length;
      last = await library.loadPage(sections.first, after: last);
      expect(requests, hasLength(count + 1));
      actual.addAll(last.items.map((item) => item.imageHash));
    }
    expect(actual, items.map((item) => item['imageSha256']));
    expect(requests, hasLength(34));
    await expectLater(
        library.loadPage(sections.first, after: last), throwsFormatException);
    expect(requests, hasLength(34));
  });

  test('reject invalid cursor, tampered page, and v2 server errors', () async {
    http.Response index(String page) => http.Response.bytes(
        utf8.encode(jsonEncode({
          'version': 2,
          'count': 1,
          'first': page,
          'categories': [
            {'name': '自然', 'count': 1, 'first': page}
          ],
        })),
        200,
        headers: {'content-type': 'application/json'});
    for (final badIndex in [index('../index.html'), http.Response('', 503)]) {
      final library = OnlineWallpapers(
          openClient: () => MockClient((request) async {
                expect(request.url.path, '/wallpapers/v2/catalog.json');
                return badIndex;
              }));
      await expectLater(library.load(), throwsFormatException);
    }
    final library = OnlineWallpapers(
        openClient: () => MockClient((request) async =>
            request.url.path.endsWith('/catalog.json')
                ? index('a' * 64)
                : catalog([sample], version: 2)));
    final sections = await library.load();
    await expectLater(library.loadPage(sections.first), throwsFormatException);
  });
}
