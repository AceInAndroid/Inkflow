import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/providers/sync.dart';
import 'package:anx_reader/widgets/bookshelf/spining_sync_icon.dart';
import 'package:anx_reader/widgets/bookshelf/sync_status_bottom_sheet.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

class SyncButton extends ConsumerWidget {
  const SyncButton({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final isSyncing = ref.watch(syncProvider.select((s) => s.isSyncing));
    final reduceMotion =
        Prefs().reduceMotion || MediaQuery.disableAnimationsOf(context);
    return IconButton(
      icon: isSyncing && !reduceMotion
          ? RepaintBoundary(
              child: SpiningSyncIcon(
                size: 24,
                color: IconTheme.of(context).color ??
                    Theme.of(context).colorScheme.onSurface,
              ),
            )
          : const Icon(Icons.sync),
      onPressed: () {
        showSyncStatusBottomSheet(context);
      },
    );
  }
}
