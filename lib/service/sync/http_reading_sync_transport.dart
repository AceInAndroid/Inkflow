import 'dart:convert';

import 'package:anx_reader/models/reading_agent_sync.dart';
import 'package:anx_reader/service/sync/reading_agent_sync_transport.dart';
import 'package:dio/dio.dart';

class ReadingSyncAccountSession {
  const ReadingSyncAccountSession(
      {required this.username,
      required this.accessToken,
      this.expiresAt,
      this.recoveryCode});
  final String username;
  final String accessToken;
  final DateTime? expiresAt;
  final String? recoveryCode;
}

class HttpReadingSyncTransport implements ReadingAgentSyncTransport {
  HttpReadingSyncTransport({
    required String endpoint,
    required this.accessToken,
    Dio? dio,
  })  : endpoint = _normalizeEndpoint(endpoint),
        _dio = dio ??
            Dio(BaseOptions(
                connectTimeout: const Duration(seconds: 10),
                sendTimeout: const Duration(seconds: 30),
                receiveTimeout: const Duration(seconds: 30),
                followRedirects: false));

  final String endpoint;
  final String accessToken;
  final Dio _dio;

  Options get _options => Options(followRedirects: false, headers: {
        if (accessToken.isNotEmpty) 'Authorization': 'Bearer $accessToken',
        'Content-Type': 'application/json',
      });

  Future<ReadingSyncAccountSession> registerAccount({
    required String username,
    required String password,
  }) async =>
      _accountRequest('/v1/account/register', username, password);

  Future<ReadingSyncAccountSession> loginAccount({
    required String username,
    required String password,
  }) async =>
      _accountRequest('/v1/account/login', username, password);

  Future<void> logoutAccount() async {
    if (accessToken.isEmpty) return;
    await _dio.post<void>('$endpoint/v1/account/logout', options: _options);
  }

  Future<ReadingSyncAccountSession> _accountRequest(
      String path, String username, String password) async {
    final response = await _dio.post<Map<String, dynamic>>(
      '$endpoint$path',
      data: <String, dynamic>{
        'username': username.trim(),
        'password': password
      },
      options: Options(followRedirects: false),
    );
    return _parseSession(response.data, username);
  }

  static ReadingSyncAccountSession _parseSession(
      Map<String, dynamic>? value, String username) {
    final data = value ?? const {};
    final token = data['accessToken']?.toString() ?? '';
    final name = data['username']?.toString() ?? username.trim();
    if (token.isEmpty || name.isEmpty) {
      throw const FormatException('Reading sync account response is invalid');
    }
    final expiry = data['expiresAt'];
    final ttl = data['expiresIn'];
    final expiresAt = expiry == null
        ? (ttl is num
            ? DateTime.now().toUtc().add(Duration(seconds: ttl.toInt()))
            : null)
        : DateTime.tryParse(expiry.toString())?.toUtc();
    if (expiry != null && expiresAt == null) {
      throw const FormatException('Invalid account session expiry');
    }
    return ReadingSyncAccountSession(
        username: name,
        accessToken: token,
        expiresAt: expiresAt,
        recoveryCode: data['recoveryCode'] is String
            ? data['recoveryCode'] as String
            : null);
  }

  Future<ReadingSyncAccountSession> recoverAccount({
    required String username,
    required String recoveryCode,
    required String newPassword,
  }) async {
    final response =
        await _dio.post<Map<String, dynamic>>('$endpoint/v1/account/recover',
            data: {
              'username': username.trim(),
              'recoveryCode': recoveryCode.trim(),
              'newPassword': newPassword
            },
            options: Options(followRedirects: false));
    return _parseSession(response.data, username);
  }

  Future<ReadingSyncAccountSession> changePassword({
    required String currentPassword,
    required String newPassword,
  }) async {
    final response = await _dio.post<Map<String, dynamic>>(
        '$endpoint/v1/account/password',
        data: {'currentPassword': currentPassword, 'newPassword': newPassword},
        options: _options);
    return _parseSession(response.data, '');
  }

  Future<String> rotateRecoveryCode({required String currentPassword}) async {
    final response = await _dio.post<Map<String, dynamic>>(
        '$endpoint/v1/account/recovery-code',
        data: {'currentPassword': currentPassword},
        options: _options);
    final code = response.data?['recoveryCode'];
    if (code is! String || code.isEmpty) {
      throw const FormatException('Invalid recovery code');
    }
    return code;
  }

  Future<void> logoutAll() =>
      _dio.post<void>('$endpoint/v1/account/logout-all', options: _options);

  Future<Map<String, dynamic>> accountUsage() async {
    final response = await _dio.get<Map<String, dynamic>>(
        '$endpoint/v1/account/usage',
        options: _options);
    return response.data ?? const {};
  }

  @override
  Future<void> ping() async {
    await _dio.get<void>('$endpoint/health',
        options: Options(followRedirects: false));
    if (accessToken.isNotEmpty) {
      await _dio.get<void>(
        '$endpoint/v1/spaces/current',
        options: _options,
      );
    }
  }

  @override
  Future<List<ReadingAgentBookDelta>> downloadPackages(
    Iterable<String> bookKeys,
  ) async {
    final packages = <ReadingAgentBookDelta>[];
    for (final bookKey in bookKeys.toSet()) {
      final response = await _dio.get<Map<String, dynamic>>(
        '$endpoint/v1/books/${Uri.encodeComponent(bookKey)}/packages',
        options: _options,
      );
      final raw = response.data?['packages'];
      if (raw is! List) continue;
      for (final entry in raw.whereType<Map>()) {
        try {
          final package = ReadingAgentBookDelta.decode(
            _encodeJson(Map<String, dynamic>.from(entry)),
          );
          if (package.bookKey == bookKey) packages.add(package);
        } on FormatException {
          // A damaged remote branch must not block other devices from syncing.
        }
      }
    }
    return packages;
  }

  @override
  Future<void> uploadPackages(
    Iterable<ReadingAgentBookDelta> packages,
  ) async {
    for (final package in packages) {
      await _dio.put<void>(
        '$endpoint/v1/books/${Uri.encodeComponent(package.bookKey)}'
        '/packages/${Uri.encodeComponent(package.deviceId)}',
        data: package.toJson(),
        options: _options,
      );
    }
  }

  static String _normalizeEndpoint(String value) {
    final trimmed = value.trim();
    final uri = Uri.tryParse(trimmed);
    if (uri == null ||
        uri.scheme != 'https' ||
        uri.host.isEmpty ||
        uri.userInfo.isNotEmpty ||
        uri.hasQuery ||
        uri.hasFragment) {
      throw ArgumentError.value(
          value, 'endpoint', 'A valid HTTPS service URL is required');
    }
    return trimmed.endsWith('/')
        ? trimmed.substring(0, trimmed.length - 1)
        : trimmed;
  }
}

String _encodeJson(Map<String, dynamic> value) {
  return jsonEncode(value);
}
