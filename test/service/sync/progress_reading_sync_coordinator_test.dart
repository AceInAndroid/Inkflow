import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:anx_reader/models/reading_agent_sync.dart';
import 'package:anx_reader/service/sync/reading_agent_sync_service.dart';
import 'package:anx_reader/service/sync/reading_agent_sync_transport.dart';
import 'package:anx_reader/service/sync/self_hosted_progress_sync_coordinator.dart';
import 'package:dio/dio.dart';
import 'package:flutter_test/flutter_test.dart';

class _Adapter implements HttpClientAdapter {
  final requests = <RequestOptions>[];
  Completer<void>? delayed;
  final started = Completer<void>();
  @override
  Future<ResponseBody> fetch(RequestOptions options, Stream<Uint8List>? stream,
      Future<void>? cancelFuture) async {
    requests.add(options);
    if (options.path.contains('/v1/changes')) {
      started.complete();
      await delayed?.future;
      return ResponseBody.fromString('{"nextCursor":"9","changes":[]}', 200,
          headers: {
            Headers.contentTypeHeader: ['application/json']
          });
    }
    return ResponseBody.fromString('{}', 200, headers: {
      Headers.contentTypeHeader: ['application/json']
    });
  }

  @override
  void close({bool force = false}) {}
}

class _Service extends ReadingAgentSyncService {
  _Service() : super(deviceId: 'local');
  bool called = false;
  @override
  Future<void> synchronizeWithTransport(ReadingAgentSyncTransport transport,
      {List<ReadingAgentBookDelta>? localBeforeDatabaseSync,
      bool progressOnly = false,
      bool Function()? isCurrentSession}) async {
    called = true;
    expect(progressOnly, true);
    await transport.ping();
    expect(await transport.downloadPackages(['book']), isEmpty);
    await transport.uploadPackages([
      const ReadingAgentBookDelta(
          bookKey: 'book',
          deviceId: 'local',
          generatedAt: 100,
          rows: {
            'tb_book_device_positions': [
              {
                'device_id': 'local',
                'cfi': 'cfi',
                'progress': .5,
                'updated_at': 100
              }
            ],
            'tb_reading_artifacts': [
              {'id': 'private', 'payload_json': 'book text must remain local'}
            ],
          }),
    ]);
  }
}

void main() {
  test('shared pipeline downloads changes and sends only progress fields',
      () async {
    final adapter = _Adapter();
    final service = _Service();
    var cursor = '';
    await SelfHostedProgressSyncCoordinator.synchronizeProgress(
      endpoint: 'https://sync.example',
      accessToken: 'session',
      cursor: '8',
      saveCursor: (value) => cursor = value,
      deviceId: 'local',
      service: service,
      dio: Dio()..httpClientAdapter = adapter,
    );
    expect(service.called, true);
    expect(cursor, '9');
    expect(adapter.requests.map((request) => request.method), ['GET', 'PUT']);
    expect(adapter.requests.first.path,
        'https://sync.example/v1/changes?cursor=8');
    expect(adapter.requests.last.path,
        'https://sync.example/v1/books/book/devices/local/progress');
    expect(
        jsonEncode(adapter.requests.last.data), isNot(contains('book text')));
    expect(adapter.requests.every((request) => !request.followRedirects), true);
  });

  test('late change feed after logout never merges uploads or advances cursor',
      () async {
    final adapter = _Adapter()..delayed = Completer<void>();
    final service = _Service();
    var current = true;
    var cursor = '8';
    final sync = SelfHostedProgressSyncCoordinator.synchronizeProgress(
      endpoint: 'https://sync.example',
      accessToken: 'session',
      cursor: cursor,
      saveCursor: (value) => cursor = value,
      deviceId: 'local',
      service: service,
      isCurrentSession: () => current,
      dio: Dio()..httpClientAdapter = adapter,
    );
    final expectation = expectLater(sync, throwsStateError);
    await adapter.started.future;
    current = false;
    adapter.delayed!.complete();
    await expectation;
    expect(service.called, false);
    expect(cursor, '8');
    expect(adapter.requests, hasLength(1));
  });
}
