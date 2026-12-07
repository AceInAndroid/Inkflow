import 'dart:convert';

import 'package:flutter/services.dart';

class BuiltinWallpaper {
  const BuiltinWallpaper(this.id, this.title, this.category);

  final String id;
  final String title;
  final String category;
  String get asset => 'assets/wallpapers/$id.png';

  static Future<List<BuiltinWallpaper>> load() async {
    final raw = await rootBundle.loadString('assets/wallpapers/catalog.json');
    return (jsonDecode(raw) as List).map((entry) {
      final item = entry as Map<String, dynamic>;
      final id = item['id'] as String;
      if (!RegExp(r'^[a-z0-9-]+$').hasMatch(id)) {
        throw const FormatException('无效的内置壁纸编号');
      }
      return BuiltinWallpaper(
          id, item['title'] as String, item['category'] as String);
    }).toList(growable: false);
  }
}
