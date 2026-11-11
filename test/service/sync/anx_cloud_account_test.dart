import 'dart:convert';
import 'dart:async';
import 'dart:typed_data';
import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/service/sync/anx_cloud_account.dart';
import 'package:anx_reader/service/sync/anx_cloud_session_store.dart';
import 'anx_cloud_session_store_test.dart' show MemoryCloudSecrets;
import 'package:anx_reader/service/sync/http_reading_sync_transport.dart';
import 'package:dio/dio.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

class CloudAdapter implements HttpClientAdapter {
  final requests = <RequestOptions>[];
  bool offline = false;
  bool malformedExpiry = false;
  String? failureCode;
  String? blockedRoute;
  Completer<void>? gate;
  final blocked = Completer<void>();
  @override
  Future<ResponseBody> fetch(RequestOptions options, Stream<Uint8List>? stream,
      Future<void>? cancelFuture) async {
    requests.add(options);
    if (blockedRoute != null && options.path.endsWith(blockedRoute!)) {
      blocked.complete();
      await gate!.future;
    }
    if (offline) {
      throw DioException(
          requestOptions: options, type: DioExceptionType.connectionError);
    }
    if (failureCode != null) {
      return ResponseBody.fromString(
          jsonEncode({
            'error': {'code': failureCode}
          }),
          429,
          headers: {
            Headers.contentTypeHeader: ['application/json']
          });
    }
    if (options.path.endsWith('/recovery-code')) {
      return ResponseBody.fromString('{"recoveryCode":"rotated-code"}', 200,
          headers: {
            Headers.contentTypeHeader: ['application/json']
          });
    }
    if (options.path.endsWith('/usage')) {
      return ResponseBody.fromString(
          jsonEncode({
            'storageBytes': 120,
            'storageLimitBytes': 100000000,
            'transferBytes': 240,
            'transferLimitBytes': 100000000,
            'period': '2026-11',
            'resetAt': '2026-12-01T00:00:00Z'
          }),
          200,
          headers: {
            Headers.contentTypeHeader: ['application/json']
          });
    }
    final accountRoute = options.path.endsWith('/register') ||
        options.path.endsWith('/login') ||
        options.path.endsWith('/password') ||
        options.path.endsWith('/recover');
    return ResponseBody.fromString(
        jsonEncode(accountRoute
            ? {
                'username': 'reader',
                if (options.path.endsWith('/register') ||
                    options.path.endsWith('/recover'))
                  'recoveryCode': 'one-time-private-recovery',
                'accessToken': 'new-cloud-token',
                'expiresAt': malformedExpiry
                    ? 'bad-time'
                    : DateTime.now()
                        .toUtc()
                        .add(const Duration(days: 30))
                        .toIso8601String(),
              }
            : {}),
        200,
        headers: {
          Headers.contentTypeHeader: ['application/json']
        });
  }

  @override
  void close({bool force = false}) {}
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late CloudAdapter adapter;
  late AnxCloudAccount account;
  setUp(() async {
    SharedPreferences.setMockInitialValues({
      'cloudBaseSyncEnabled': true,
      'cloudBaseSyncAccountToken': 'old-cloudbase-token',
      'cloudBaseSyncAccountUsername': 'cloudbase-reader',
    });
    Prefs().prefs = await SharedPreferences.getInstance();
    adapter = CloudAdapter();
    account = AnxCloudAccount(
        dio: Dio()..httpClientAdapter = adapter,
        sessionStore: AnxCloudSessionStore(secrets: MemoryCloudSecrets()));
  });

