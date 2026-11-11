import 'package:anx_reader/service/ai/reading_device_identity.dart';
import 'package:anx_reader/service/sync/http_reading_sync_transport.dart';
import 'package:anx_reader/service/sync/reading_agent_sync_service.dart';

/// Both hosted account transports reuse the same merge and single-flight path.
class AccountReadingSyncCoordinator {
  static final Map<String, Future<void>> _inFlight = {};

  static Future<void> synchronize({
    required String destination,
    required String endpoint,
    required String accessToken,
  }) {
    if (endpoint.trim().isEmpty || accessToken.trim().isEmpty) {
      throw StateError('Reading sync account is not configured');
    }
    return _inFlight[destination] ??= _run(endpoint, accessToken)
        .whenComplete(() => _inFlight.remove(destination));
  }

  static Future<void> _run(String endpoint, String accessToken) async {
    final deviceId = await ReadingDeviceIdentity().getOrCreate();
    await ReadingAgentSyncService(deviceId: deviceId).synchronizeWithTransport(
      HttpReadingSyncTransport(endpoint: endpoint, accessToken: accessToken),
    );
  }
}
