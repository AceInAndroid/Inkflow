import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/dao/database.dart';
import 'package:anx_reader/dao/reading_agent.dart';
import 'package:anx_reader/models/reading_agent.dart';
import 'package:anx_reader/page/settings_page/sync.dart';
import 'package:anx_reader/service/ai/reading_agent_repository.dart';
import 'package:anx_reader/service/database_sync_manager.dart';
import 'package:anx_reader/service/sync/sync_client_base.dart';
import 'package:anx_reader/utils/get_path/get_base_path.dart';
import 'package:archive/archive_io.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;
// Use sqflite's factory builder for a one-shot reopen failure; all database
// operations still run through the real FFI transport.
// ignore: implementation_imports
import 'package:sqflite_common_ffi/src/sqflite_import.dart'
    show buildDatabaseFactory, SqfliteInvokeHandler;
import 'package:sqflite_common_ffi/sqflite_ffi.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  sqfliteFfiInit();
  late Directory root;
  late Directory cache;
  late String livePath;
  late String remotePath;

  Future<Database> create(String path, String title) async {
    final db = await databaseFactoryFfi.openDatabase(path,
        options: OpenDatabaseOptions(singleInstance: false));
    await db.setVersion(22);
    for (final sql in [
      createBookSQL,
      createNoteSQL,
      createReadingTimeSQL,
      createThemeSQL,
      createStyleSQL,
      ...createReadingAgentSQL.split(';'),
    ]) {
      if (sql.trim().isNotEmpty) await db.execute(sql);
    }
    await db.insert('tb_books', {'title': title});
    return db;
  }

  Future<void> profile(Database db, String key, String status,
          {String value = '{}'}) =>
      db.insert('tb_reader_profile_items', {
        'profile_key': key,
        'value_json': value,
        'status': status,
        'created_at': 100,
        'updated_at': 200,
        'rejected_until': 300,
        'confidence': .6,
        'evidence_count': 3,
        'evidence_sessions_json': '["PRIVATE_SESSION"]',
      });

  setUp(() async {
    await DBHelper.close();
    databaseFactory = databaseFactoryFfi;
    SharedPreferences.setMockInitialValues({
      'readStyle': 'untouched legacy preference',
      'webdavStatus': true,
    });
    Prefs().prefs = await SharedPreferences.getInstance();
    DBHelper.updatedDB = false;
    root = await Directory.systemTemp.createTemp('profile-import-integration-');
    cache = await Directory(p.join(root.path, 'cache')).create();
    final documents = await Directory(p.join(root.path, 'documents')).create();
    documentPath = documents.path;
    await Directory(p.join(documents.path, 'databases')).create();
    await Directory(p.join(documents.path, 'file')).create();
    await Directory(p.join(documents.path, 'cover')).create();
    livePath = p.join(documents.path, 'databases', 'app_database.db');
    remotePath = p.join(root.path, 'remote.db');
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('plugins.flutter.io/path_provider'),
            (call) async => call.method == 'getApplicationCacheDirectory'
                ? cache.path
                : documents.path);
    final local = await create(livePath, 'local book');
    await profile(local, 'local.rejection', 'rejected',
        value: ' { "opaque" : true } ');
    await local.close();
    final remote = await create(remotePath, 'remote book');
    await profile(remote, 'incoming.candidate', 'candidate',
        value: 'PRIVATE_CANDIDATE');
    await profile(remote, 'incoming.confirmed', 'confirmed');
    await remote.insert('tb_agent_actions', {
      'id': 'profile-undo',
      'action_type': 'profile',
      'target_id': 'future',
      'before_snapshot': '{',
      'after_hash': 'private',
      'status': 'applied',
      'session_id': 'PRIVATE_UNDO',
      'created_at': 100,
      'expires_at': 300,
    });
    await remote.close();
  });
  tearDown(() async {
    await DBHelper.close();
    databaseFactory = databaseFactoryFfi;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('plugins.flutter.io/path_provider'), null);
    documentPath = '';
    await root.delete(recursive: true);
  });

  Future<void> expectImported() async {
    final db = await DBHelper().database;
    expect((await db.query('tb_books')).single['title'], 'remote book');
    final rows =
        await db.query('tb_reader_profile_items', orderBy: 'profile_key');
    expect(rows.map((r) => r['profile_key']),
        ['incoming.confirmed', 'local.rejection']);
    expect(rows.last['value_json'], ' { "opaque" : true } ');
    expect(rows.last['rejected_until'], 300);
    expect(await db.query('tb_agent_actions'), isEmpty);
    for (final row in rows) {
      expect(row['evidence_count'], 0);
      expect(row['evidence_sessions_json'], '[]');
    }
    await DBHelper.close();
    final bytes =
        utf8.decode(await File(livePath).readAsBytes(), allowMalformed: true);
    for (final secret in [
      'PRIVATE_CANDIDATE',
      'PRIVATE_SESSION',
      'PRIVATE_UNDO'
    ]) {
      expect(bytes, isNot(contains(secret)));
    }
    expect(await File('$livePath-wal').exists(), isFalse);
    expect(await File('$livePath-shm').exists(), isFalse);
    expect(
        await cache
            .list()
            .where((f) => p.basename(f.path).startsWith('portable-db-'))
            .toList(),
        isEmpty);
  }

  test(
      'profile decisions queued after capture commit on the installed database',
      () async {
    final local = await DBHelper().database;
    await profile(local, 'explanationDepth', 'rejected');
    await profile(local, 'teachingStyle', 'confirmed');
    final stageOpened = Completer<void>();
    final resumeRestore = Completer<void>();
    databaseFactory = buildDatabaseFactory(
      tag: 'profile-decision-race',
      invokeMethod: (method, [arguments]) async {
        if (method == 'openDatabase' &&
            arguments is Map &&
            p
                .basename(p.dirname(arguments['path'] as String))
                .startsWith('portable-db-') &&
            !stageOpened.isCompleted) {
          stageOpened.complete();
          await resumeRestore.future;
        }
        return (databaseFactoryFfi as SqfliteInvokeHandler)
            .invokeMethod<dynamic>(method, arguments);
      },
    );
    final restore = DatabaseSyncManager.restoreDatabaseFromFile(remotePath);
    await stageOpened.future;
    var handleRequests = 0;
    final repo =
        ReadingAgentRepository(dao: ReadingAgentDao(databaseProvider: () {
      handleRequests++;
      return DBHelper().database;
    }));
    final decisions = Future.wait([
      repo.setProfileStatus(
          key: 'explanationDepth',
          status: ReaderProfileStatus.confirmed,
          sessionId: 'confirm'),
      repo.setProfileStatus(
          key: 'teachingStyle',
          status: ReaderProfileStatus.rejected,
          sessionId: 'reject'),
    ]);
    await Future<void>.delayed(Duration.zero);
    final requestsWhilePaused = handleRequests;
    resumeRestore.complete();
    await restore;
    await decisions;
    expect(requestsWhilePaused, 0,
        reason: 'queued writers must not acquire the old live handle');
    await DBHelper.close();
    final installed = await DBHelper().database;
    expect((await installed.query('tb_books')).single['title'], 'remote book');
    final rows = await installed.query('tb_reader_profile_items');
    expect({for (final row in rows) row['profile_key']: row['status']},
        containsPair('explanationDepth', 'confirmed'));
    expect(
        rows.singleWhere(
            (row) => row['profile_key'] == 'teachingStyle')['status'],
        'rejected');
    expect(
        (await installed.query('tb_agent_actions'))
            .map((row) => row['session_id']),
        unorderedEquals(['confirm', 'reject']));
  });

  test('missing import fails without creating a source or touching live bytes',
      () async {
    final missing = p.join(root.path, 'missing.db');
    final original = await File(livePath).readAsBytes();
    await expectLater(DatabaseSyncManager.restoreDatabaseFromFile(missing),
        throwsA(isA<FormatException>()));
    expect(await File(missing).exists(), isFalse);
    expect(await File(livePath).readAsBytes(), original);
    expect(await cache.list().toList(), isEmpty);
  });

  // Construct the historical schema itself, with no v22 tables hidden behind
  // a lowered user_version. Each step represents the schema present at that
  // version; production DBHelper performs the remaining upgrades during import.
  Future<Database> createLegacy(int version) async {
    await File(remotePath).delete();
    final db = await databaseFactoryFfi.openDatabase(remotePath,
        options: OpenDatabaseOptions(singleInstance: false));
    Future<void> sql(String script) async {
      for (final statement in script.split(';')) {
        if (statement.trim().isNotEmpty) await db.execute(statement);
      }
    }

    for (final script in [
      createBookSQL,
      createNoteSQL,
      createReadingTimeSQL,
      createThemeSQL,
      createStyleSQL
    ]) {
      await sql(script);
    }
    if (version >= 2) await sql('ALTER TABLE tb_books ADD COLUMN rating REAL');
    if (version >= 5) {
      await sql('ALTER TABLE tb_books ADD COLUMN group_id INTEGER');
    }
    if (version >= 6) {
      await sql('ALTER TABLE tb_notes ADD COLUMN reader_note TEXT');
    }
    if (version >= 7) {
      await sql(createGroupSQL);
      await sql('ALTER TABLE tb_books ADD COLUMN file_md5 TEXT');
    }
    if (version >= 8) {
      var vocabulary = createVocabularySQL;
      if (version == 8) {
        for (final column in [
          'source_sentence_translation',
          'contextual_definition',
          'example_sentence',
          'example_translation'
        ]) {
          vocabulary = vocabulary.replaceAll('  $column TEXT,\n', '');
        }
      }
      await sql(vocabulary);
      await sql(createVocabularyReviewIndexSQL);
    }
    if (version >= 10) {
      var sessions = createAiSessionsSQL;
      if (version == 10) {
        for (final column in [
          'analysisDepth',
          'outputTemplate',
          'readingGoal',
          'analysisResult'
        ]) {
          sessions = sessions.replaceAll('  $column TEXT,\n', '');
        }
        sessions = sessions.replaceAll(
            "  frameworks TEXT NOT NULL DEFAULT '[]',\n", '');
      }
      await sql(sessions);
    }
    if (version >= 12) {
      await sql(createReadingGuidesSQL);
      await sql(createReadingQuizzesSQL);
      await sql(createReadingDifficultiesSQL);
      await sql(createReadingCoachIndexesSQL);
    }
    if (version >= 13) await sql(createReadingMemorySQL);
    if (version >= 14) await sql(createReadingNotesWorkspaceSQL);
    if (version >= 15) await sql(createReadingNoteAiOrganizerSQL);
    String historicalActions(String script) => version <= 17
        ? script.replaceAll(", 'artifact', 'wiki'", '')
        : script.replaceAll(", 'wiki'", '');
    if (version >= 16) await sql(historicalActions(createReadingAgentSQL));
    if (version >= 17) await sql(historicalActions(createReadingClosureSQL));
    if (version >= 18) {
      await sql(historicalActions(createReadingExperienceModulesSQL));
    }
    if (version >= 19) await sql(createReadingCoverageSQL);
    if (version >= 20) await sql(createReadingAgentSyncSQL);
    if (version >= 21) await sql(createReadingTasksSQL);
    await db.insert('tb_books', {
      'title': 'legacy v$version',
      'file_path': version == 1
          ? '/data/user/0/com.anxcye.anx_reader/app_flutter/file/Old book'
          : version == 2
              ? 'file/Old book'
              : 'file/Old book.epub',
      'cover_path': 'cover/Old cover.png',
    });
    if (version >= 16) {
      await profile(db, 'incoming.candidate', 'candidate',
          value: 'PRIVATE_CANDIDATE');
      await profile(db, 'incoming.confirmed', 'confirmed');
      await db.insert('tb_agent_actions', {
        'id': 'profile-undo',
        'action_type': 'profile',
        'target_id': 'future',
        'before_snapshot': '{',
        'after_hash': 'private',
        'status': 'applied',
        'session_id': 'PRIVATE_UNDO',
        'created_at': 100,
        'expires_at': 300,
      });
    }
    await db.setVersion(version);
    return db;
  }

  for (var version = 1; version <= 21; version++) {
    final transport = ['local', 'ZIP', 'WebDAV'][(version - 1) % 3];
    test(
        'real v$version schema migrates in isolation through $transport restore',
        () async {
      final old = await createLegacy(version);
      final oldColumns = await old.rawQuery('PRAGMA table_info(tb_books)');
      expect(oldColumns.any((c) => c['name'] == 'file_md5'), version >= 7);
      expect(
          (await old.rawQuery(
              "SELECT name FROM sqlite_master WHERE name = 'tb_book_wikis'")),
          isEmpty);
      await old.close();
      final original = await File(remotePath).readAsBytes();
      final media = await File(p.join(root.path, 'documents', 'file',
              version <= 2 ? 'Old book' : 'Old book.epub'))
          .create(recursive: true);
      await media.writeAsString('untouched media');
      if (transport == 'WebDAV') {
        final result = await DatabaseSyncManager.safeDownloadDatabase(
            client: _FileDownloadClient(File(remotePath)),
            remoteDbFileName: 'old.db');
        expect(result.isSuccess, isTrue, reason: result.message);
      } else if (transport == 'ZIP') {
        final zip = p.join(root.path, 'legacy.zip');
        final encoder = ZipFileEncoder()..create(zip);
        await encoder.addFile(File(remotePath), 'databases/app_database.db');
        await encoder.close();
        final extracted = p.join(root.path, 'legacy-extracted');
        await extractZipFile(
            {'zipFilePath': zip, 'destinationPath': extracted});
        final extractedDb =
            File(p.join(extracted, 'databases', 'app_database.db'));
        await DatabaseSyncManager.restoreDatabaseFromFile(extractedDb.path);
        expect(await extractedDb.readAsBytes(), original);
      } else {
        await DatabaseSyncManager.restoreDatabaseFromFile(remotePath);
      }
      expect(await File(remotePath).readAsBytes(), original);
      expect(await media.readAsString(), 'untouched media');
      expect(
          Prefs().prefs.getString('readStyle'), 'untouched legacy preference');
      expect(DBHelper.updatedDB, isFalse);
      final db = await DBHelper().database;
      expect(await db.getVersion(), currentDbVersion);
      final book = (await db.query('tb_books')).single;
      expect(book['title'], 'legacy v$version');
      expect(book['file_path'],
          version <= 2 ? 'file/Old book' : 'file/Old book.epub');
      expect(book['cover_path'], 'cover/Old cover.png');
      expect(
          (await db.rawQuery('PRAGMA table_info(tb_books)'))
              .map((c) => c['name']),
          containsAll(['rating', 'group_id', 'file_md5']));
      final artifacts =
          await db.rawQuery('PRAGMA table_info(tb_reading_artifacts)');
      expect(artifacts.map((c) => c['name']),
          containsAll(['source_progress', 'visible_from_progress']));
      expect(artifacts.map((c) => c['name']),
          isNot(contains('discovered_progress')));
      expect(
          await db.rawQuery(
              "SELECT name FROM sqlite_master WHERE name = 'tb_book_wiki_entries'"),
          isNotEmpty);
      final profiles =
          await db.query('tb_reader_profile_items', orderBy: 'profile_key');
      expect(
          profiles.map((r) => r['profile_key']),
          version >= 16
              ? ['incoming.confirmed', 'local.rejection']
              : ['local.rejection']);
      expect(profiles.last['value_json'], ' { "opaque" : true } ');
      expect(profiles.last['rejected_until'], 300);
      for (final row in profiles) {
        expect(row['evidence_count'], 0);
        expect(row['evidence_sessions_json'], '[]');
      }
      expect(await db.query('tb_agent_actions'), isEmpty);
      await DBHelper.close();
      final bytes =
          utf8.decode(await File(livePath).readAsBytes(), allowMalformed: true);
      for (final secret in [
        'PRIVATE_CANDIDATE',
        'PRIVATE_SESSION',
        'PRIVATE_UNDO'
      ]) {
        expect(bytes, isNot(contains(secret)));
      }
    });
  }

  test('v18 artifact undo is migrated after strict privacy inspection',
      () async {
    final old = await createLegacy(18);
    const snapshot =
        '{"id":"artifact","discovered_progress":0.25,"created_at":100}';
    await old.insert('tb_agent_actions', {
      'id': 'artifact-undo',
      'action_type': 'artifact',
      'target_id': 'artifact',
      'before_snapshot': snapshot,
      'after_snapshot': snapshot,
      'after_hash': 'old hash',
      'session_id': 'ordinary-session',
      'created_at': 100,
      'expires_at': 300,
    });
    await old.close();
    final original = await File(remotePath).readAsBytes();
    await DatabaseSyncManager.restoreDatabaseFromFile(remotePath);
    expect(await File(remotePath).readAsBytes(), original);
    final db = await DBHelper().database;
    final action = (await db.query('tb_agent_actions')).single;
    expect(action['id'], 'artifact-undo');
    for (final field in ['before_snapshot', 'after_snapshot']) {
      final value = jsonDecode(action[field] as String) as Map;
      expect(value.containsKey('discovered_progress'), isFalse);
      expect(value['source_progress'], .25);
      expect(value['visible_from_progress'], .25);
      expect(value['ingested_at'], 100);
    }
    expect(action['after_hash'], isNot('old hash'));
  });

  for (final failure in [
    'migration',
    'trigger',
    'extra action column',
    'duplicate JSON',
    'missing privacy table',
    'early privacy table',
    'version 0',
    'version 23'
  ]) {
    test('legacy $failure fails closed before touching source or live',
        () async {
      final old =
          await createLegacy(failure == 'early privacy table' ? 15 : 18);
      switch (failure) {
        case 'migration':
          await old.execute('DROP TABLE tb_reading_artifacts');
        case 'trigger':
          await old.execute(
              'CREATE TRIGGER legacy_trigger AFTER INSERT ON tb_books BEGIN DELETE FROM tb_reader_profile_items; END');
        case 'extra action column':
          await old.execute(
              'ALTER TABLE tb_agent_actions ADD COLUMN private_witness TEXT');
        case 'duplicate JSON':
          await old.insert('tb_agent_actions', {
            'id': 'ambiguous',
            'action_type': 'artifact',
            'target_id': 'a',
            'before_snapshot': '{"id":1,"id":2}',
            'after_hash': 'opaque',
            'session_id': 's',
            'created_at': 100,
            'expires_at': 300,
          });
        case 'missing privacy table':
          await old.execute('DROP TABLE tb_reader_profile_items');
        case 'early privacy table':
          for (final statement in createReadingAgentSQL.split(';')) {
            if (statement.trim().isNotEmpty) await old.execute(statement);
          }
        case 'version 0':
          await old.setVersion(0);
        case 'version 23':
          await old.setVersion(23);
      }
      await old.close();
      final source = await File(remotePath).readAsBytes();
      final live = await File(livePath).readAsBytes();
      await expectLater(
          DatabaseSyncManager.restoreDatabaseFromFile(remotePath),
          failure == 'migration'
              ? throwsA(isA<DatabaseException>())
              : throwsA(isA<FormatException>()));
      expect(await File(remotePath).readAsBytes(), source);
      expect(await File(livePath).readAsBytes(), live);
      expect(await cache.list().toList(), isEmpty);
      final db = await DBHelper().database;
      expect(
          (await db.query('tb_reader_profile_items')).single['evidence_count'],
          3);
      expect(
          Prefs().prefs.getString('readStyle'), 'untouched legacy preference');
      expect(DBHelper.updatedDB, isFalse);
    });
  }

  test('local backup restore installs only the closed privacy projection',
      () async {
    final original = await File(remotePath).readAsBytes();
    await DatabaseSyncManager.restoreDatabaseFromFile(remotePath);
    await expectImported();
    expect(await File(remotePath).readAsBytes(), original);
  });

  test('ZIP extraction uses the same boundary and never copies DB companions',
      () async {
    final zipPath = p.join(root.path, 'backup.zip');
    final encoder = ZipFileEncoder()..create(zipPath);
    await encoder.addFile(File(remotePath), 'databases/app_database.db');
    final poison = await File(p.join(root.path, 'poison'))
        .writeAsString('PRIVATE_COMPANION');
    await encoder.addFile(poison, 'databases/unrelated.db');
    await encoder.close();
    final extracted = p.join(root.path, 'extracted');
    await extractZipFile(
        {'zipFilePath': zipPath, 'destinationPath': extracted});
    await DatabaseSyncManager.restoreDatabaseFromFile(
        p.join(extracted, 'databases', 'app_database.db'));
    await expectImported();
    expect(await File(p.join(p.dirname(livePath), 'unrelated.db')).exists(),
        isFalse);
  });

  test(
      'fake WebDAV download preserves local decisions and sanitizes legacy input',
      () async {
    final client = _FileDownloadClient(File(remotePath));
    final result = await DatabaseSyncManager.safeDownloadDatabase(
        client: client, remoteDbFileName: 'legacy.db');
    expect(result.isSuccess, isTrue, reason: result.message);
    expect(client.paths, ['anx/legacy.db']);
    await expectImported();
    expect(
        await cache
            .list()
            .where((f) => p.basename(f.path).startsWith('temp_database_'))
            .toList(),
        isEmpty);
  });

  for (final webdav in [false, true]) {
    test(
        '${webdav ? 'WebDAV' : 'restore'} sanitation failure leaves live bytes and rows untouched',
        () async {
      final remote = await databaseFactoryFfi.openDatabase(remotePath,
          options: OpenDatabaseOptions(singleInstance: false));
      await remote.insert('tb_agent_actions', {
        'id': 'ambiguous',
        'action_type': 'goal',
        'target_id': 'future',
        'before_snapshot': '{"id":1,"id":2}',
        'after_hash': 'opaque',
        'status': 'applied',
        'session_id': 'unrelated',
        'created_at': 100,
        'expires_at': 300,
      });
      await remote.close();
      final original = await File(livePath).readAsBytes();
      if (webdav) {
        final result = await DatabaseSyncManager.safeDownloadDatabase(
            client: _FileDownloadClient(File(remotePath)),
            remoteDbFileName: 'bad.db');
        expect(result.isSuccess, isFalse);
      } else {
        await expectLater(
            DatabaseSyncManager.restoreDatabaseFromFile(remotePath),
            throwsA(isA<FormatException>()));
      }
      expect(await File(livePath).readAsBytes(), original);
      final db = await DBHelper().database;
      expect((await db.query('tb_books')).single['title'], 'local book');
      expect(
          (await db.query('tb_reader_profile_items')).single['evidence_count'],
          3);
      expect(await cache.list().toList(), isEmpty);
    });
  }

  test(
      'replacement open failure restores real SQLite backup including local evidence',
      () async {
    final original = await File(livePath).readAsBytes();
    // Keep the cached live handle until the production replacement closes it.
    await DBHelper().database;
    final failing = _FailReplacementOpenFactory(livePath, cache);
    databaseFactory = failing.factory;
    await expectLater(DatabaseSyncManager.restoreDatabaseFromFile(remotePath),
        throwsA(isA<StateError>()));
    expect(failing.failed, isTrue);
    expect(await File(livePath).readAsBytes(), original);
    final db = await DBHelper().database;
    expect((await db.query('tb_books')).single['title'], 'local book');
    expect((await db.query('tb_reader_profile_items')).single['evidence_count'],
        3);
    expect(
        await cache
            .list()
            .where((f) => p.basename(f.path).startsWith('portable-db-'))
            .toList(),
        isEmpty);
  });
}

class _FileDownloadClient implements SyncClientBase {
  _FileDownloadClient(this.source);
  final File source;
  final paths = <String>[];
  @override
  Future<void> downloadFile(String remotePath, String localPath,
      {void Function(int, int)? onProgress}) async {
    paths.add(remotePath);
    await source.copy(localPath);
  }

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

class _FailReplacementOpenFactory {
  _FailReplacementOpenFactory(this.livePath, this.cache);
  final String livePath;
  final Directory cache;
  bool failed = false;
  late final DatabaseFactory factory = buildDatabaseFactory(
    tag: 'profile-import-rollback',
    invokeMethod: (String method, [Object? arguments]) async {
      if (method == 'openDatabase' &&
          arguments is Map &&
          arguments['path'] == livePath &&
          !failed &&
          cache
              .listSync()
              .any((f) => p.basename(f.path).startsWith('backup_database_'))) {
        failed = true;
        throw StateError('Injected replacement reopen failure');
      }
      return (databaseFactoryFfi as SqfliteInvokeHandler)
          .invokeMethod<dynamic>(method, arguments);
    },
  );
}
