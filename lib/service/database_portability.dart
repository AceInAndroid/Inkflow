import 'dart:convert';
import 'dart:io';

import 'package:path/path.dart' as p;
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

/// Transport-only v22 projection. Never sanitizes the source or decodes opaque
/// profile values. The caller owns deletion of the returned, closed file.
class DatabasePortability {
  static Future<File> createSnapshot({
    required Database source,
    required DatabaseFactory factory,
    required Directory cacheDirectory,
  }) async {
    final stage = await cacheDirectory.createTemp('portable-db-');
    final copy = File(p.join(stage.path, 'app_database.db'));
    final output =
        File(p.join(cacheDirectory.path, '${p.basename(stage.path)}.db'));
    try {
      // SQLite takes a consistent read snapshot, including committed WAL frames.
      // A checkpoint followed by raw copy has a writer race; unsupported SQLite
      // versions (<3.27, including some Android <=28 builds) fail closed.
      final escaped = copy.path.replaceAll("'", "''");
      await source.execute("VACUUM INTO '$escaped'");
      final db = await factory.openDatabase(copy.path,
          options: OpenDatabaseOptions(singleInstance: false));
      try {
        await _sanitize(db);
      } finally {
        await db.close();
      }
      for (final suffix in ['-wal', '-shm', '-journal']) {
        final companion = File('${copy.path}$suffix');
        if (await companion.exists()) {
          if (await companion.length() != 0) {
            throw const FormatException(
                'Portable database journal is not closed');
          }
          await companion.delete();
        }
      }
      await copy.rename(output.path);
      await stage.delete(recursive: true);
      return output;
    } catch (_) {
      if (await output.exists()) await output.delete();
      if (await stage.exists()) await stage.delete(recursive: true);
      rethrow;
    }
  }

  static Future<void> _sanitize(Database db) async {
    if (await db.getVersion() != 22) {
      throw const FormatException('Unsupported portable database version');
    }
    for (final table in ['tb_books', 'tb_notes', 'tb_reading_time']) {
      if (!await _hasTable(db, table)) {
        throw FormatException('Missing portable database table: $table');
      }
    }
    final profiles = await _validateTable(db, 'tb_reader_profile_items', {
      'profile_key': ('TEXT', 0, 1),
      'value_json': ('TEXT', 1, 0),
      'status': ('TEXT', 1, 0),
      'confidence': ('REAL', 1, 0),
      'evidence_count': ('INTEGER', 1, 0),
      'evidence_sessions_json': ('TEXT', 1, 0),
      'rejected_until': ('INTEGER', 0, 0),
      'created_at': ('INTEGER', 1, 0),
      'updated_at': ('INTEGER', 1, 0),
    });
    final actions = await _validateTable(db, 'tb_agent_actions', {
      'id': ('TEXT', 0, 1),
      'action_type': ('TEXT', 1, 0),
      'target_id': ('TEXT', 1, 0),
      'book_id': ('INTEGER', 0, 0),
      'before_snapshot': ('TEXT', 0, 0),
      'after_snapshot': ('TEXT', 0, 0),
      'after_hash': ('TEXT', 1, 0),
      'status': ('TEXT', 1, 0),
      'session_id': ('TEXT', 1, 0),
      'created_at': ('INTEGER', 1, 0),
      'expires_at': ('INTEGER', 1, 0),
      'undone_at': ('INTEGER', 0, 0),
    });
    final mode = await db.rawQuery('PRAGMA journal_mode=DELETE');
    final secure = await db.rawQuery('PRAGMA secure_delete=ON');
    if (mode.single.values.single != 'delete' ||
        secure.single.values.single != 1) {
      throw const FormatException('Cannot erase private snapshot data');
    }
    await db.transaction((txn) async {
      if (profiles) {
        final invalid =
            await txn.rawQuery('''SELECT 1 FROM tb_reader_profile_items
          WHERE typeof(profile_key) != 'text' OR typeof(value_json) != 'text'
          OR typeof(status) != 'text'
          OR status NOT IN ('candidate', 'confirmed', 'rejected') LIMIT 1''');
        if (invalid.isNotEmpty) {
          throw const FormatException('Incompatible profile decision');
        }
        await txn.delete('tb_reader_profile_items',
            where: "status = 'candidate'");
        await txn
            .execute('''UPDATE tb_reader_profile_items SET evidence_count = 0,
          evidence_sessions_json = '[]',
          confidence = CASE status WHEN 'confirmed' THEN 1 ELSE 0 END''');
      }
      if (actions) {
        // Page the journal so a large library does not load every snapshot at
        // once. Inspect both sides before retaining an opaque action unchanged.
        var offset = 0;
        while (true) {
          final rows = await txn.query('tb_agent_actions',
              columns: [
                'id',
                'action_type',
                'before_snapshot',
                'after_snapshot'
              ],
              orderBy: 'id',
              limit: 32,
              offset: offset);
          if (rows.isEmpty) break;
          var retained = 0;
          for (final row in rows) {
            if (row['id'] is! String || row['action_type'] is! String) {
              throw const FormatException('Incompatible action identity');
            }
            var remove =
                (row['action_type'] as String).toLowerCase() == 'profile';
            if (!remove) {
              final before = _containsProfile(row['before_snapshot']);
              final after = _containsProfile(row['after_snapshot']);
              remove = before || after;
            }
            if (remove) {
              // Origin session, hashes, and both undo snapshots leave together.
              await txn.delete('tb_agent_actions',
                  where: 'id = ?', whereArgs: [row['id']]);
            } else {
              retained++;
            }
          }
          offset += retained;
        }
      }
    });
    await db.execute('VACUUM');
    final integrity = await db.rawQuery('PRAGMA integrity_check');
    if (integrity.length != 1 || integrity.single.values.single != 'ok') {
      throw const FormatException('Portable database is corrupt');
    }
  }

