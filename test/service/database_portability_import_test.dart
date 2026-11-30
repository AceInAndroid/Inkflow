import 'dart:convert';
import 'dart:io';

import 'package:anx_reader/dao/database.dart';
import 'package:anx_reader/service/database_portability.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

void main() {
  sqfliteFfiInit();
  late Directory root;
  late Directory cache;
  late Database local;
  late Database incoming;
  const opaque = ' { "future" : [null, {"raw":"保持\\nspacing"}] } ';

  Future<Database> create(String name) async {
    final db = await databaseFactoryFfi.openDatabase(p.join(root.path, name),
        options: OpenDatabaseOptions(singleInstance: false));
    await db.setVersion(22);
    for (final sql in [
      createBookSQL,
      createNoteSQL,
      createReadingTimeSQL,
      ...createReadingAgentSQL.split(';'),
    ]) {
      if (sql.trim().isNotEmpty) await db.execute(sql);
    }
    await db.insert('tb_books', {'title': name});
    return db;
  }

  setUp(() async {
    root = await Directory.systemTemp.createTemp("profile-import-quote'-");
    cache = await Directory(p.join(root.path, 'cache')).create();
    local = await create('local.db');
    incoming = await create('incoming.db');
  });
  tearDown(() async {
    await local.close();
    await incoming.close();
    await root.delete(recursive: true);
  });

  Future<void> profile(Database db, String key, String status,
      {String value = opaque, int updated = 200, int? until = 300}) async {
    await db.insert('tb_reader_profile_items', {
      'profile_key': key,
      'value_json': value,
      'status': status,
      'created_at': 100,
      'updated_at': updated,
      'rejected_until': until,
      'confidence': .6,
      'evidence_count': 3,
      'evidence_sessions_json': '["PRIVATE_WITNESS", "second", "third"]',
    });
  }

  Future<void> action(String id,
      {String type = 'goal', String? before, String? after}) async {
    await incoming.insert('tb_agent_actions', {
      'id': id,
      'action_type': type,
      'target_id': 'future',
      'book_id': 1,
      'before_snapshot': before,
      'after_snapshot': after,
      'after_hash': 'opaque-hash',
      'status': 'applied',
      'session_id': 'session-$id',
      'created_at': 100,
      'expires_at': 300,
    });
  }

  Future<File> prepare() => DatabasePortability.createImportSnapshot(
      source: incoming,
      local: local,
      factory: databaseFactoryFfi,
      cacheDirectory: cache);

  Future<List<Map<String, Object?>>> decisions(File copy) async {
    final db = await databaseFactoryFfi.openDatabase(copy.path,
        options: OpenDatabaseOptions(singleInstance: false));
    try {
      return await db.query('tb_reader_profile_items', orderBy: 'profile_key');
    } finally {
      await db.close();
    }
  }

  Future<void> refuses({Matcher? error}) async {
    final localBytes = await File(local.path).readAsBytes();
    final remoteBytes = await File(incoming.path).readAsBytes();
    final localRows = await local.query('tb_reader_profile_items');
    await expectLater(prepare(), throwsA(error ?? isA<FormatException>()));
    expect(await File(local.path).readAsBytes(), localBytes);
    expect(await File(incoming.path).readAsBytes(), remoteBytes);
    expect(await local.query('tb_reader_profile_items'), localRows);
    expect(await cache.list().toList(), isEmpty);
  }

  test('absence and incoming candidates preserve opaque local decisions only',
      () async {
    await profile(local, 'absent', 'rejected', until: 250);
    await profile(local, 'candidate', 'confirmed');
    await profile(local, 'private-local', 'candidate', value: 'PRIVATE_LOCAL');
    await profile(incoming, 'candidate', 'candidate',
        value: 'PRIVATE_REMOTE', updated: 250);
    await profile(incoming, 'new', 'confirmed',
        value: 'even invalid JSON is opaque');
    await incoming.execute('CREATE TABLE future_artifact (payload TEXT)');
    await incoming
        .insert('future_artifact', {'payload': 'future opaque artifact'});
    final localBytes = await File(local.path).readAsBytes();
    final remoteBytes = await File(incoming.path).readAsBytes();
    final copy = await prepare();
    final rows = await decisions(copy);
    expect(rows.map((r) => r['profile_key']), ['absent', 'candidate', 'new']);
    expect(rows.first['value_json'], opaque);
    expect(rows.first['rejected_until'], 250); // Already expired; do not renew.
    expect(rows.last['value_json'], 'even invalid JSON is opaque');
    for (final row in rows) {
      expect(row['created_at'], 100);
      expect(row['updated_at'], 200);
      expect(row['evidence_count'], 0);
      expect(row['evidence_sessions_json'], '[]');
      expect(row['confidence'], row['status'] == 'confirmed' ? 1.0 : 0.0);
    }
    final db = await databaseFactoryFfi.openDatabase(copy.path,
        options: OpenDatabaseOptions(singleInstance: false));
    expect(await db.query('future_artifact'),
        await incoming.query('future_artifact'));
    expect(await db.query('tb_books'), await incoming.query('tb_books'));
    await db.execute('BEGIN EXCLUSIVE');
    await db.execute('ROLLBACK');
    await db.close();
    final bytes = utf8.decode(await copy.readAsBytes(), allowMalformed: true);
    for (final secret in [
      'PRIVATE_LOCAL',
      'PRIVATE_REMOTE',
      'PRIVATE_WITNESS'
    ]) {
      expect(bytes, isNot(contains(secret)));
    }
    expect(await File(local.path).readAsBytes(), localBytes);
    expect(await File(incoming.path).readAsBytes(), remoteBytes);
    // Repeated imports preserve the exact decision payload and clocks.
    final second = await prepare();
    expect(await decisions(second), rows);
    await second.delete();
    await copy.delete();
  });

  for (final localStatus in ['confirmed', 'rejected']) {
    for (final remoteStatus in ['confirmed', 'rejected']) {
      for (final remoteClock in [199, 200, 201]) {
        test('merge $localStatus/200 vs $remoteStatus/$remoteClock', () async {
          await profile(local, 'future.key', localStatus,
              value: ' local payload ');
          await profile(incoming, 'future.key', remoteStatus,
              value: ' remote payload ', updated: remoteClock);
          final localWins = remoteClock < 200 ||
              (remoteClock == 200 &&
                  (localStatus == remoteStatus || localStatus == 'rejected'));
          final copy = await prepare();
          final row = (await decisions(copy)).single;
          expect(row['value_json'],
              localWins ? ' local payload ' : ' remote payload ');
          expect(row['status'], localWins ? localStatus : remoteStatus);
          expect(row['updated_at'], localWins ? 200 : remoteClock);
          await copy.delete();
        });
      }
    }
  }

  test('drops whole incoming profile journals on either snapshot side',
      () async {
    await profile(local, 'kept', 'confirmed');
    await action('direct', type: 'profile', before: '{', after: 'not JSON');
    await action('before', before: '{"nested":[{"PROFILE_KEY":"private"}]}');
    await action('after',
        after:
            '{"nativeReadingVersion":1,"scopes":[{"table":"tb_reader_profile_items","key":"profile_key","value":"x","rows":[]}]}');
    await action('keep', before: ' { "future" : true } ');
    final retained =
        await incoming.query('tb_agent_actions', where: "id = 'keep'");
    final copy = await prepare();
    final db = await databaseFactoryFfi.openDatabase(copy.path,
        options: OpenDatabaseOptions(singleInstance: false));
    expect(await db.query('tb_agent_actions'), retained);
    await db.close();
    expect(utf8.decode(await copy.readAsBytes(), allowMalformed: true),
        isNot(contains('session-direct')));
    await copy.delete();
  });

  test('late ambiguous journal rolls back staging and preserves both sources',
      () async {
    await profile(local, 'winner', 'rejected');
    await profile(incoming, 'winner', 'candidate', value: 'PRIVATE_REMOTE');
    await action('late', before: '{"id":1,"id":2}');
    await refuses();
  });

  final invalidRows = <Map<String, Object?>>[
    {'created_at': -1},
    {'updated_at': 99},
    {'updated_at': 200.5},
    {'rejected_until': 200},
    {'rejected_until': null},
    {'rejected_until': 'bad'},
    {'value_json': null},
    {'profile_key': null},
    {'status': 'future.status'},
  ];
  for (var i = 0; i < invalidRows.length; i++) {
    test('rejects malformed losing inbound decision $i', () async {
      await profile(local, 'key', 'rejected', updated: 250);
      await profile(incoming, 'key', 'rejected');
      // Simulate a legacy database with missing/weaker constraints.
      await incoming.rawQuery('PRAGMA ignore_check_constraints=ON');
      for (final entry in invalidRows[i].entries) {
        if (entry.key == 'value_json') {
          // SQLite TEXT affinity allows BLOB despite NOT NULL.
          await incoming
              .execute("UPDATE tb_reader_profile_items SET value_json = X'00'");
        } else {
          await incoming
              .update('tb_reader_profile_items', {entry.key: entry.value});
        }
      }
      await refuses();
    });
  }

  test('validates discarded incoming candidate clocks', () async {
    await profile(incoming, 'candidate', 'candidate');
    await incoming.update('tb_reader_profile_items', {'updated_at': -1});
    await refuses();
  });
  test('malformed local decision is never silently dropped', () async {
    await profile(local, 'key', 'rejected', until: null);
    await refuses();
  });
  test('local candidate witnesses are not parsed', () async {
    await profile(local, 'candidate', 'candidate');
    await local
        .update('tb_reader_profile_items', {'evidence_sessions_json': '{'});
    final copy = await prepare();
    expect(await decisions(copy), isEmpty);
    await copy.delete();
  });
  test('minimal v22 remains compatible when no local decision exists',
      () async {
    await incoming.execute('DROP TABLE tb_reader_profile_items');
    await incoming.execute('DROP TABLE tb_agent_actions');
    final copy = await prepare();
    await copy.delete();
  });
  test('missing incoming table cannot erase a local decision', () async {
    await profile(local, 'key', 'confirmed');
    await incoming.execute('DROP TABLE tb_reader_profile_items');
    await refuses();
  });
  for (final version in [0, 21, 23]) {
    test('unsupported incoming v$version fails before replacement', () async {
      await incoming.setVersion(version);
      await refuses();
    });
  }
  for (final sql in [
    'ALTER TABLE tb_reader_profile_items ADD COLUMN hidden_evidence TEXT',
    "CREATE TRIGGER leak AFTER DELETE ON tb_reader_profile_items BEGIN UPDATE tb_books SET title = 'leak'; END",
    "CREATE TRIGGER leak AFTER DELETE ON tb_agent_actions BEGIN UPDATE tb_books SET title = 'leak'; END",
  ]) {
    test('refuses incompatible inbound schema: $sql', () async {
      await incoming.execute(sql);
      await refuses();
    });
  }

  for (final policy in ['REPLACE', 'IGNORE']) {
    test('schema UNIQUE ON CONFLICT $policy cannot evict local winners',
        () async {
      await profile(local, 'one', 'confirmed', value: 'same opaque value');
      await profile(local, 'two', 'rejected', value: 'same opaque value');
      final ddl = (await incoming.rawQuery(
              "SELECT sql FROM sqlite_master WHERE name = 'tb_reader_profile_items'"))
          .single['sql'] as String;
      await incoming.execute('DROP TABLE tb_reader_profile_items');
      await incoming.execute(ddl.replaceFirst('value_json TEXT NOT NULL',
          'value_json TEXT NOT NULL UNIQUE ON CONFLICT $policy'));
      await refuses();
    });
  }
  test('imported NOCASE key cannot coalesce distinct local decisions',
      () async {
    await profile(local, 'Key', 'confirmed');
    await profile(local, 'key', 'rejected');
    final ddl = (await incoming.rawQuery(
            "SELECT sql FROM sqlite_master WHERE name = 'tb_reader_profile_items'"))
        .single['sql'] as String;
    await incoming.execute('DROP TABLE tb_reader_profile_items');
    await incoming.execute(ddl.replaceFirst('profile_key TEXT PRIMARY KEY',
        'profile_key TEXT COLLATE NOCASE PRIMARY KEY ON CONFLICT REPLACE'));
    await refuses(error: isA<DatabaseException>());
  });
  test('both WAL sources retain exact committed bytes and local decisions',
      () async {
    for (final db in [local, incoming]) {
      await db.rawQuery('PRAGMA journal_mode=WAL');
      await db.rawQuery('PRAGMA wal_autocheckpoint=0');
    }
    await profile(local, 'local-wal', 'rejected');
    await profile(incoming, 'remote-wal', 'confirmed');
    final bytes = <String, List<int>>{};
    for (final db in [local, incoming]) {
      for (final suffix in ['', '-wal']) {
        bytes['${db.path}$suffix'] =
            await File('${db.path}$suffix').readAsBytes();
      }
    }
    final copy = await prepare();
    expect((await decisions(copy)).map((r) => r['profile_key']),
        ['local-wal', 'remote-wal']);
    for (final entry in bytes.entries) {
      expect(await File(entry.key).readAsBytes(), entry.value);
    }
    for (final suffix in ['-wal', '-shm', '-journal']) {
      expect(await File('${copy.path}$suffix').exists(), isFalse);
    }
    await copy.delete();
  });

  for (final policy in ['REPLACE', 'IGNORE']) {
    test(
        'unique evidence constraint $policy fails before normalization can lose decisions',
        () async {
      final ddl = (await incoming.rawQuery(
              "SELECT sql FROM sqlite_master WHERE name = 'tb_reader_profile_items'"))
          .single['sql'] as String;
      await incoming.execute('DROP TABLE tb_reader_profile_items');
      await incoming.execute(ddl.replaceFirst('evidence_count INTEGER NOT NULL',
          'evidence_count INTEGER NOT NULL UNIQUE ON CONFLICT $policy'));
      await profile(incoming, 'one', 'confirmed');
      await incoming.update('tb_reader_profile_items', {'evidence_count': 2});
      await profile(incoming, 'two', 'rejected');
      await refuses();
    });
  }

  test('same database cannot be imported over itself', () async {
    await expectLater(
        DatabasePortability.createImportSnapshot(
            source: local,
            local: local,
            factory: databaseFactoryFfi,
            cacheDirectory: cache),
        throwsA(isA<FormatException>()));
  });
}
