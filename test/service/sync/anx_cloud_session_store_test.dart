import 'dart:async';
import 'dart:convert';

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/service/sync/anx_cloud_session_store.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

class MemoryCloudSecrets implements AnxCloudSecretStorage {
  String? value;
  bool fail = false;
  Completer<void>? deleteGate;
  Completer<void>? writeGate;
  @override
  Future<String?> read() async {
    if (fail) throw StateError('keyring locked');
    return value;
  }

  @override
  Future<void> write(String value) async {
    await writeGate?.future;
    if (fail) throw StateError('keyring locked');
    this.value = value;
  }

  @override
  Future<void> delete() async {
    await deleteGate?.future;
    if (fail) throw StateError('keyring locked');
    value = null;
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late MemoryCloudSecrets secrets;
  late AnxCloudSessionStore store;
  final expiry = DateTime.now().add(const Duration(days: 1));

  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    Prefs().prefs = await SharedPreferences.getInstance();
    secrets = MemoryCloudSecrets();
    store = AnxCloudSessionStore(secrets: secrets);
  });

  Future<void> save() => store.save(
      endpoint: defaultAnxCloudSyncEndpoint,
      username: 'reader',
      token: 'opaque-session',
      expiresAt: expiry);

  test('bearer is vault-only; restart restores matching installation metadata',
      () async {
    await save();
    expect(Prefs().prefs.getString('anxCloudSyncToken'), isNull);
    expect(Prefs().anxCloudSyncToken, 'opaque-session');
    expect(secrets.value, contains('opaque-session'));
    Prefs().cacheAnxCloudToken('');
    Prefs().anxCloudSyncEnabled = false;
    await store.initialize();
    expect(Prefs().anxCloudSyncToken, 'opaque-session');
    expect(Prefs().anxCloudSyncEnabled, false);
    final backup = await Prefs().buildPrefsBackupMap();
    expect(backup, isNot(contains('anxCloudSyncToken')));
    expect(jsonEncode(backup), isNot(contains('opaque-session')));
  });

  test('legacy bearer migrates once and is removed from plaintext preferences',
      () async {
    Prefs().saveAnxCloudSession(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        token: 'legacy-token',
        expiresAt: expiry);
    await Prefs().prefs.setString('anxCloudSyncToken', 'legacy-token');
    Prefs().cacheAnxCloudToken('');
    await store.initialize();
    expect(Prefs().anxCloudSyncToken, 'legacy-token');
    expect(Prefs().prefs.containsKey('anxCloudSyncToken'), false);
    expect(secrets.value, contains('legacy-token'));
  });

  test('endpoint tampering and orphaned keychain entries cannot forward bearer',
      () async {
    await save();
    Prefs().anxCloudSyncEndpoint = 'https://other.example';
    await store.initialize();
    expect(Prefs().anxCloudSyncToken, isEmpty);
    expect(Prefs().anxCloudSyncEnabled, false);
    expect(secrets.value, isNull);
    await save();
    Prefs().clearAnxCloudSession();
    await store.initialize();
    expect(Prefs().anxCloudSyncToken, isEmpty);
    expect(secrets.value, isNull);
  });

  test('unavailable keyring disables sync without plaintext fallback',
      () async {
    await save();
    await Prefs().prefs.setString('anxCloudSyncToken', 'legacy-token');
    secrets.fail = true;
    await store.initialize();
    expect(Prefs().anxCloudSyncToken, isEmpty);
    expect(Prefs().anxCloudSyncEnabled, false);
    expect(Prefs().prefs.containsKey('anxCloudSyncToken'), false);
    await expectLater(save(), throwsStateError);
    expect(Prefs().anxCloudSyncToken, isEmpty);
  });

  test('logout forgets session even when vault deletion fails', () async {
    await save();
    secrets.fail = true;
    await expectLater(store.clear(), throwsStateError);
    expect(Prefs().anxCloudSyncToken, isEmpty);
    expect(Prefs().anxCloudSyncUsername, isEmpty);
    secrets.fail = false;
    await store.initialize();
    expect(secrets.value, isNull);
  });

  test('expired or malformed secure entries fail closed', () async {
    await save();
    final data = jsonDecode(secrets.value!) as Map<String, dynamic>;
    data['expiresAt'] = 1;
    secrets.value = jsonEncode(data);
    await store.initialize();
    expect(Prefs().anxCloudSyncToken, isEmpty);
    secrets.value = '{';
    await store.initialize();
    expect(Prefs().anxCloudSyncEnabled, false);
  });

  test('delayed logout cannot delete a newer sign-in from another store',
      () async {
    await save();
    secrets.deleteGate = Completer<void>();
    final logout = store.clear();
    final next = AnxCloudSessionStore(secrets: secrets).save(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'another-reader',
        token: 'newer-session',
        expiresAt: expiry);
    secrets.deleteGate!.complete();
    await Future.wait([logout, next]);
    expect(Prefs().anxCloudSyncToken, 'newer-session');
    expect(secrets.value, contains('newer-session'));
    Prefs().cacheAnxCloudToken('');
    await store.initialize();
    expect(Prefs().anxCloudSyncToken, 'newer-session');
  });

  test('stale session cannot commit after awaiting platform vault write',
      () async {
    secrets.writeGate = Completer<void>();
    var current = true;
    final result = store.save(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'old-reader',
        token: 'stale-session',
        expiresAt: expiry,
        isCurrent: () => current);
    // Let the serialized operation reach the platform write.
    await Future<void>.delayed(Duration.zero);
    current = false;
    final refused = expectLater(result, throwsStateError);
    secrets.writeGate!.complete();
    await refused;
    expect(Prefs().anxCloudSyncToken, isEmpty);
    expect(secrets.value, isNull);
    await save();
    expect(Prefs().anxCloudSyncToken, 'opaque-session');
  });
}