  test(
      'register uses the deployed API, enables only its own account and keeps credentials out of backups',
      () async {
    expect(account.hasSession, false);
    expect(Prefs().anxCloudSyncEnabled, false);
    expect(adapter.requests, isEmpty);
    await account.authenticate(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        password: 'test password for cloud',
        register: true);
    expect(adapter.requests.single.path,
        '$defaultAnxCloudSyncEndpoint/v1/account/register');
    expect(adapter.requests.single.headers, isNot(contains('Authorization')));
    expect(account.hasSession, true);
    expect(Prefs().anxCloudSyncEnabled, true);
    expect(Prefs().cloudBaseSyncAccountToken, 'old-cloudbase-token');
    expect(Prefs().cloudBaseSyncEnabled, true);
    final backup = await Prefs().buildPrefsBackupMap();
    for (final key in [
      'anxCloudSyncToken',
      'anxCloudSyncEnabled',
      'anxCloudSyncEndpoint',
      'anxCloudSyncExpiresAt',
      'anxCloudSyncUsername'
    ]) {
      expect(backup, isNot(contains(key)));
    }
    await Prefs().applyPrefsBackupMap({
      'anxCloudSyncToken': {'type': 'string', 'value': 'other-device-token'}
    });
    expect(Prefs().anxCloudSyncToken, 'new-cloud-token');
  });

  test(
      'failed login preserves independent CloudBase account and does not enable cloud sync',
      () async {
    adapter.offline = true;
    await expectLater(
        account.authenticate(
            endpoint: defaultAnxCloudSyncEndpoint,
            username: 'reader',
            password: 'test password for cloud',
            register: false),
        throwsA(isA<DioException>()));
    expect(Prefs().anxCloudSyncEnabled, false);
    expect(Prefs().cloudBaseSyncAccountToken, 'old-cloudbase-token');
  });

  test(
      'offline logout clears local credentials while reporting failed remote revocation',
      () async {
    await account.authenticate(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        password: 'test password for cloud',
        register: false);
    adapter.offline = true;
    expect(await account.logout(), false);
    expect(account.hasSession, false);
    expect(Prefs().anxCloudSyncEnabled, false);
    expect(Prefs().anxCloudSyncToken, isEmpty);
    expect(Prefs().cloudBaseSyncAccountToken, 'old-cloudbase-token');
  });

  test('expired session disables only cloud sync without sending a request',
      () async {
    Prefs().saveAnxCloudSession(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        token: 'expired',
        expiresAt: DateTime.now().subtract(const Duration(seconds: 1)));
    await expectLater(account.synchronize(), throwsStateError);
    expect(adapter.requests, isEmpty);
    expect(Prefs().anxCloudSyncEnabled, false);
    expect(Prefs().cloudBaseSyncEnabled, true);
  });

  test('connection tests never send a saved bearer token to a newly typed host',
      () async {
    await account.authenticate(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        password: 'test password for cloud',
        register: false);
    adapter.requests.clear();
    await account.testConnection(endpoint: 'https://another.example.test');
    expect(adapter.requests, hasLength(1));
    expect(adapter.requests.single.headers, isNot(contains('Authorization')));
    // Public health checks omit the bearer header entirely.
    expect(adapter.requests.single.path, 'https://another.example.test/health');
  });

  test(
      'rejects malformed expiry and unsafe endpoints before saving credentials',
      () async {
    adapter.malformedExpiry = true;
    await expectLater(
        account.authenticate(
            endpoint: defaultAnxCloudSyncEndpoint,
            username: 'reader',
            password: 'test password for cloud',
            register: true),
        throwsFormatException);
    expect(Prefs().anxCloudSyncToken, isEmpty);
    for (final endpoint in [
      'http://example.test',
      'https://user:password@example.test',
      'https://example.test?x=y'
    ]) {
      expect(
          () => HttpReadingSyncTransport(endpoint: endpoint, accessToken: ''),
          throwsArgumentError);
    }
  });
  test(
      'recovery and password changes use explicit TLS requests without persisting passwords or recovery codes',
      () async {
    final code = await account.recover(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        recoveryCode: 'previous-code',
        newPassword: 'new long password');
    expect(code, 'one-time-private-recovery');
    expect(adapter.requests.single.data, {
      'username': 'reader',
      'recoveryCode': 'previous-code',
      'newPassword': 'new long password'
    });
    expect(adapter.requests.single.headers, isNot(contains('Authorization')));
    await account.changePassword(
        currentPassword: 'new long password',
        newPassword: 'another long password');
    expect(adapter.requests.last.path, endsWith('/v1/account/password'));
    expect(adapter.requests.last.headers['Authorization'],
        'Bearer new-cloud-token');
    final serialized = jsonEncode(
        Prefs().prefs.getKeys().map((key) => Prefs().prefs.get(key)).toList());
    expect(serialized, isNot(contains('password')));
    expect(serialized, isNot(contains('previous-code')));
    expect(serialized, isNot(contains('one-time-private-recovery')));
    expect(Prefs().prefs.getString('anxCloudSyncToken'), isNull);
    for (final request in adapter.requests) {
      expect(request.followRedirects, false);
    }
  });

