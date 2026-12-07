import 'package:anx_reader/widgets/reading_page/tts_mini_player_bar.dart';
import 'package:flutter/material.dart';

/// Backward-compatible wrapper delegating to the redesigned [TtsMiniPlayerBar].
class TtsFab extends StatelessWidget {
  const TtsFab({
    super.key,
    this.onOpenPanel,
    this.onOpenImmersive,
  });

  final VoidCallback? onOpenPanel;
  final VoidCallback? onOpenImmersive;

  @override
  Widget build(BuildContext context) {
    return TtsMiniPlayerBar(
      onOpenPanel: onOpenPanel,
      onOpenImmersive: onOpenImmersive,
    );
  }
}
