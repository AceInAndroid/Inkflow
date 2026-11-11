import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/service/sync/account_reading_sync_coordinator.dart';

class CloudBaseReadingSyncCoordinator {
  const CloudBaseReadingSyncCoordinator();

  Future<void> synchronize() async {
    final prefs = Prefs();
    if (!prefs.cloudBaseSyncEnabled) return;
    await AccountReadingSyncCoordinator.synchronize(
      destination: 'cloudbase',
      endpoint: prefs.cloudBaseSyncEndpoint,
      accessToken: prefs.cloudBaseSyncAccountToken,
    );
  }
}
