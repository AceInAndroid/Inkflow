import 'dart:convert';
import 'dart:io';

import 'package:anx_reader/dao/database.dart';
import 'package:anx_reader/page/settings_page/sync.dart';
import 'package:anx_reader/service/database_portability.dart';
import 'package:anx_reader/utils/get_path/get_base_path.dart';
import 'package:archive/archive_io.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  sqfliteFfiInit();
  late Directory root;
  late Directory cache;
  late Database source;

  setUp(() async {
    root = await Directory.systemTemp.createTemp("portable-test-quote'-");
    cache = await Directory(p.join(root.path, 'cache')).create();
    source = await databaseFactoryFfi.openDatabase(
        p.join(root.path, 'source.db'),
        options: OpenDatabaseOptions(singleInstance: false));
    await source.setVersion(22);
    for (final sql in [
      createBookSQL,
      createNoteSQL,
      createReadingTimeSQL,
      ...createReadingAgentSQL.split(';'),
    ]) {
      if (sql.trim().isNotEmpty) await source.execute(sql);
    }
    await source.insert('tb_books', {'title': 'Keep book'});
  });

  tearDown(() async {
    await DBHelper.close();
    await source.close();
    documentPath = '';
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('plugins.flutter.io/path_provider'), null);
    await root.delete(recursive: true);
  });

  Future<File> snapshot({Database? from}) => DatabasePortability.createSnapshot(
      source: from ?? source,
      factory: databaseFactoryFfi,
      cacheDirectory: cache);

  Future<Database> openCopy(File copy) =>
      databaseFactoryFfi.openDatabase(copy.path,
          options: OpenDatabaseOptions(singleInstance: false));

  Future<void> profile(String key, String status,
      {String value = '{}',
      String session = 'PRIVATE_EVIDENCE',
      int? expiry}) async {
    await source.insert('tb_reader_profile_items', {
      'profile_key': key,
      'value_json': value,
      'status': status,
      'confidence': 0.6,
      'evidence_count': 3,
      'evidence_sessions_json': jsonEncode([session, 'second', 'third']),
      'rejected_until': expiry,
      'created_at': 123,
      'updated_at': 456,
    });
  }

  Future<void> action(String id,
      {String type = 'goal',
      String? before,
      String? after,
      String session = 'unrelated-session',
      String status = 'applied'}) async {
    await source.insert('tb_agent_actions', {
      'id': id,
      'action_type': type,
      'target_id': 'future.target',
      'book_id': 1,
      'before_snapshot': before,
      'after_snapshot': after,
      'after_hash': 'untouched-hash-$id',
      'status': status,
      'session_id': session,
      'created_at': 12,
      'expires_at': 34,
      'undone_at': 56,
    });
  }

  String scopes(String table, String key, {List<Object?> rows = const []}) =>
      jsonEncode({
        'nativeReadingVersion': 1,
        'scopes': [
          {'table': table, 'key': key, 'value': 'future.key', 'rows': rows}
        ]
      });

  Future<void> refuses() async {
    final before = await File(source.path).readAsBytes();
    final rows = await source.query('tb_reader_profile_items');
    await expectLater(snapshot(), throwsA(isA<FormatException>()));
    expect(await File(source.path).readAsBytes(), before);
    expect(await source.query('tb_reader_profile_items'), rows);
    expect(await cache.list().toList(), isEmpty);
  }

  test(
      'preserves opaque decisions, expiry and timestamps; erases private bytes',
      () async {
    const opaque =
        ' { "future.value" : [1, {"unknown":true}], "text":"keep spacing" } ';
    final secrets = [
      'PRIVATE_CANDIDATE_827',
      'PRIVATE_CONFIRMED_827',
      'PRIVATE_REJECTED_827',
      'PRIVATE_FREE_PAGE_827'
    ];
    await source.rawQuery('PRAGMA secure_delete=OFF');
    await profile('future.candidate', 'candidate', value: secrets[0] * 2000);
    await profile('future.confirmed', 'confirmed',
        value: opaque, session: secrets[1], expiry: 777);
    await profile('future.rejected', 'rejected',
        value: opaque, session: secrets[2], expiry: 888);
    await profile('deleted', 'candidate', value: secrets[3] * 2000);
    await source.delete('tb_reader_profile_items',
        where: "profile_key = 'deleted'");
    await source.execute('CREATE TABLE unknown_artifact (payload TEXT)');
    await source
        .insert('unknown_artifact', {'payload': 'future opaque artifact'});
    final original = await File(source.path).readAsBytes();
    final local = await source.query('tb_reader_profile_items');
    for (final secret in secrets) {
      expect(latin1.decode(original), contains(secret));
    }
    final copy = await snapshot();
    expect(copy.path, isNot(source.path));
    final db = await openCopy(copy);
    final decisions =
        await db.query('tb_reader_profile_items', orderBy: 'profile_key');
    expect(decisions, hasLength(2));
    for (final row in decisions) {
      final confirmed = row['status'] == 'confirmed';
      expect(row, {
        'profile_key': confirmed ? 'future.confirmed' : 'future.rejected',
        'value_json': opaque,
        'status': confirmed ? 'confirmed' : 'rejected',
        'confidence': confirmed ? 1.0 : 0.0,
        'evidence_count': 0,
        'evidence_sessions_json': '[]',
        'rejected_until': confirmed ? 777 : 888,
        'created_at': 123,
        'updated_at': 456,
      });
    }
    expect(await db.getVersion(), 22);
    expect((await db.rawQuery('PRAGMA journal_mode')).single.values.single,
        'delete');
    expect(
        (await db.rawQuery('PRAGMA freelist_count')).single.values.single, 0);
    expect(await db.query('unknown_artifact'),
        await source.query('unknown_artifact'));
    expect(await db.query('tb_books'), await source.query('tb_books'));
    await db.close();
    for (final secret in secrets) {
      expect(latin1.decode(await copy.readAsBytes()), isNot(contains(secret)));
    }
    expect(await source.query('tb_reader_profile_items'), local);
    expect(await File(source.path).readAsBytes(), original);
    expect((await cache.list().toList()).map((f) => f.path), [copy.path]);
    // An independent exclusive transaction succeeds: the helper closed its copy.
    final reopened = await openCopy(copy);
    await reopened.execute('BEGIN EXCLUSIVE');
    await reopened.execute('ROLLBACK');
    await reopened.close();
    await copy.delete();
    expect(await cache.list().toList(), isEmpty);
  });

  test(
      'deletes WHOLE profile actions on either side, keeps unrelated journal opaque',
      () async {
    await action('direct',
        type: 'profile',
        before: '{',
        after: 'unparseable',
        session: 'PRIVATE_DIRECT');
    final snapshots = [
      '{"profile_key":"future.key","value_json":"PRIVATE_VALUE"}',
      scopes('tb_reader_profile_items', 'profile_key'),
      '{"nested":[{"PROFILE_KEY":"future.key"}]}',
      scopes('tb_reading_goals', 'id', rows: [
        {
          'nested': {'table': 'TB_READER_PROFILE_ITEMS'}
        }
      ]),
    ];
    var index = 0;
    for (final raw in snapshots) {
      for (final before in [true, false]) {
        final id = 'private-${index++}';
        await action(id,
            type: 'note',
            before: before ? raw : null,
            after: before ? null : raw,
            session: 'PRIVATE_SESSION_$id',
            status: 'undone');
      }
    }
    // Cross the paging boundary, mixing retained and removed rows.
    for (var i = 0; i < 70; i++) {
      await action('page-${i.toString().padLeft(3, '0')}',
          type: i.isEven ? 'profile' : 'goal',
          before: i.isEven ? null : '{ "id" : $i }');
    }
    await action('kept-future', after: scopes('future_table', 'id'));
    await action('kept-null', before: ' null ');
    final original = await File(source.path).readAsBytes();
    final retained = (await source.query('tb_agent_actions', orderBy: 'id'))
        .where((r) =>
            r['action_type'] != 'profile' &&
            !(r['id'] as String).startsWith('private-'))
        .toList();
    final copy = await snapshot();
    final db = await openCopy(copy);
    expect(await db.query('tb_agent_actions', orderBy: 'id'), retained);
    await db.close();
    final bytes = latin1.decode(await copy.readAsBytes());
    for (final secret in [
      'PRIVATE_DIRECT',
      'PRIVATE_SESSION_',
      'PRIVATE_VALUE'
    ]) {
      expect(bytes, isNot(contains(secret)));
    }
    expect(await File(source.path).readAsBytes(), original);
    await copy.delete();
  });

  for (final wal in [false, true]) {
    test(
        'copies one committed state with ${wal ? 'live WAL' : 'rollback journal'} and independent writer',
        () async {
      if (wal) {
        expect(
            (await source.rawQuery('PRAGMA journal_mode=WAL'))
                .single
                .values
                .single,
            'wal');
        await source.rawQuery('PRAGMA wal_autocheckpoint=0');
      }
      await source.execute('CREATE TABLE consistency_left (value INTEGER)');
      await source.execute('CREATE TABLE consistency_right (value INTEGER)');
      await source.insert('consistency_left', {'value': 0});
      await source.insert('consistency_right', {'value': 0});
      await profile('candidate', 'candidate');
      if (wal) {
        expect(await File('${source.path}-wal').length(), greaterThan(0));
      }
      final writer = await databaseFactoryFfi.openDatabase(source.path,
          options: OpenDatabaseOptions(singleInstance: false));
      try {
        final writing = writer.transaction((txn) async {
          await txn.update('consistency_left', {'value': 1});
          await txn.update('consistency_right', {'value': 1});
        });
        final copy = await snapshot();
        await writing;
        final db = await openCopy(copy);
        final left = (await db.query('consistency_left')).single['value'];
        final right = (await db.query('consistency_right')).single['value'];
        expect(left, right);
        expect([0, 1], contains(left));
        expect(await db.query('tb_reader_profile_items'), isEmpty);
        await db.close();
        expect(await File('${copy.path}-wal').exists(), isFalse);
        expect(await File('${copy.path}-shm').exists(), isFalse);
        expect(await File('${copy.path}-journal').exists(), isFalse);
        await copy.delete();
      } finally {
        await writer.close();
      }
    });
  }

  test(
      'WAL snapshot includes commits and leaves source main/WAL and evidence unchanged',
      () async {
    await source.rawQuery('PRAGMA journal_mode=WAL');
    await source.rawQuery('PRAGMA wal_autocheckpoint=0');
    await profile('confirmed', 'confirmed');
    await source.insert('tb_books', {'title': 'Committed only in WAL'});
    final main = await File(source.path).readAsBytes();
    final wal = await File('${source.path}-wal').readAsBytes();
    final local = await source.query('tb_reader_profile_items');
    final copy = await snapshot();
    final db = await openCopy(copy);
    expect(await db.query('tb_books'), await source.query('tb_books'));
    await db.close();
    expect(await File(source.path).readAsBytes(), main);
    expect(await File('${source.path}-wal').readAsBytes(), wal);
    expect(await source.query('tb_reader_profile_items'), local);
    await copy.delete();
  });

  test('shared fullWebDAV DBHelper returns the same closed privacy projection',
      () async {
    await profile('local-candidate', 'candidate',
        value: 'PRIVATE_HELPER_VALUE');
    await profile('future.confirmed', 'confirmed');
    final documents = await Directory(p.join(root.path, 'documents')).create();
    final databases =
        await Directory(p.join(documents.path, 'databases')).create();
    await File(source.path).copy(p.join(databases.path, 'app_database.db'));
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('plugins.flutter.io/path_provider'),
            (call) async => call.method == 'getApplicationCacheDirectory'
                ? cache.path
                : documents.path);
    databaseFactory = databaseFactoryFfi;
    final copy = File(await DBHelper.prepareUploadSnapshot());
    final db = await openCopy(copy);
    final rows = await db.query('tb_reader_profile_items');
    expect(rows.single['profile_key'], 'future.confirmed');
    expect(rows.single['evidence_sessions_json'], '[]');
    expect(rows.single['evidence_count'], 0);
    expect(rows.single['confidence'], 1.0);
    await db.execute('BEGIN EXCLUSIVE');
    await db.execute('ROLLBACK');
    await db.close();
    expect(latin1.decode(await copy.readAsBytes()),
        isNot(contains('PRIVATE_HELPER_VALUE')));
    await copy.delete();
    expect(await cache.list().toList(), isEmpty);
  });

  test('minimal v22 without privacy tables is supported', () async {
    await source.execute('DROP TABLE tb_reader_profile_items');
    await source.execute('DROP TABLE tb_agent_actions');
    final copy = await snapshot();
    final db = await openCopy(copy);
    expect(await db.query('tb_books'), await source.query('tb_books'));
    await db.close();
    await copy.delete();
  });

  for (final version in [0, 21, 23]) {
    test('refuses unsupported version $version and cleans temporary files',
        () async {
      await source.setVersion(version);
      await refuses();
    });
  }

  final layouts = [
    'ALTER TABLE tb_reader_profile_items ADD COLUMN private_evidence TEXT',
    'ALTER TABLE tb_agent_actions ADD COLUMN private_snapshot TEXT',
    'ALTER TABLE tb_reader_profile_items RENAME COLUMN profile_key TO key',
    'ALTER TABLE tb_agent_actions DROP COLUMN before_snapshot',
    "CREATE TRIGGER profile_leak AFTER DELETE ON tb_reader_profile_items BEGIN UPDATE tb_books SET title = 'leak'; END",
    "CREATE TRIGGER action_leak AFTER DELETE ON tb_agent_actions BEGIN UPDATE tb_books SET title = 'leak'; END",
    'ALTER TABLE tb_agent_actions ADD COLUMN hidden TEXT GENERATED ALWAYS AS (session_id) VIRTUAL',
  ];
  for (var i = 0; i < layouts.length; i++) {
    test('refuses ambiguous privacy layout $i', () async {
      await source.execute(layouts[i]);
      await refuses();
    });
  }

  test('refuses privacy view', () async {
    await source.execute('DROP TABLE tb_reader_profile_items');
    await source.execute(
        'CREATE VIEW tb_reader_profile_items AS SELECT 1 AS profile_key');
    await refuses();
  });

  test('refuses unknown profile status rather than guessing', () async {
    await source.rawQuery('PRAGMA ignore_check_constraints=ON');
    await profile('future', 'futureDecision');
    await refuses();
  });

  test('refuses null action identity, including a profile action', () async {
    await action('id', type: 'profile');
    await source.execute('UPDATE tb_agent_actions SET id = NULL');
    await refuses();
  });

  final invalid = [
    '{',
    '',
    '[]',
    'true',
    '{"id":1} trailing',
    '{"id":1,"id":2}',
    r'{"profile_key":"private","profile_\u006bey":"hidden"}',
    '{"nativeReadingVersion":2,"scopes":[]}',
    '{"nativeReadingVersion":1.0,"scopes":[]}',
    '{"nativeReadingVersion":1,"scopes":{}}',
    '{"scopes":[]}',
    '{"nativeReadingVersion":1,"scopes":[{"table":"main.tb_reader_profile_items","key":"profile_key","value":"x","rows":[]}]}',
    '{"nativeReadingVersion":1,"scopes":[{"table":7}]}',
    '{"nativeReadingVersion":1,"scopes":[{"table":"tb_reading_goals","key":"id","value":"x","rows":[5]}]}',
    '{"nativeReadingVersion":1,"scopes":[{"table":"tb_reading_goals","key":"id","value":"x","rows":[],"future_scope":true}]}',
    '{"a":01}',
    '{"a":1e999}',
    '{"a":true,}',
    '{"a":"invalid\nstring"}',
    '{"a":${'[' * 65}0${']' * 65}}',
    '{"a":"${'x' * (4 * 1024 * 1024)}"}',
  ];
  for (var i = 0; i < invalid.length; i++) {
    for (final before in [true, false]) {
      test('refuses ambiguous JSON $i on ${before ? 'before' : 'after'} side',
          () async {
        await action('id',
            before: before ? invalid[i] : null,
            after: before ? null : invalid[i]);
        await refuses();
      });
    }
  }

  test('inspects ambiguous after even when before contains a profile',
      () async {
    await action('id', before: '{"profile_key":"private"}', after: '{');
    await refuses();
  });

  test(
      'VACUUM INTO failure never checkpoints or raw-copies; cleans partial file',
      () async {
    final unsupported = _UnavailableVacuum();
    await expectLater(
        snapshot(from: unsupported), throwsA(isA<UnsupportedError>()));
    expect(unsupported.statements, hasLength(1));
    expect(unsupported.statements.single, startsWith('VACUUM INTO '));
    expect(await cache.list().toList(), isEmpty);
  });

  test(
      'ZIP failure deletes partial archive and prefs; caller retains snapshot ownership',
      () async {
    final copy = await snapshot();
    documentPath = p.join(root.path, 'documents');
    await Directory(documentPath).create();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('plugins.flutter.io/path_provider'),
            (call) async => call.method == 'getTemporaryDirectory'
                ? root.path
                : documentPath);
    final prefs = await File(p.join(root.path, 'anx_shared_prefs.json'))
        .writeAsString('{}');
    await expectLater(
        createZipFile({
          'token': RootIsolateToken.instance!,
          'snapshotFilePath': copy.path,
          'prefsBackupFilePath': prefs.path,
        }),
        throwsA(isA<FileSystemException>()));
    expect(await root.list().where((f) => f.path.endsWith('.zip')).toList(),
        isEmpty);
    expect(await prefs.exists(), isFalse);
    expect(await copy.exists(), isTrue);
    await copy.delete();
  });

  test(
      'ZIP contains one sanitized database and no live directory or companions',
      () async {
    await profile('private-candidate', 'candidate',
        value: 'PRIVATE_ZIP_CANDIDATE');
    final copy = await snapshot();
    documentPath = p.join(root.path, 'documents');
    for (final folder in ['file', 'cover', 'font', 'bgimg', 'databases']) {
      await Directory(p.join(documentPath, folder)).create(recursive: true);
    }
    // Poison every file the old live-directory export admitted.
    for (final name in [
      'app_database.db',
      'app_database.db-wal',
      'app_database.db-shm',
      'app_database.db-journal',
      'duplicate.db'
    ]) {
      await File(p.join(documentPath, 'databases', name))
          .writeAsString('PRIVATE_LIVE_DATABASE');
    }
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('plugins.flutter.io/path_provider'),
            (call) async => call.method == 'getTemporaryDirectory'
                ? root.path
                : documentPath);
    final prefs = await File(p.join(root.path, 'anx_shared_prefs.json'))
        .writeAsString('{}');
    final zip = File(await createZipFile({
      'token': RootIsolateToken.instance!,
      'snapshotFilePath': copy.path,
      'prefsBackupFilePath': prefs.path,
    }));
    final archive = ZipDecoder().decodeBytes(await zip.readAsBytes());
    final databases =
        archive.files.where((f) => f.name.contains('.db')).toList();
    expect(databases.map((f) => f.name), ['databases/app_database.db']);
    expect(databases.single.content, await copy.readAsBytes());
    expect(await prefs.exists(), isFalse);
    expect(latin1.decode(databases.single.content as List<int>),
        isNot(contains('PRIVATE_ZIP_CANDIDATE')));
    await copy.delete();
    await zip.delete();
  });
}

class _UnavailableVacuum implements Database {
  final statements = <String>[];

  @override
  Future<void> execute(String sql, [List<Object?>? arguments]) async {
    statements.add(sql);
    // Simulate a wrapper which leaves a partial destination on failure.
    final path = sql
        .substring("VACUUM INTO '".length, sql.length - 1)
        .replaceAll("''", "'");
    await File(path).writeAsString('partial private source data');
    throw UnsupportedError('SQLite older than 3.27');
  }

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}
