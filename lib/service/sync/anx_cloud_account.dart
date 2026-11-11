import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/service/sync/anx_cloud_session_store.dart';
import 'package:anx_reader/service/sync/http_reading_sync_transport.dart';
import 'package:anx_reader/service/sync/self_hosted_progress_sync_coordinator.dart';
import 'package:dio/dio.dart';

class AnxCloudUsage {
  const AnxCloudUsage(
      {required this.storageBytes,
      required this.storageLimitBytes,
      required this.transferBytes,
      required this.transferLimitBytes,
      required this.period,
      required this.resetAt});
  final int storageBytes;
  final int storageLimitBytes;
  final int transferBytes;
  final int transferLimitBytes;
  final String period;
  final DateTime resetAt;

  factory AnxCloudUsage.fromJson(Map<String, dynamic> json) {
    int integer(String key) {
      final value = json[key];
      if (value is! int || value < 0) {
        throw const FormatException('Invalid cloud usage');
      }
      return value;
    }

    final resetAt = DateTime.tryParse(json['resetAt']?.toString() ?? '');
    if (resetAt == null) throw const FormatException('Invalid quota period');
    return AnxCloudUsage(
        storageBytes: integer('storageBytes'),
        storageLimitBytes: integer('storageLimitBytes'),
        transferBytes: integer('transferBytes'),
        transferLimitBytes: integer('transferLimitBytes'),
        period: json['period']?.toString() ?? '',
        resetAt: resetAt.toUtc());
  }
}

class AnxCloudAccount {
  AnxCloudAccount({Prefs? prefs, Dio? dio, AnxCloudSessionStore? sessionStore})
      : _prefs = prefs ?? Prefs(),
        _dio = dio,
        _sessionStore = sessionStore ?? AnxCloudSessionStore(prefs: prefs);
  final Prefs _prefs;
  final Dio? _dio;
  final AnxCloudSessionStore _sessionStore;
  static int _sessionGeneration = 0;

  void _guardSession(String token, String endpoint) {
    if (_prefs.anxCloudSyncToken != token ||
        _prefs.anxCloudSyncEndpoint != endpoint) {
      throw StateError('session_changed');
    }
  }

  bool get hasSession =>
      _prefs.anxCloudSyncToken.isNotEmpty &&
      _prefs.anxCloudSyncExpiresAt > DateTime.now().millisecondsSinceEpoch;

  HttpReadingSyncTransport _transport({String? endpoint, String? token}) =>
      HttpReadingSyncTransport(
          endpoint: endpoint ?? _prefs.anxCloudSyncEndpoint,
          accessToken: token ?? _prefs.anxCloudSyncToken,
          dio: _dio);

  Future<String?> authenticate(
      {required String endpoint,
      required String username,
      required String password,
      required bool register}) async {
    final generation = ++_sessionGeneration;
    final transport = _transport(endpoint: endpoint, token: '');
    final session = register
        ? await transport.registerAccount(
            username: username, password: password)
        : await transport.loginAccount(username: username, password: password);
    if (generation != _sessionGeneration) throw StateError('session_changed');
    await _saveSession(transport.endpoint, session,
        expectedGeneration: generation);
    return session.recoveryCode;
  }

  Future<String?> recover(
      {required String endpoint,
      required String username,
      required String recoveryCode,
      required String newPassword}) async {
    final generation = ++_sessionGeneration;
    final transport = _transport(endpoint: endpoint, token: '');
    final session = await transport.recoverAccount(
        username: username,
        recoveryCode: recoveryCode,
        newPassword: newPassword);
    if (generation != _sessionGeneration) throw StateError('session_changed');
    await _saveSession(transport.endpoint, session,
        expectedGeneration: generation);
    return session.recoveryCode;
  }

  Future<void> _saveSession(String endpoint, ReadingSyncAccountSession session,
      {required int expectedGeneration, String? expectedToken}) async {
    final expiry = session.expiresAt;
    if (expiry == null || !expiry.isAfter(DateTime.now())) {
      throw const FormatException('Invalid cloud session expiry');
    }
    await _sessionStore.save(
        endpoint: endpoint,
        username: session.username,
        token: session.accessToken,
        expiresAt: expiry,
        isCurrent: () =>
            expectedGeneration == _sessionGeneration &&
            (expectedToken == null ||
                (_prefs.anxCloudSyncToken == expectedToken &&
                    _prefs.anxCloudSyncEndpoint == endpoint)));
  }

