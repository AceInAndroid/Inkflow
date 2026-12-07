import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/dao/database.dart';
import 'package:anx_reader/providers/book_filters.dart';
import 'package:anx_reader/providers/book_list.dart';
import 'package:anx_reader/service/wireless_transfer_server.dart';
import 'package:anx_reader/utils/get_path/get_base_path.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUpAll(() async {
    HttpOverrides.global = null;
    SharedPreferences.setMockInitialValues(<String, Object>{
      'wirelessTransferAutoShutdown': 0,
    });
    await Prefs().initPrefs();
  });

  tearDown(() => WirelessTransferServer().stop());

  test('serves the batch upload client and exposes upload history', () async {
    final server = WirelessTransferServer();
    expect(await server.start(portOverride: 0), isTrue);

    final page = await _get('http://127.0.0.1:${server.port}/');
    expect(page.statusCode, HttpStatus.ok);
    final html = await utf8.decoder.bind(page).join();
    expect(html, contains('id="uploadHistory"'));
    expect(html, contains('multiple'));

    final request = await HttpClient().postUrl(
      Uri.parse('http://127.0.0.1:${server.port}/upload-file'),
    );
    request.headers.contentType = ContentType.binary;
    request.headers.set('x-file-name', Uri.encodeComponent('notes.exe'));
    request.contentLength = 3;
    request.add(const [1, 2, 3]);
    final response = await request.close();
    expect(response.statusCode, HttpStatus.badRequest);
    await response.drain<void>();

    final statusResponse = await _get(
      'http://127.0.0.1:${server.port}/status',
    );
    final status = jsonDecode(await utf8.decoder.bind(statusResponse).join())
        as Map<String, dynamic>;
    final uploads = status['uploads'] as List<dynamic>;
    expect(uploads, isNotEmpty);
    expect(uploads.first, containsPair('filename', 'notes.exe'));
    expect(uploads.first, containsPair('success', false));
  });

  for (final endpoint in ['upload-file', 'upload']) {
    test('$endpoint refreshes an already observed bookshelf after import',
        () async {
      final storage = await Directory.systemTemp.createTemp('anx_transfer_');
      final previousPath = documentPath;
      const pathChannel = MethodChannel('plugins.flutter.io/path_provider');
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      databaseFactory = databaseFactoryFfi;
      documentPath = storage.path;
      messenger.setMockMethodCallHandler(
          pathChannel, (_) async => storage.path);
      addTearDown(() async {
        await DBHelper.close();
        databaseFactory = null;
        documentPath = previousPath;
        messenger.setMockMethodCallHandler(pathChannel, null);
        await storage.delete(recursive: true);
      });
      await getFileDir().create();
      await getCoverDir().create();

      final container = ProviderContainer();
      addTearDown(container.dispose);
      final updated = Completer<List<String>>();
      final shelf = container.listen(bookListProvider, (_, next) {
        if (next is AsyncData &&
            next.value!.isNotEmpty &&
            !updated.isCompleted) {
          updated.complete(
            next.value!
                .expand((group) => group.map((book) => book.title))
                .toList(),
          );
        }
      });
      addTearDown(shelf.close);
      container
          .read(readingStatusFilterNotifierProvider.notifier)
          .toggle(ReadingStatusFilter.notStarted);
      expect(await container.read(bookListProvider.future), isEmpty);

      final server = WirelessTransferServer();
      expect(await server.start(portOverride: 0), isTrue);
      final client = HttpClient();
      addTearDown(() => client.close(force: true));
      final request = await client.postUrl(
        Uri.parse('http://127.0.0.1:${server.port}/$endpoint'),
      );
      const contents = 'test book bytes';
      final String payload;
      if (endpoint == 'upload-file') {
        request.headers.contentType = ContentType.binary;
        request.headers.set('x-file-name', 'New Book.pdf');
        payload = contents;
      } else {
        request.headers.contentType = ContentType('multipart', 'form-data',
            parameters: {'boundary': 'test-boundary'});
        payload = '--test-boundary\r\n'
            'Content-Disposition: form-data; name="file"; filename="New Book.pdf"\r\n'
            '\r\n$contents\r\n--test-boundary--\r\n';
      }
      final bytes = utf8.encode(payload);
      request.contentLength = bytes.length;
      request.add(bytes);
      final response = await request.close();
      final result = jsonDecode(await utf8.decoder.bind(response).join());
      expect(response.statusCode, HttpStatus.ok, reason: result.toString());
      expect(result['results'].single, containsPair('success', true));

      expect(await updated.future.timeout(const Duration(seconds: 3)),
          ['New Book']);
      expect(container.read(readingStatusFilterNotifierProvider),
          ReadingStatusFilter.notStarted);
    },
        skip: Platform.isLinux
            ? 'Anx storage paths do not support Linux'
            : false);
  }
}

Future<HttpClientResponse> _get(String url) async {
  return HttpClient().getUrl(Uri.parse(url)).then((request) => request.close());
}