  static Future<bool> _hasTable(Database db, String name) async {
    final rows = await db.rawQuery(
        'SELECT type FROM sqlite_master WHERE name = ? COLLATE NOCASE', [name]);
    if (rows.isEmpty) return false;
    if (rows.length != 1 || rows.single['type'] != 'table') {
      throw FormatException('Incompatible portable database table: $name');
    }
    return true;
  }

  static Future<bool> _validateTable(Database db, String table,
      Map<String, (String, int, int)> expected) async {
    if (!await _hasTable(db, table)) return false;
    final columns = await db.rawQuery('PRAGMA table_xinfo($table)');
    if (columns.length != expected.length ||
        columns.any((c) =>
            c['hidden'] != 0 ||
            expected[c['name']] !=
                ((c['type'] as String).toUpperCase(), c['notnull'], c['pk']))) {
      throw FormatException('Incompatible privacy table layout: $table');
    }
    final triggers = await db.rawQuery('''SELECT 1 FROM sqlite_master
      WHERE type = 'trigger' AND tbl_name = ? COLLATE NOCASE''', [table]);
    if (triggers.isNotEmpty) {
      throw const FormatException('Unsupported privacy table trigger');
    }
    return true;
  }

  static bool _containsProfile(Object? raw) {
    if (raw == null) return false;
    if (raw is! String || raw.length > 4 * 1024 * 1024) {
      throw const FormatException('Action snapshot exceeds inspection limit');
    }
    final value = _SnapshotJson(raw).parse();
    if (value == null) return false;
    if (value is! Map<String, Object?>) {
      throw const FormatException('Action snapshot must be an object');
    }
    return _inspect(value);
  }

  static bool _inspect(Object? value) {
    if (value is Map<String, Object?>) {
      if (value.containsKey('nativeReadingVersion') ||
          value.containsKey('scopes')) {
        _validateScopes(value);
      }
      var profile =
          value.keys.any((key) => key.toLowerCase() == 'profile_key') ||
              (value['table'] is String &&
                  (value['table'] as String).toLowerCase() ==
                      'tb_reader_profile_items');
      for (final nested in value.values) {
        // Do not short-circuit: an unrelated ambiguous layout must fail closed.
        profile = _inspect(nested) || profile;
      }
      return profile;
    }
    if (value is List) {
      var profile = false;
      for (final nested in value) {
        profile = _inspect(nested) || profile;
      }
      return profile;
    }
    return false;
  }

  static void _validateScopes(Map<String, Object?> value) {
    if (value['nativeReadingVersion'] is! int ||
        value['nativeReadingVersion'] != 1 ||
        value['scopes'] is! List) {
      throw const FormatException('Unsupported native action snapshot');
    }
    for (final scope in value['scopes'] as List) {
      if (scope is! Map<String, Object?> ||
          scope.keys.any((key) =>
              !{'table', 'key', 'value', 'rows', 'restore'}.contains(key)) ||
          ['table', 'key', 'value'].any((key) => scope[key] is! String) ||
          !RegExp(r'^[A-Za-z_][A-Za-z0-9_]*$')
              .hasMatch(scope['table'] as String) ||
          !RegExp(r'^[A-Za-z_][A-Za-z0-9_]*$')
              .hasMatch(scope['key'] as String) ||
          (scope.containsKey('restore') && scope['restore'] is! bool) ||
          scope['rows'] is! List ||
          (scope['rows'] as List).any((row) => row is! Map<String, Object?>)) {
        throw const FormatException('Incompatible native snapshot scope');
      }
    }
  }
}

/// jsonDecode silently keeps the last duplicate key. Validate while parsing so
/// escaped duplicate names, trailing input and excessive nesting cannot hide a
/// profile witness. Strings alone use Dart's strict JSON string decoder.
class _SnapshotJson {
  _SnapshotJson(this.raw);
  final String raw;
  int offset = 0;
  static final _primitive = RegExp(
      r'true|false|null|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?');

  Object? parse() {
    final result = _value(0);
    _space();
    if (offset != raw.length) _invalid();
    return result;
  }

  void _space() {
    while (offset < raw.length &&
        [32, 9, 10, 13].contains(raw.codeUnitAt(offset))) {
      offset++;
    }
  }

  bool _take(String token) {
    _space();
    if (!raw.startsWith(token, offset)) return false;
    offset += token.length;
    return true;
  }

  Object? _value(int depth) {
    if (depth > 64) _invalid();
    _space();
    if (_take('{')) {
      final result = <String, Object?>{};
      if (_take('}')) return result;
      do {
        final key = _string();
        if (result.containsKey(key) || !_take(':')) _invalid();
        result[key] = _value(depth + 1);
        if (_take('}')) return result;
      } while (_take(','));
      _invalid();
    }
    if (_take('[')) {
      final result = <Object?>[];
      if (_take(']')) return result;
      do {
        result.add(_value(depth + 1));
        if (_take(']')) return result;
      } while (_take(','));
      _invalid();
    }
    if (raw.startsWith('"', offset)) return _string();
    final match = _primitive.matchAsPrefix(raw, offset);
    if (match == null) _invalid();
    offset = match.end;
    final result = jsonDecode(match.group(0)!);
    if (result is num && !result.isFinite) _invalid();
    return result;
  }

  String _string() {
    _space();
    final start = offset;
    if (!_take('"')) _invalid();
    while (offset < raw.length) {
      final char = raw.codeUnitAt(offset++);
      if (char == 34) return jsonDecode(raw.substring(start, offset)) as String;
      if (char == 92) offset++;
    }
    _invalid();
  }

  Never _invalid() => throw const FormatException('Ambiguous action snapshot');
}
