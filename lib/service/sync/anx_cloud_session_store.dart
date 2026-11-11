import 'dart:convert';

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';

/// Only this boundary persists the hosted cloud bearer. Passwords and recovery
/// codes never enter either the credential vault or preferences.
abstract interface class AnxCloudSecretStorage {
  Future<String?> read();
  Future<void> write(String value);
  Future<void> delete();
}

class _PlatformCloudSecretStorage implements AnxCloudSecretStorage {
  static const _key = 'anx.cloud.session.v1';
  static const _vault = FlutterSecureStorage(
    aOptions: AndroidOptions(encryptedSharedPreferences: true),
    iOptions: IOSOptions(
      accessibility: KeychainAccessibility.first_unlock_this_device,
      synchronizable: false,
    ),
    mOptions: MacOsOptions(
      accessibility: KeychainAccessibility.first_unlock_this_device,
      synchronizable: false,
    ),
  );

  @override
  Future<String?> read() => _vault.read(key: _key);
  @override
  Future<void> write(String value) => _vault.write(key: _key, value: value);
  @override
  Future<void> delete() => _vault.delete(key: _key);
}

class AnxCloudSessionStore {
  AnxCloudSessionStore({Prefs? prefs, AnxCloudSecretStorage? secrets})
      : _prefs = prefs ?? Prefs(),
        _secrets = secrets ?? _PlatformCloudSecretStorage();

  final Prefs _prefs;
  final AnxCloudSecretStorage _secrets;
  // Account screens and lifecycle synchronization may own different store
  // objects. Serialize vault operations globally so an old logout's delayed
  // deletion cannot erase a newer sign-in.
  static Future<void>? _pending;

  static Future<void> _serialize(Future<void> Function() operation) {
    final previous = _pending;
    final result = previous == null
        ? Future<void>.sync(operation)
        : previous.then((_) => operation());
    late final Future<void> tail;
    void settled() {
      if (identical(_pending, tail)) _pending = null;
    }

    tail = result.then<void>((_) => settled(),
        onError: (Object _, StackTrace __) => settled());
    _pending = tail;
    return result;
  }

  Future<void> initialize() async {
    try {
      final saved = await _secrets.read();
      if (saved != null) {
        final data = jsonDecode(saved);
        if (data is! Map ||
            data['endpoint'] != _prefs.anxCloudSyncEndpoint ||
            data['username'] != _prefs.anxCloudSyncUsername ||
            data['expiresAt'] != _prefs.anxCloudSyncExpiresAt ||
            !_validSession(data)) {
          await clear();
          return;
        }
        _prefs.cacheAnxCloudToken(data['token'] as String);
        await _prefs.prefs.remove('anxCloudSyncToken');
        return;
      }
      // Migrate the previous plaintext credential exactly once. A failed vault
      // operation disables cloud sync; there is deliberately no disk fallback.
      final legacy = _prefs.prefs.getString('anxCloudSyncToken');
      if (legacy != null && legacy.isNotEmpty) {
        final enabled = _prefs.anxCloudSyncEnabled;
        await save(
          endpoint: _prefs.anxCloudSyncEndpoint,
          username: _prefs.anxCloudSyncUsername,
          token: legacy,
          expiresAt: DateTime.fromMillisecondsSinceEpoch(
              _prefs.anxCloudSyncExpiresAt,
              isUtc: true),
        );
        _prefs.anxCloudSyncEnabled = enabled;
      } else {
        _prefs.clearAnxCloudSession();
      }
    } catch (_) {
      // Reading must still start if a system keyring is unavailable or locked.
      // Remove legacy plaintext, forget the bearer and require sign-in again.
      _prefs.clearAnxCloudSession();
    }
  }

  Future<void> save({
    required String endpoint,
    required String username,
    required String token,
    required DateTime expiresAt,
    bool Function()? isCurrent,
  }) async {
    final data = <String, Object>{
      'endpoint': endpoint,
      'username': username,
      'token': token,
      'expiresAt': expiresAt.millisecondsSinceEpoch,
    };
    if (!_validSession(data)) {
      throw const FormatException('Invalid cloud session');
    }
    await _serialize(() async {
      if (isCurrent != null && !isCurrent()) {
        throw StateError('session_changed');
      }
      await _secrets.write(jsonEncode(data));
      if (isCurrent != null && !isCurrent()) {
        // A newer account operation began while the platform vault was busy.
        // Queued newer writes have not run yet, so deleting this stale value
        // cannot erase them. Never publish its session into the memory cache.
        await _secrets.delete();
        throw StateError('session_changed');
      }
      _prefs.saveAnxCloudSession(
          endpoint: endpoint,
          username: username,
          token: token,
          expiresAt: expiresAt);
    });
  }

  Future<void> clear() async {
    // Clear memory and metadata first, even if deletion fails offline or while
    // the keyring is locked. A leftover vault entry cannot pass initialization.
    _prefs.clearAnxCloudSession();
    await _serialize(() async {
      _prefs.clearAnxCloudSession();
      await _secrets.delete();
    });
  }

  static bool _validSession(Map data) {
    final uri = Uri.tryParse(data['endpoint']?.toString() ?? '');
    final token = data['token'];
    final expiry = data['expiresAt'];
    return uri != null &&
        uri.scheme == 'https' &&
        uri.host.isNotEmpty &&
        uri.userInfo.isEmpty &&
        !uri.hasQuery &&
        !uri.hasFragment &&
        data['username'] is String &&
        (data['username'] as String).isNotEmpty &&
        token is String &&
        token.isNotEmpty &&
        token.length <= 256 &&
        expiry is int &&
        expiry > DateTime.now().millisecondsSinceEpoch;
  }
}
