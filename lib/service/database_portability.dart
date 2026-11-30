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
    return _createSnapshot(
        source: source, factory: factory, cacheDirectory: cacheDirectory);
  }

  /// Prepare an inbound full snapshot before replacing any live file. Local
  /// decisions are read without witnesses. Legacy Flutter profile writes use
  /// DAO transactions, which do not gate this file replacement: a decision
  /// committed after capture can still be lost. See flutter-portable-profile-import.md.
  static Future<File> createImportSnapshot({
    required Database source,
    required Database local,
    required DatabaseFactory factory,
    required Directory cacheDirectory,
    Future<void> Function(String path)? migrateStagedDatabase,
  }) async {
    if (await File(source.path).resolveSymbolicLinks() ==
        await File(local.path).resolveSymbolicLinks()) {
      throw const FormatException('Import requires a separate staged database');
    }
    final decisions = await _readDecisions(local, localOnly: true);
    return _createSnapshot(
        source: source,
        factory: factory,
        cacheDirectory: cacheDirectory,
        localDecisions: decisions ?? {},
        migrateStagedDatabase: migrateStagedDatabase);
  }

  static Future<File> _createSnapshot({
    required Database source,
    required DatabaseFactory factory,
    required Directory cacheDirectory,
    Map<String, Map<String, Object?>>? localDecisions,
    Future<void> Function(String path)? migrateStagedDatabase,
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
      var db = await factory.openDatabase(copy.path,
          options: OpenDatabaseOptions(singleInstance: false));
      try {
        if (migrateStagedDatabase != null && await db.getVersion() != 22) {
          await _validateLegacyImport(db);
          await db.close();
          await migrateStagedDatabase(copy.path);
          db = await factory.openDatabase(copy.path,
              options: OpenDatabaseOptions(singleInstance: false));
        }
        await _sanitize(db, localDecisions: localDecisions);
      } finally {
        if (db.isOpen) await db.close();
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

  static const _actionColumns = {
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
  };

  static const _profileColumns = {
    'profile_key': ('TEXT', 0, 1),
    'value_json': ('TEXT', 1, 0),
    'status': ('TEXT', 1, 0),
    'confidence': ('REAL', 1, 0),
    'evidence_count': ('INTEGER', 1, 0),
    'evidence_sessions_json': ('TEXT', 1, 0),
    'rejected_until': ('INTEGER', 0, 0),
    'created_at': ('INTEGER', 1, 0),
    'updated_at': ('INTEGER', 1, 0),
  };

  static Future<Map<String, Map<String, Object?>>?> _readDecisions(Database db,
      {bool localOnly = false}) async {
    if (await db.getVersion() != 22) {
      throw const FormatException('Unsupported portable database version');
    }
    if (!await _validateTable(db, 'tb_reader_profile_items', _profileColumns)) {
      return null;
    }
    final rows = await db.query('tb_reader_profile_items',
        columns: [
          'profile_key',
          'value_json',
          'status',
          'created_at',
          'updated_at',
          'rejected_until'
        ],
        where: localOnly
            ? "status COLLATE BINARY IN ('confirmed', 'rejected')"
            : null);
    final decisions = <String, Map<String, Object?>>{};
    for (final row in rows) {
      final status = row['status'];
      final created = row['created_at'];
      final updated = row['updated_at'];
      final until = row['rejected_until'];
      if (row['profile_key'] is! String ||
          row['value_json'] is! String ||
          !{'candidate', 'confirmed', 'rejected'}.contains(status) ||
          created is! int ||
          created < 0 ||
          updated is! int ||
          updated < created ||
          (until != null && (until is! int || until < 0)) ||
          (status == 'rejected' && (until is! int || until <= updated))) {
        throw const FormatException('Incompatible portable profile decision');
      }
      if (status == 'candidate') continue;
      final key = row['profile_key'] as String;
      if (decisions.containsKey(key)) {
        throw const FormatException('Duplicate portable profile key');
      }
      decisions[key] = {
        ...row,
        'confidence': status == 'confirmed' ? 1.0 : 0.0,
        'evidence_count': 0,
        'evidence_sessions_json': '[]',
      };
    }
    return decisions;
  }

  /// Check before upgrades can rebuild tables or decode/rewrite action JSON.
  static Future<void> _validateLegacyImport(Database db) async {
    final version = await db.getVersion();
    if (version < 1 || version > 21) {
      throw const FormatException('Unsupported legacy database version');
    }
    for (final table in [
      'tb_books',
      'tb_notes',
      'tb_reading_time',
      'tb_themes',
      'tb_styles'
    ]) {
      if (!await _hasTable(db, table)) {
        throw FormatException('Missing legacy database table: $table');
      }
    }
    // Historical app schemas have no triggers. Migration must not execute
    // imported trigger code, including triggers on non-profile tables.
    if ((await db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'trigger' LIMIT 1"))
        .isNotEmpty) {
      throw const FormatException('Unsupported legacy database trigger');
    }
    final profiles =
        await _validateTable(db, 'tb_reader_profile_items', _profileColumns);
    final actions =
        await _validateTable(db, 'tb_agent_actions', _actionColumns);
    if (profiles != (version >= 16) || actions != (version >= 16)) {
      throw const FormatException('Ambiguous legacy privacy schema');
    }
    if (actions) {
      await db.execute('PRAGMA secure_delete=ON');
      await db.transaction(_sanitizeActions);
    }
  }

  static Future<void> _sanitize(Database db,
      {Map<String, Map<String, Object?>>? localDecisions}) async {
    if (await db.getVersion() != 22) {
      throw const FormatException('Unsupported portable database version');
    }
    for (final table in ['tb_books', 'tb_notes', 'tb_reading_time']) {
      if (!await _hasTable(db, table)) {
        throw FormatException('Missing portable database table: $table');
      }
    }
    final profiles =
        await _validateTable(db, 'tb_reader_profile_items', _profileColumns);
    final incoming = localDecisions == null ? null : await _readDecisions(db);
    if (!profiles && localDecisions != null && localDecisions.isNotEmpty) {
      throw const FormatException(
          'Import lacks table for local profile decisions');
    }
    final actions =
        await _validateTable(db, 'tb_agent_actions', _actionColumns);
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
        for (final decision
            in localDecisions?.values ?? const <Map<String, Object?>>[]) {
          final remote = incoming?[decision['profile_key']];
          final updated = decision['updated_at'] as int;
          if (remote != null &&
              ((remote['updated_at'] as int) > updated ||
                  (remote['updated_at'] == updated &&
                      remote['status'] != decision['status'] &&
                      decision['status'] != 'rejected'))) {
            continue;
          }
          // BINARY matching and explicit ABORT prevent imported collations or
          // schema-level REPLACE/IGNORE constraints from evicting another key.
          await txn.delete('tb_reader_profile_items',
              where: 'profile_key = ? COLLATE BINARY',
              whereArgs: [decision['profile_key']]);
          await txn.insert('tb_reader_profile_items', decision,
              conflictAlgorithm: ConflictAlgorithm.abort);
        }
      }
      if (actions) {
        await _sanitizeActions(txn);
      }
    });
    await db.execute('VACUUM');
    final integrity = await db.rawQuery('PRAGMA integrity_check');
    if (integrity.length != 1 || integrity.single.values.single != 'ok') {
      throw const FormatException('Portable database is corrupt');
    }
  }

  static Future<void> _sanitizeActions(DatabaseExecutor txn) async {
    // Page the journal so a large library does not load every snapshot at
    // once. Inspect both sides before retaining an opaque action unchanged.
    var offset = 0;
    while (true) {
      final rows = await txn.query('tb_agent_actions',
          columns: ['id', 'action_type', 'before_snapshot', 'after_snapshot'],
          orderBy: 'id',
          limit: 32,
          offset: offset);
      if (rows.isEmpty) break;
      var retained = 0;
      for (final row in rows) {
        if (row['id'] is! String || row['action_type'] is! String) {
          throw const FormatException('Incompatible action identity');
        }
        var remove = (row['action_type'] as String).toLowerCase() == 'profile';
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
    // Imported UNIQUE ... ON CONFLICT REPLACE/IGNORE can silently drop rows
    // even during evidence normalization, before any local winner is inserted.
    final indexes = await db.rawQuery('PRAGMA index_list($table)');
    if (indexes
        .any((index) => index['unique'] == 1 && index['origin'] != 'pk')) {
      throw const FormatException(
          'Unsupported privacy table unique constraint');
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
