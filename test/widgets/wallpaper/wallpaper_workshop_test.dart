import 'dart:io';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/page/wallpaper/wallpaper_workshop_page.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

class _MemoryWallpaperStore extends WallpaperStore {
  _MemoryWallpaperStore() : super(Directory('/unused'));
  final items = <WallpaperDocument>[];
  @override
  Future<List<WallpaperDocument>> drafts() async => items;
  @override
  Future<List<WallpaperArtwork>> gallery() async => [];
  @override
  Future<void> saveDraft(WallpaperDocument document) async {
    items.removeWhere((item) => item.id == document.id);
    items.add(document);
  }
}

void main() {
  testWidgets('editing text then changing layout preserves the entered draft',
      (tester) async {
    final store = _MemoryWallpaperStore();
    await tester
        .pumpWidget(MaterialApp(home: WallpaperWorkshopPage(store: store)));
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
}
