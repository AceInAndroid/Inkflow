import 'dart:async';

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/page/book_player/epub_player.dart';
import 'package:flutter/material.dart';

class ProgressWidget extends StatefulWidget {
  final GlobalKey<EpubPlayerState> epubPlayerKey;
  final Function(bool) showOrHideAppBarAndBottomBar;

  const ProgressWidget({
    super.key,
    required this.epubPlayerKey,
    required this.showOrHideAppBarAndBottomBar,
  });

  @override
  State<ProgressWidget> createState() => _ProgressWidgetState();
}

class _ProgressWidgetState extends State<ProgressWidget> {
  Timer? _sliderTimer;
  double _readProgress = 0.0;

  @override
  void initState() {
    super.initState();
    _readProgress =
        (widget.epubPlayerKey.currentState?.percentage ?? 0.0).clamp(0.0, 1.0);
  }

  @override
  void dispose() {
    _sliderTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final player = widget.epubPlayerKey.currentState;
    final theme = Theme.of(context);
    final isEInk = Prefs().isEInkMode;
    final chapterTitle = player?.chapterTitle ?? '';
    final currentPage = player?.chapterCurrentPage ?? 0;
    final totalPages = player?.chapterTotalPages ?? 0;
    final navBtnStyle = isEInk
        ? IconButton.styleFrom(
            minimumSize: const Size(48, 48),
            foregroundColor: Colors.black,
            backgroundColor: Colors.white,
            side: const BorderSide(color: Colors.black, width: 1.2),
            shape: const RoundedRectangleBorder(
              borderRadius: BorderRadius.zero,
            ),
          )
        : null;

    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 12, 16, 12),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  chapterTitle.isNotEmpty
                      ? chapterTitle
                      : L10n.of(context).readingBarProgress,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.titleMedium?.copyWith(
                    fontWeight: FontWeight.w600,
                    color: isEInk ? Colors.black : null,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Text(
                '${(_readProgress * 100).toStringAsFixed(1)}%',
                style: theme.textTheme.labelLarge?.copyWith(
                  color: isEInk ? Colors.black : theme.colorScheme.primary,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Row(
            children: [
              IconButton(
                style: navBtnStyle,
                icon: const Icon(Icons.chevron_left_rounded),
                onPressed: () {
                  player?.prevChapter();
                  Future.delayed(const Duration(milliseconds: 220), () {
                    if (!mounted) return;
                    setState(() {
                      _readProgress = (player?.percentage ?? _readProgress)
                          .clamp(0.0, 1.0);
                    });
                  });
                },
              ),
              Expanded(
                child: Slider(
                  value: _readProgress.clamp(0.0, 1.0),
                  onChanged: (value) {
                    setState(() {
                      _readProgress = value;
                    });
                    _sliderTimer?.cancel();
                    _sliderTimer = Timer(
                      const Duration(milliseconds: 100),
                      () async {
                        await player?.goToPercentage(value);
                        if (!mounted) return;
                        Future.delayed(const Duration(milliseconds: 250), () {
                          if (mounted) setState(() {});
                        });
                      },
                    );
                  },
                ),
              ),
              IconButton(
                style: navBtnStyle,
                icon: const Icon(Icons.chevron_right_rounded),
                onPressed: () {
                  player?.nextChapter();
                  Future.delayed(const Duration(milliseconds: 220), () {
                    if (!mounted) return;
                    setState(() {
                      _readProgress = (player?.percentage ?? _readProgress)
                          .clamp(0.0, 1.0);
                    });
                  });
                },
              ),
            ],
          ),
          SizedBox(height: isEInk ? 10 : 4),
          Container(
            padding: isEInk ? const EdgeInsets.only(top: 10) : EdgeInsets.zero,
            decoration: isEInk
                ? const BoxDecoration(
                    border: Border(
                      top: BorderSide(color: Colors.black, width: 1),
                    ),
                  )
                : null,
            child: Row(
              children: [
                ProgressDisplay(
                  mainText: currentPage.toString(),
                  subText: L10n.of(context).readingPageCurrentPage,
                ),
                ProgressDisplay(
                  mainText: totalPages.toString(),
                  subText: L10n.of(context).readingPageChapterPages,
                ),
                ProgressDisplay(
                  mainText: '${(_readProgress * 100).toStringAsFixed(1)}%',
                  subText: L10n.of(context).readingBarProgress,
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class ProgressDisplay extends StatelessWidget {
  const ProgressDisplay({
    super.key,
    required this.mainText,
    required this.subText,
  });

  final String mainText;
  final String subText;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Expanded(
      child: Column(
        children: [
          Text(
            mainText,
            textAlign: TextAlign.center,
            style: theme.textTheme.titleSmall?.copyWith(
              fontWeight: FontWeight.w600,
            ),
          ),
          const SizedBox(height: 2),
          Text(
            subText,
            textAlign: TextAlign.center,
            style: theme.textTheme.labelSmall?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
        ],
      ),
    );
  }
}
