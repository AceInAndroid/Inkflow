import 'dart:io';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/page/wallpaper/wallpaper_workshop_page.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:anx_reader/service/wallpaper/builtin_wallpapers.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

class _MemoryWallpaperStore extends WallpaperStore {
  _MemoryWallpaperStore() : super(Directory('/unused'));
  final items = <WallpaperDocument>[];
  final artworks = <WallpaperArtwork>[];
  @override
  Future<List<WallpaperDocument>> drafts() async => items;
  @override
  Future<List<WallpaperArtwork>> gallery() async => artworks;
  @override
  Future<WallpaperArtwork> stageBuiltin(BuiltinWallpaper item) async =>
      WallpaperArtwork(
        path: '/unused/builtin_${item.id}.png',
        createdAt: DateTime(2026, 11, 18),
        document: WallpaperDocument(
          id: item.id,
          template: WallpaperTemplate.photo,
          title: item.title,
          imagePath: '/unused/builtin_${item.id}.png',
        ),
      );
  @override
  Future<void> saveDraft(WallpaperDocument document) async {
    items.removeWhere((item) => item.id == document.id);
    items.add(document);
  }
}

Future<WallpaperArtwork> _openArtwork(
  WidgetTester tester,
  _MemoryWallpaperStore store,
  WallpaperDocument document,
) async {
  final artwork = WallpaperArtwork(
    path: '/unused/artwork.png',
    createdAt: DateTime(2026, 11, 18),
    document: document,
  );
  store.artworks.add(artwork);
  await tester
      .pumpWidget(MaterialApp(home: WallpaperWorkshopPage(store: store)));
  await tester.pumpAndSettle();
  await tester.tap(find.text('本机作品'));
  await tester.pumpAndSettle();
  final title = find.text(document.title);
  await tester.tap(title);
  await tester.pumpAndSettle();
  expect(find.text('壁纸预览'), findsOneWidget);
  return artwork;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(DevicePlatform.channelName);
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  testWidgets('editing text then changing layout preserves the entered draft',
      (tester) async {
    final store = _MemoryWallpaperStore();
    await tester
        .pumpWidget(MaterialApp(home: WallpaperWorkshopPage(store: store)));
    await tester.pumpAndSettle();
    await tester.tap(find.text('新建壁纸'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('毛笔书法'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField).first, '开卷有益');
    await tester.tap(find.text('竖排，从右向左'));
    await tester.pump();
    await tester.tap(find.text('保存草稿'));
    await tester.pumpAndSettle();
    final drafts = await store.drafts();
    expect(drafts.single.title, '开卷有益');
    expect(drafts.single.vertical, isFalse);
    expect(find.text('草稿已保存在本机'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('saved portrait exposes apply and sends its path only on confirm',
      (tester) async {
    final calls = <MethodCall>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'getCapabilities') {
        return {'isAoc8r1': true, 'homeEnabled': false};
      }
      return null;
    });
    final artwork = await _openArtwork(tester, _MemoryWallpaperStore(),
        const WallpaperDocument(id: 'portrait', title: '已保存的竖版'));
    await tester.binding.setSurfaceSize(const Size(320, 560));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpAndSettle();
    final apply = find.text('设为待机壁纸');
    expect(apply.hitTestable(), findsOneWidget);
    expect(calls.map((call) => call.method),
        ['getCapabilities', 'getCapabilities']);
    await tester.tap(apply);
    await tester.pumpAndSettle();
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(calls, hasLength(2));
    await tester.tap(apply);
    await tester.pumpAndSettle();
    await tester.tap(find.text('应用'));
    await tester.pumpAndSettle();
    expect(calls.map((call) => call.method),
        ['getCapabilities', 'getCapabilities', 'applyStandbyWallpaper']);
    expect(calls.last.arguments, {'pngPath': artwork.path});
    expect(find.text('待机图片已写入，请在设备上关屏检查效果'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('landscape artwork can start a separate portrait draft',
      (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'getCapabilities');
      return {'isAoc8r1': true};
    });
    final store = _MemoryWallpaperStore();
    const original = WallpaperDocument(
        id: 'landscape',
        template: WallpaperTemplate.poster,
        title: '我的开机海报',
        subtitle: '海报副标题',
        landscape: true);
    await _openArtwork(tester, store, original);
    await store.saveDraft(original);
    expect(find.text('设为待机壁纸'), findsNothing);
    expect(find.text('导出 PNG'), findsOneWidget);
    expect(find.text('制作竖版待机壁纸').hitTestable(), findsOneWidget);
    await tester.tap(find.text('制作竖版待机壁纸'));
    await tester.pumpAndSettle();
    expect(find.widgetWithText(TextFormField, original.title), findsOneWidget);
    await tester.tap(find.text('保存草稿'));
    await tester.pumpAndSettle();
    final copy = store.items.singleWhere((doc) => doc.id != original.id);
    expect(copy.toJson(),
        {...original.toJson(), 'id': copy.id, 'landscape': false});
    expect(store.items, contains(original));
    expect(store.artworks.single.document, same(original));
  });

  testWidgets('capability lookup errors are visible and can be retried',
      (tester) async {
    var attempts = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'getCapabilities');
      if (++attempts == 2) throw PlatformException(code: 'READ_FAILED');
      return {'isAoc8r1': true};
    });
    await _openArtwork(tester, _MemoryWallpaperStore(),
        const WallpaperDocument(id: 'retry', title: '设备检查'));
    expect(find.text('无法检测待机壁纸支持'), findsOneWidget);
    expect(find.text('导出 PNG'), findsOneWidget);
    await tester.tap(find.text('重试'));
    await tester.pumpAndSettle();
    expect(attempts, 3);
    expect(find.text('设为待机壁纸').hitTestable(), findsOneWidget);
  });

  testWidgets('without the device bridge, the preview explains the limitation',
      (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'getCapabilities');
      throw MissingPluginException();
    });
    await _openArtwork(tester, _MemoryWallpaperStore(),
        const WallpaperDocument(id: 'unsupported', title: '未知设备作品'));
    expect(find.text('此设备不支持从工坊设置待机壁纸'), findsOneWidget);
    expect(find.text('设为待机壁纸'), findsNothing);
    expect(find.text('导出 PNG'), findsOneWidget);
  });

  testWidgets('the built-in catalog filters subjects and previews a photo',
      (tester) async {
    tester.view.physicalSize = const Size(360, 720);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      expect(call.method, 'getCapabilities');
      return {'isAoc8r1': true};
    });
    final store = _MemoryWallpaperStore();
    await tester
        .pumpWidget(MaterialApp(home: WallpaperWorkshopPage(store: store)));
    await tester.pumpAndSettle();
    await tester.tap(find.text('内置墨水屏壁纸'));
    await tester.runAsync(() async {
      await BuiltinWallpaper.load();
      await tester.pump();
    });
    await tester.pumpAndSettle();
    expect(find.text('潮汐银线'), findsOneWidget);
    await tester.tap(find.widgetWithText(ChoiceChip, '猫'));
    await tester.pumpAndSettle();
    expect(find.text('潮汐银线'), findsNothing);
    expect(calls, ['getCapabilities']);
    await tester.tap(find.text('窗边书猫'));
    await tester.pumpAndSettle();
    expect(find.text('1 / 3'), findsOneWidget);
    expect(find.text('设为待机壁纸').hitTestable(), findsOneWidget);
    expect(find.text('调整图片'), findsOneWidget);
    expect(calls, ['getCapabilities', 'getCapabilities']);
    await tester.tap(find.text('下一张'));
    await tester.pumpAndSettle();
    expect(find.text('2 / 3'), findsOneWidget);
    expect(find.text('石阶上的猫'), findsOneWidget);
    await tester.tap(find.text('上一张'));
    await tester.pumpAndSettle();
    expect(find.text('窗边书猫'), findsOneWidget);
    expect(store.artworks, isEmpty);
    expect(tester.takeException(), isNull);
  });

  testWidgets('local previews change the wallpaper action target on navigation',
      (tester) async {
    final applied = <Object?>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'getCapabilities') return {'isAoc8r1': true};
      expect(call.method, 'applyStandbyWallpaper');
      applied.add(call.arguments['pngPath']);
      return null;
    });
    final store = _MemoryWallpaperStore();
    store.artworks.addAll([
      for (var i = 1; i <= 2; i++)
        WallpaperArtwork(
          path: '/unused/artwork-$i.png',
          createdAt: DateTime(2026, 11, 19),
          document: WallpaperDocument(
              id: 'photo-$i',
              title: '作品 $i',
              template: WallpaperTemplate.photo),
        ),
    ]);
    await tester
        .pumpWidget(MaterialApp(home: WallpaperWorkshopPage(store: store)));
    await tester.pumpAndSettle();
    await tester.tap(find.text('本机作品'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('作品 1'));
    await tester.pumpAndSettle();
    expect(find.text('1 / 2'), findsOneWidget);
    await tester.tap(find.text('下一张'));
    await tester.pumpAndSettle();
    expect(find.text('作品 2'), findsOneWidget);
    expect(applied, isEmpty);
    await tester.tap(find.text('设为待机壁纸'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('应用'));
    await tester.pumpAndSettle();
    expect(applied, ['/unused/artwork-2.png']);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
      'rotation starts only after confirmation and stops without restoring',
      (tester) async {
    final calls = <String>[];
    var enabled = false;
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'getCapabilities') {
        return {'isAoc8r1': true, 'standbyRotationSupported': true};
      }
      if (call.method == 'startStandbyRotation') enabled = true;
      if (call.method == 'stopStandbyRotation') enabled = false;
      return {
        'enabled': enabled,
        'images': [
          {'path': '/unused/a.png', 'title': '作品甲', 'hash': 'a'},
          {'path': '/unused/b.png', 'title': '作品乙', 'hash': 'b'},
        ],
      };
    });
    await tester.pumpWidget(MaterialApp(
        home: WallpaperWorkshopPage(store: _MemoryWallpaperStore())));
    await tester.pumpAndSettle();
    await tester.tap(find.text('随机待机壁纸'));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(SwitchListTile));
    await tester.pumpAndSettle();
    expect(calls, isNot(contains('startStandbyRotation')));
    await tester.tap(find.text('开启'));
    await tester.pumpAndSettle();
    expect(calls, contains('startStandbyRotation'));
    expect(find.text('换一张'), findsOneWidget);
    await tester.tap(find.byType(SwitchListTile));
    await tester.pumpAndSettle();
    expect(calls, contains('stopStandbyRotation'));
    expect(calls, isNot(contains('restoreBeforeStandbyRotation')));
    expect(tester.takeException(), isNull);
  });
}
