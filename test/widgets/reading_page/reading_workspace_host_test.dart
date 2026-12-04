import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/widgets/reading_page/reading_workspace_host.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    await Prefs().initPrefs();
  });

  testWidgets(
      'mobile ReadingWorkspaceHost installs backdrop scrim that blocks reader gestures and dismisses sheet',
      (tester) async {
    await tester.binding.setSurfaceSize(const Size(390, 844));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    var readerTaps = 0;
    var readerDrags = 0;
    var backdropDismisses = 0;

    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: ReadingWorkspaceHost(
          visible: true,
          expanded: false,
          onDismissBackdrop: () => backdropDismisses++,
          reader: GestureDetector(
            key: const ValueKey('mock-reader'),
            behavior: HitTestBehavior.opaque,
            onTap: () => readerTaps++,
            onHorizontalDragStart: (_) => readerDrags++,
            child: const SizedBox.expand(),
          ),
          panel: const Center(child: Text('AI Panel')),
        ),
      ),
    ));
    await tester.pumpAndSettle();

    final backdrop =
        find.byKey(const ValueKey('reading-workspace-mobile-backdrop'));
    expect(backdrop, findsOneWidget);

    // Dragging on the exposed upper area must NOT leak to the reader below.
    await tester.drag(backdrop, const Offset(-120, 0));
    await tester.pump();
    expect(readerDrags, 0);

    // Tapping the exposed upper area dismisses the sheet instead of hitting reader.
    await tester.tap(backdrop);
    await tester.pump();
    expect(backdropDismisses, 1);
    expect(readerTaps, 0);
  });

  testWidgets(
      'wide split ReadingWorkspaceHost keeps reader interactive with no mobile backdrop scrim',
      (tester) async {
    await tester.binding.setSurfaceSize(const Size(1024, 768));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    var readerTaps = 0;

    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: ReadingWorkspaceHost(
          visible: true,
          expanded: false,
          onDismissBackdrop: () {},
          reader: GestureDetector(
            key: const ValueKey('mock-reader'),
            behavior: HitTestBehavior.opaque,
            onTap: () => readerTaps++,
            child: const SizedBox.expand(),
          ),
          panel: const Center(child: Text('AI Split')),
        ),
      ),
    ));
    await tester.pumpAndSettle();

    expect(
      find.byKey(const ValueKey('reading-workspace-mobile-backdrop')),
      findsNothing,
    );
    await tester.tap(find.byKey(const ValueKey('mock-reader')));
    await tester.pump();
    expect(readerTaps, 1);
  });
}