  Future<void> changePassword(
      {required String currentPassword, required String newPassword}) async {
    final token = _prefs.anxCloudSyncToken;
    final endpoint = _prefs.anxCloudSyncEndpoint;
    final generation = ++_sessionGeneration;
    final session = await _transport(endpoint: endpoint, token: token)
        .changePassword(
            currentPassword: currentPassword, newPassword: newPassword);
    _guardSession(token, endpoint);
    if (generation != _sessionGeneration) throw StateError('session_changed');
    final enabled = _prefs.anxCloudSyncEnabled;
    await _saveSession(endpoint, session,
        expectedGeneration: generation, expectedToken: token);
    _prefs.anxCloudSyncEnabled = enabled;
  }

  Future<String> rotateRecoveryCode({required String currentPassword}) async {
    final token = _prefs.anxCloudSyncToken;
    final endpoint = _prefs.anxCloudSyncEndpoint;
    final code = await _transport(endpoint: endpoint, token: token)
        .rotateRecoveryCode(currentPassword: currentPassword);
    _guardSession(token, endpoint);
    return code;
  }

  Future<AnxCloudUsage> usage() async {
    final token = _prefs.anxCloudSyncToken;
    final endpoint = _prefs.anxCloudSyncEndpoint;
    final data =
        await _transport(endpoint: endpoint, token: token).accountUsage();
    _guardSession(token, endpoint);
    return AnxCloudUsage.fromJson(data);
  }

  Future<void> logoutAll() async {
    final token = _prefs.anxCloudSyncToken;
    final endpoint = _prefs.anxCloudSyncEndpoint;
    final generation = ++_sessionGeneration;
    // A remote failure keeps the current session available for retry.
    await _transport(endpoint: endpoint, token: token).logoutAll();
    _guardSession(token, endpoint);
    if (generation != _sessionGeneration) throw StateError('session_changed');
    await _sessionStore.clear();
  }

  Future<bool> logout() async {
    ++_sessionGeneration;
    final transport = _transport();
    final hasToken = _prefs.anxCloudSyncToken.isNotEmpty;
    try {
      await _sessionStore.clear();
    } catch (_) {
      // Metadata and memory were already cleared. An orphaned vault entry
      // cannot restore a session; still attempt remote revocation below.
    }
    if (!hasToken) return true;
    try {
      await transport.logoutAccount();
      return true;
    } on DioException catch (error) {
      return error.response?.statusCode == 401;
    }
  }

  Future<void> testConnection({String? endpoint}) => _transport(
        endpoint: endpoint,
        token: (endpoint == null || endpoint == _prefs.anxCloudSyncEndpoint) &&
                hasSession
            ? _prefs.anxCloudSyncToken
            : '',
      ).ping();

  Future<void> synchronize() async {
    if (!_prefs.anxCloudSyncEnabled) return;
    if (!hasSession) {
      await _sessionStore.clear();
      throw StateError('session_expired');
    }
    final token = _prefs.anxCloudSyncToken;
    final endpoint = _prefs.anxCloudSyncEndpoint;
    try {
      await SelfHostedProgressSyncCoordinator.synchronizeProgress(
        endpoint: endpoint,
        accessToken: token,
        cursor: _prefs.anxCloudSyncCursor,
        dio: _dio,
        isCurrentSession: () =>
            _prefs.anxCloudSyncToken == token &&
            _prefs.anxCloudSyncEndpoint == endpoint,
        saveCursor: (cursor) {
          // A sign-out/account change during synchronization cannot advance
          // the new account's cursor with the previous account's result.
          if (_prefs.anxCloudSyncToken == token) {
            _prefs.anxCloudSyncCursor = cursor;
          }
        },
      );
    } on DioException catch (error) {
      if (error.response?.statusCode == 401 &&
          _prefs.anxCloudSyncToken == token) {
        await _sessionStore.clear();
      }
      rethrow;
    }
  }
}
