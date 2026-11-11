import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/models/reading_agent_sync.dart';
import 'package:anx_reader/service/ai/reading_device_identity.dart';
import 'package:anx_reader/service/sync/reading_agent_sync_service.dart';
import 'package:anx_reader/service/sync/reading_agent_sync_transport.dart';
import 'package:anx_reader/service/sync/self_hosted_progress_sync_transport.dart';
import 'package:dio/dio.dart';

/// Coordinates lifecycle/manual progress synchronization while keeping the
/// existing ReadingAgent merge and single-flight boundaries intact.
class SelfHostedProgressSyncCoordinator {
  const SelfHostedProgressSyncCoordinator();

  Future<void> synchronize() async {
    final prefs = Prefs();
    if (!prefs.selfHostedProgressSyncEnabled) return;
    final endpoint = prefs.selfHostedProgressSyncEndpoint.trim();
    final token = prefs.selfHostedProgressSyncToken.trim();
    if (endpoint.isEmpty || token.isEmpty) {
      throw StateError('Self-hosted progress sync is not configured');
    }
    final expiresAt = prefs.selfHostedProgressSyncTokenExpiresAt;
    if (expiresAt > 0 && expiresAt <= DateTime.now().millisecondsSinceEpoch) {
      prefs.clearSelfHostedProgressSyncAccount();
      prefs.selfHostedProgressSyncEnabled = false;
      throw StateError('Self-hosted progress sync session has expired');
    }
    try {
      await synchronizeProgress(
        endpoint: endpoint,
        accessToken: token,
        cursor: prefs.selfHostedProgressSyncCursor,
        saveCursor: (cursor) => prefs.selfHostedProgressSyncCursor = cursor,
      );
    } on DioException catch (error) {
      if (error.response?.statusCode == 401) {
        prefs.clearSelfHostedProgressSyncAccount();
        prefs.selfHostedProgressSyncEnabled = false;
        throw StateError('Self-hosted progress sync session has expired');
      }
      rethrow;
    }
  }

  /// Shared progress-only pipeline used by NAS and the hosted cloud account.
  /// The caller owns its account-specific cursor and single-flight gate.
  static Future<void> synchronizeProgress({
    required String endpoint,
    required String accessToken,
    required String cursor,
    required void Function(String) saveCursor,
    Dio? dio,
    ReadingAgentSyncService? service,
    String? deviceId,
    bool Function()? isCurrentSession,
  }) async {
    final identity = deviceId ?? await ReadingDeviceIdentity().getOrCreate();
    final transport = SelfHostedProgressSyncTransport(
      endpoint: endpoint,
      accessToken: accessToken,
      deviceId: identity,
      dio: dio,
    );
    final syncService = service ?? ReadingAgentSyncService(deviceId: identity);
    final changes = await transport.downloadChanges(cursor: cursor);
    if (isCurrentSession != null && !isCurrentSession()) {
      throw StateError('session_changed');
    }
    await syncService.synchronizeWithTransport(
      _PreloadedProgressSyncTransport(
          delegate: transport, packages: changes.packages),
      progressOnly: true,
      isCurrentSession: isCurrentSession,
    );
    // Failed merge/upload must replay the same cursor, never lose a change.
    if (isCurrentSession != null && !isCurrentSession()) {
      throw StateError('session_changed');
    }
    saveCursor(changes.nextCursor);
  }
}

class _PreloadedProgressSyncTransport implements ReadingAgentSyncTransport {
  const _PreloadedProgressSyncTransport({
    required this.delegate,
    required this.packages,
  });

  final SelfHostedProgressSyncTransport delegate;
  final List<ReadingAgentBookDelta> packages;

  @override
  Future<void> ping() async {}

  @override
  Future<List<ReadingAgentBookDelta>> downloadPackages(
    Iterable<String> bookKeys,
  ) async =>
      packages;

  @override
  Future<void> uploadPackages(
    Iterable<ReadingAgentBookDelta> packages,
  ) =>
      delegate.uploadPackages(packages);
}
