import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/page/wallpaper/online_wallpapers_page.dart';
import 'package:anx_reader/service/wallpaper/online_wallpapers.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:image/image.dart' as img;

class _Store extends WallpaperStore {
  _Store() : super(Directory('/unused'));
  WallpaperArtwork? artwork;

  @override
  Future<WallpaperArtwork?> downloadedWallpaper(OnlineWallpaper item) async =>
      artwork;

  @override
  Future<WallpaperArtwork> saveOnlineWallpaper(
          OnlineWallpaper item, Uint8List bytes) async =>
      artwork = WallpaperArtwork(
        path: '/unused/local.png',
        createdAt: DateTime(2026, 11, 18),
        document: WallpaperDocument(id: item.imageHash, title: item.title),
      );
}

void main() {
  Finder button<T extends ButtonStyleButton>(String label) => find.ancestor(
        of: find.text(label),
        matching: find.byWidgetPredicate((widget) => widget is T),
      );

  testWidgets('filter from the visible category field on a narrow screen',
      (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(320, 640);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.view.resetPhysicalSize);
    final thumb = img.encodePng(img.Image(width: 360, height: 480));
    final catalog = {
      '自然': ['枯莲清影'],
      '猫': ['窗边书猫'],
      '极简': ['白昼蚀影'],
      '诗词书法': ['空山新雨后'],
      '读书格言': ['开卷有益', '一书一世界'],
    };
    final requests = <String>[];
    final library = OnlineWallpapers(
        openClient: () => MockClient((request) async {
              final path = request.url.path;
              requests.add(path);
              if (path == '/wallpapers/v2/catalog.json') {
                return http.Response('', 404);
              }
              if (path.endsWith('catalog.json')) {
                return http.Response.bytes(
                    utf8.encode(jsonEncode({
                      'version': 1,
                      'items': [
                        for (final group in catalog.entries)
                          for (final title in group.value)
                            {
                              'title': title,
                              'category': group.key,
                              'credit': '工坊原创',
                              'imageSha256':
                                  sha256.convert(utf8.encode(title)).toString(),
                              'thumbnailSha256':
                                  sha256.convert(thumb).toString(),
                            },
                      ],
                    })),
                    200,
                    headers: {'content-type': 'application/json'});
              }
              return http.Response.bytes(thumb, 200,
                  headers: {'content-type': 'image/png'});
            }));
    await tester.pumpWidget(MaterialApp(
        home: OnlineWallpapersPage(
      store: _Store(),
      library: library,
      buildLocalPreview: (_) => const SizedBox.shrink(),
    )));
    await tester.pumpAndSettle();
    final dropdown = find.byType(DropdownButton<int>);
    expect(find.text('图片分类'), findsOneWidget);
    expect(find.text('全部 · 6 张'), findsOneWidget);
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -420));
    await tester.pumpAndSettle();

    await tester.tap(dropdown);
    await tester.pumpAndSettle();
    expect(find.text('诗词书法 · 1 张'), findsOneWidget);
    await tester.tap(find.text('读书格言 · 2 张'));
    await tester.pumpAndSettle();
    expect(find.text('开卷有益'), findsOneWidget);
    expect(find.text('一书一世界'), findsOneWidget);
    expect(find.text('空山新雨后'), findsNothing);

    await tester.tap(find.text('开卷有益'));
    await tester.pumpAndSettle();
    expect(find.text('1 / 2'), findsOneWidget);
    expect(
        tester.widget<TextButton>(button<TextButton>('上一张')).onPressed, isNull);
    await tester.tap(find.text('下一张'));
    await tester.pumpAndSettle();
    expect(find.text('2 / 2'), findsOneWidget);
    expect(find.text('一书一世界'), findsOneWidget);
    expect(
        tester.widget<TextButton>(button<TextButton>('下一张')).onPressed, isNull);
    await tester.tap(find.text('上一张'));
    await tester.pumpAndSettle();
    expect(find.text('开卷有益'), findsOneWidget);
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(find.text('读书格言 · 2 张'), findsOneWidget);

    await tester.tap(dropdown);
    await tester.pumpAndSettle();
    await tester.tap(find.text('全部 · 6 张'));
    await tester.pumpAndSettle();
    expect(find.text('枯莲清影'), findsOneWidget);
    expect(requests.where((path) => path.endsWith('catalog.json')),
        ['/wallpapers/v2/catalog.json', '/wallpapers/v1/catalog.json']);
    expect(requests.any((path) => path.contains('/images/')), isFalse);
    expect(tester.takeException(), isNull);
  });

  testWidgets('retry, browse thumbnail, explicitly download, then open local',
      (tester) async {
    final thumb = img.encodePng(img.Image(width: 360, height: 480));
    final original = File('assets/wallpapers/lotus.png').readAsBytesSync();
    final store = _Store();
    var catalogCalls = 0;
    var imageCalls = 0;
    final library = OnlineWallpapers(
        openClient: () => MockClient((request) async {
              final path = request.url.path;
              if (path == '/wallpapers/v2/catalog.json') {
                return http.Response('', 404);
              }
              if (path.endsWith('catalog.json')) {
                if (++catalogCalls == 1) return http.Response('', 503);
                return http.Response.bytes(
                    utf8.encode(jsonEncode({
                      'version': 1,
                      'items': [
                        {
                          'title': '枯莲清影',
                          'category': '自然',
                          'credit': '工坊原创',
                          'imageSha256': sha256.convert(original).toString(),
                          'thumbnailSha256': sha256.convert(thumb).toString()
                        },
                      ]
                    })),
                    200,
                    headers: {'content-type': 'application/json'});
              }
              final preview = path.contains('/thumbs/');
              if (!preview && ++imageCalls == 1) return http.Response('', 503);
              return http.Response.bytes(preview ? thumb : original, 200,
                  headers: {'content-type': 'image/png'});
            }));
    await tester.pumpWidget(MaterialApp(
        home: OnlineWallpapersPage(
      store: store,
      library: library,
      buildLocalPreview: (item) =>
          Scaffold(body: Text('本机：${item.document.title}')),
    )));
    await tester.pumpAndSettle();
    expect(find.text('无法加载在线壁纸，请检查网络后重试'), findsOneWidget);
    await tester.tap(find.text('重试'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('枯莲清影'));
    await tester.pumpAndSettle();
    expect(imageCalls, 0);
    expect(store.artwork, isNull);
    await tester.tap(find.text('下载到本机'));
    await tester.pumpAndSettle();
    expect(find.text('下载失败，请重试'), findsOneWidget);
    expect(store.artwork, isNull);
    await tester.tap(find.text('下载到本机'));
    await tester.pumpAndSettle();
    expect(find.text('本机：枯莲清影'), findsOneWidget);
    tester.state<NavigatorState>(find.byType(Navigator)).pop();
    await tester.pumpAndSettle();
    expect(find.text('打开已下载作品'), findsOneWidget);
    expect(imageCalls, 2);
  });

  testWidgets('scroll fetches one next page, retries and isolates categories',
      (tester) async {
    final thumb = img.encodePng(img.Image(width: 360, height: 480));
    final thumbHash = sha256.convert(thumb).toString();
    final requests = <String>[];
    final pages = <String, List<int>>{};
    Map<String, String> entry(String title, String category) => {
          'title': title,
          'category': category,
          'credit': '工坊原创',
          'imageSha256': sha256.convert(utf8.encode(title)).toString(),
          'thumbnailSha256': thumbHash,
        };
    String page(List<Object> items, [String? next]) {
      final body = utf8.encode(jsonEncode({
        'version': 2,
        'items': items,
        'next': next,
      }));
      final hash = sha256.convert(body).toString();
      pages['/wallpapers/v2/pages/$hash.json'] = body;
      return hash;
    }

    final alpha = List.generate(32, (i) => entry('书摘 $i', '书摘'));
    final beta = entry('第二类作品', '插画');
    final last = page([beta]);
    final first = page(alpha, last);
    final category = page(alpha);
    final lastPath = '/wallpapers/v2/pages/$last.json';
    final firstPath = '/wallpapers/v2/pages/$first.json';
    final categoryPath = '/wallpapers/v2/pages/$category.json';
    final deferred = Completer<http.Response>();
    final previewPage = Completer<http.Response>();
    var lastCalls = 0;
    http.Response jsonResponse(List<int> bytes) =>
        http.Response.bytes(bytes, 200,
            headers: {'content-type': 'application/json'});
    final library = OnlineWallpapers(
        openClient: () => MockClient((request) async {
              final path = request.url.path;
              requests.add(path);
              if (path == '/wallpapers/v2/catalog.json') {
                return jsonResponse(utf8.encode(jsonEncode({
                  'version': 2,
                  'count': 33,
                  'first': first,
                  'categories': [
                    {'name': '书摘', 'count': 32, 'first': category},
                    {'name': '插画', 'count': 1, 'first': last},
                  ],
                })));
              }
              if (path == lastPath) {
                if (++lastCalls == 1) return http.Response('', 503);
                if (lastCalls == 2) return deferred.future;
                if (lastCalls == 4) return http.Response('', 503);
                if (lastCalls == 5) return previewPage.future;
              }
              if (pages.containsKey(path)) return jsonResponse(pages[path]!);
              expect(path, '/wallpapers/v1/thumbs/$thumbHash.png');
              return http.Response.bytes(thumb, 200,
                  headers: {'content-type': 'image/png'});
            }));

    await tester.pumpWidget(MaterialApp(
        home: OnlineWallpapersPage(
      store: _Store(),
      library: library,
      buildLocalPreview: (_) => const SizedBox.shrink(),
    )));
    await tester.pumpAndSettle();
    expect(find.text('全部 · 33 张'), findsOneWidget);
    expect(requests.where(pages.containsKey), [firstPath]);
    expect(requests.where((path) => path.contains('/thumbs/')).length,
        inInclusiveRange(1, 12));

    final scroll = tester.state<ScrollableState>(find.byType(Scrollable));
    scroll.position.jumpTo(scroll.position.maxScrollExtent);
    await tester.pumpAndSettle();
    expect(requests.where(pages.containsKey), [firstPath, lastPath]);
    expect(find.text('重试加载'), findsOneWidget);
    expect(find.text('书摘 31'), findsOneWidget);
    await tester.tap(find.text('重试加载'));
    await tester.pump();
    expect(lastCalls, 2);

    await tester.tap(find.byType(DropdownButton<int>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('书摘 · 32 张'));
    await tester.pumpAndSettle();
    deferred.complete(jsonResponse(pages[lastPath]!));
    await tester.pumpAndSettle();
    expect(requests.where(pages.containsKey),
        [firstPath, lastPath, lastPath, categoryPath]);
    expect(find.text('书摘 0'), findsOneWidget);
    expect(find.text('第二类作品'), findsNothing);
    expect(find.text('加载更多'), findsNothing);

    await tester.tap(find.byType(DropdownButton<int>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('全部 · 33 张'));
    await tester.pumpAndSettle();
    final allScroll = tester.state<ScrollableState>(find.byType(Scrollable));
    allScroll.position.jumpTo(allScroll.position.maxScrollExtent);
    await tester.pumpAndSettle();
    expect(lastCalls, 3);
    expect(find.text('书摘 31'), findsOneWidget);
    expect(find.text('第二类作品'), findsOneWidget);
    expect(find.text('加载更多'), findsNothing);
    await tester.tap(find.byTooltip('刷新图库'));
    await tester.pumpAndSettle();
    expect(find.text('书摘 0'), findsOneWidget);
    expect(find.text('第二类作品'), findsNothing);
    expect(lastCalls, 3);

    // Reach the last loaded tile without triggering the grid's scroll loader.
    await tester.tap(find.text('书摘 0'));
    await tester.pumpAndSettle();
    for (var i = 1; i < 32; i++) {
      await tester.tap(find.text('下一张'));
      await tester.pumpAndSettle();
    }
    expect(lastCalls, 3);
    expect(find.text('32 / 33'), findsOneWidget);
    await tester.tap(find.text('下一张'));
    await tester.pumpAndSettle();
    expect(find.text('书摘 31'), findsOneWidget);
    expect(find.text('无法打开这张壁纸，请重试'), findsOneWidget);
    await tester.tap(find.text('下一张'));
    await tester.pump();
    expect(lastCalls, 5);
    expect(find.text('加载中…'), findsOneWidget);
    expect(tester.widget<FilledButton>(button<FilledButton>('下载到本机')).onPressed,
        isNull);
    previewPage.complete(jsonResponse(pages[lastPath]!));
    await tester.pumpAndSettle();
    expect(find.text('第二类作品'), findsOneWidget);
    expect(find.text('33 / 33'), findsOneWidget);
    await tester.tap(find.text('上一张'));
    await tester.pumpAndSettle();
    expect(find.text('书摘 31'), findsOneWidget);
    expect(lastCalls, 5);
    expect(requests.any((path) => path.contains('/images/')), isFalse);
    expect(tester.takeException(), isNull);
  });
}
