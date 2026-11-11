import 'package:anx_reader/service/sync/http_reading_sync_transport.dart';

// Compatibility names for the independent CloudBase transport and settings.
typedef CloudBaseAccountSession = ReadingSyncAccountSession;

class CloudBaseReadingSyncTransport extends HttpReadingSyncTransport {
  CloudBaseReadingSyncTransport({
    required super.endpoint,
    required super.accessToken,
    super.dio,
  });
}