  test(
      'usage and recovery-code rotation require explicit actions; logout-all clears only this destination',
      () async {
    await account.authenticate(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        password: 'test password for cloud',
        register: false);
    adapter.requests.clear();
    expect(
        await account.rotateRecoveryCode(
            currentPassword: 'test password for cloud'),
        'rotated-code');
    final usage = await account.usage();
    expect(usage.storageLimitBytes, 100000000);
    expect(usage.transferLimitBytes, 100000000);
    expect(usage.resetAt, DateTime.utc(2026, 12));
    await account.logoutAll();
    expect(account.hasSession, false);
    expect(Prefs().cloudBaseSyncAccountToken, 'old-cloudbase-token');
    expect(adapter.requests.map((request) => request.path), [
      '$defaultAnxCloudSyncEndpoint/v1/account/recovery-code',
      '$defaultAnxCloudSyncEndpoint/v1/account/usage',
      '$defaultAnxCloudSyncEndpoint/v1/account/logout-all',
    ]);
  });

  test('failed logout-all keeps session so security failure remains retryable',
      () async {
    await account.authenticate(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        password: 'test password for cloud',
        register: false);
    adapter.offline = true;
    await expectLater(account.logoutAll(), throwsA(isA<DioException>()));
    expect(account.hasSession, true);
  });
  for (final route in ['password', 'logout-all', 'recovery-code', 'usage']) {
    test('late $route result cannot replace or clear a newer account',
        () async {
      await account.authenticate(
          endpoint: defaultAnxCloudSyncEndpoint,
          username: 'reader',
          password: 'test password for cloud',
          register: false);
      adapter.blockedRoute = '/$route';
      adapter.gate = Completer<void>();
      final Future<Object?> pending = switch (route) {
        'password' => account.changePassword(
            currentPassword: 'test password for cloud',
            newPassword: 'new secure password'),
        'logout-all' => account.logoutAll(),
        'recovery-code' => account.rotateRecoveryCode(
            currentPassword: 'test password for cloud'),
        _ => account.usage(),
      };
      final expected = expectLater(pending, throwsStateError);
      await adapter.blocked.future;
      Prefs().saveAnxCloudSession(
          endpoint: defaultAnxCloudSyncEndpoint,
          username: 'other-reader',
          token: 'newer-session',
          expiresAt: DateTime.now().add(const Duration(days: 1)));
      adapter.gate!.complete();
      await expected;
      expect(Prefs().anxCloudSyncToken, 'newer-session');
      expect(Prefs().anxCloudSyncUsername, 'other-reader');
    });
  }

  test('late registration completion after logout cannot restore session',
      () async {
    adapter.blockedRoute = '/register';
    adapter.gate = Completer<void>();
    final pending = account.authenticate(
        endpoint: defaultAnxCloudSyncEndpoint,
        username: 'reader',
        password: 'test password for cloud',
        register: true);
    final expected = expectLater(pending, throwsStateError);
    await adapter.blocked.future;
    await account.logout();
    adapter.gate!.complete();
    await expected;
    expect(account.hasSession, false);
  });
}
