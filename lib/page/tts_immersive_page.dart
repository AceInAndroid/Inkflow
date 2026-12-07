import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/main.dart';
import 'package:anx_reader/models/book.dart';
import 'package:anx_reader/page/settings_page/narrate.dart';
import 'package:anx_reader/service/tts/models/tts_session_state.dart';
import 'package:anx_reader/service/tts/tts_handler.dart';
import 'package:anx_reader/service/tts/tts_service.dart' as tts_svc;
import 'package:anx_reader/widgets/bookshelf/book_cover.dart';
import 'package:anx_reader/widgets/reading_note/apple_notes_ui.dart';
import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:flutter/material.dart';

/// State 3 of the redesigned 3-state TTS UX:
/// Full-screen "专注听书" immersive audiobook screen inspired by WeRead & Apple
/// Books, featuring book artwork, synchronized 3-line transcript lyrics,
/// thumb-friendly transport controls, speed/sleep-timer/voice sheets, and
/// 1-tap return to the highlighted sentence in the book.
class TtsImmersivePage extends StatefulWidget {
  const TtsImmersivePage({
    super.key,
    required this.book,
  });

  final Book book;

  @override
  State<TtsImmersivePage> createState() => _TtsImmersivePageState();
}

class _TtsImmersivePageState extends State<TtsImmersivePage> {
  static const _speedPresets = <double>[0.6, 0.8, 1.0, 1.2, 1.5, 1.8, 2.0];

  String _serviceLabel(BuildContext context) {
    final serviceId = Prefs().ttsService;
    if (serviceId == 'system') return '系统语音';
    return tts_svc.getTtsService(serviceId).getLabel(context);
  }

  Future<void> _returnToText() async {
    await TtsHandler().snapToCurrentPosition();
    if (mounted) Navigator.of(context).pop();
  }

  @override
  Widget build(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    final theme = Theme.of(context);
    final isDark = theme.brightness == Brightness.dark;
    final bgColor = isEInk
        ? Colors.white
        : (isDark ? const Color(0xFF0E0E10) : const Color(0xFFF6F6F9));
    final textColor = isEInk ? Colors.black : theme.colorScheme.onSurface;
    final secondary = appleSecondaryLabelColor(context);

    return Scaffold(
      backgroundColor: bgColor,
      body: SafeArea(
        child: ValueListenableBuilder<TtsSessionState>(
          valueListenable: TtsHandler().sessionNotifier,
          builder: (context, session, _) {
            final chapter = session.chapterTitle.trim().isNotEmpty
                ? session.chapterTitle.trim()
                : widget.book.title;
            final timerLabel = session.sleepTimerBadgeLabel;

            return Column(
              children: [
                // Top navigation bar
                Padding(
                  padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
                  child: Row(
                    children: [
                      TextButton.icon(
                        onPressed: _returnToText,
                        icon: Icon(
                          Icons.keyboard_arrow_down_rounded,
                          size: 24,
                          color: textColor,
                        ),
                        label: Text(
                          '回到正文',
                          style: TextStyle(
                            fontSize: 15,
                            fontWeight: FontWeight.w600,
                            color: textColor,
                          ),
                        ),
                      ),
                      const Spacer(),
                      if (timerLabel.isNotEmpty)
                        Container(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 10,
                            vertical: 4,
                          ),
                          decoration: BoxDecoration(
                            color: isEInk
                                ? Colors.black
                                : theme.colorScheme.primary
                                    .withValues(alpha: 0.12),
                            borderRadius:
                                BorderRadius.circular(isEInk ? 0 : 14),
                          ),
                          child: Text(
                            '定时 $timerLabel',
                            style: TextStyle(
                              fontSize: 12,
                              fontWeight: FontWeight.w600,
                              color: isEInk
                                  ? Colors.white
                                  : theme.colorScheme.primary,
                            ),
                          ),
                        ),
                    ],
                  ),
                ),

                const SizedBox(height: 10),

                // Book Cover + Title / Chapter
                Container(
                  decoration: isEInk
                      ? BoxDecoration(
                          border: Border.all(color: Colors.black, width: 1.5),
                        )
                      : BoxDecoration(
                          borderRadius: BorderRadius.circular(12),
                          boxShadow: [
                            BoxShadow(
                              color: Colors.black.withValues(
                                alpha: isDark ? 0.5 : 0.16,
                              ),
                              blurRadius: 24,
                              offset: const Offset(0, 10),
                            ),
                          ],
                        ),
                  child: BookCover(
                    book: widget.book,
                    width: 132,
                    height: 188,
                    radius: isEInk ? 0 : 12,
                  ),
                ),
                const SizedBox(height: 16),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 28),
                  child: Text(
                    widget.book.title,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    textAlign: TextAlign.center,
                    style: TextStyle(
                      fontSize: 19,
                      fontWeight: FontWeight.w700,
                      color: textColor,
                    ),
                  ),
                ),
                const SizedBox(height: 4),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 28),
                  child: Text(
                    chapter,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    textAlign: TextAlign.center,
                    style: TextStyle(fontSize: 13.5, color: secondary),
                  ),
                ),

                const SizedBox(height: 20),

                // Synchronized 3-line transcript area (tappable to jump back to text)
                Expanded(
                  child: GestureDetector(
                    onTap: _returnToText,
                    behavior: HitTestBehavior.opaque,
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 22),
                      child: AppleNoteSurfaceCard(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 18,
                          vertical: 18,
                        ),
                        child: Center(
                          child: SingleChildScrollView(
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                if (session.prevText.trim().isNotEmpty) ...[
                                  Text(
                                    session.prevText.trim(),
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    textAlign: TextAlign.center,
                                    style: TextStyle(
                                      fontSize: 14,
                                      height: 1.55,
                                      color: isEInk
                                          ? const Color(0xFF555555)
                                          : secondary.withValues(alpha: 0.72),
                                    ),
                                  ),
                                  const SizedBox(height: 14),
                                ],
                                Text(
                                  session.currentText.trim().isNotEmpty
                                      ? session.currentText.trim()
                                      : '等待朗读开始…',
                                  textAlign: TextAlign.center,
                                  style: TextStyle(
                                    fontSize: 17.5,
                                    height: 1.65,
                                    fontWeight: FontWeight.w700,
                                    color: isEInk
                                        ? Colors.black
                                        : theme.colorScheme.onSurface,
                                  ),
                                ),
                                if (session.nextText.trim().isNotEmpty) ...[
                                  const SizedBox(height: 14),
                                  Text(
                                    session.nextText.trim(),
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    textAlign: TextAlign.center,
                                    style: TextStyle(
                                      fontSize: 14,
                                      height: 1.55,
                                      color: isEInk
                                          ? const Color(0xFF555555)
                                          : secondary.withValues(alpha: 0.72),
                                    ),
                                  ),
                                ],
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),

                const SizedBox(height: 18),

                // Primary Transport Row
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 20),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                    children: [
                      _TransportIconButton(
                        icon: Icons.skip_previous_rounded,
                        tooltip: '上一章',
                        onTap: () => TtsHandler().playPrevChapter(),
                      ),
                      _TransportIconButton(
                        icon: Icons.replay_10_rounded,
                        tooltip: '上一句',
                        onTap: () => TtsHandler().playPrevious(),
                      ),
                      GestureDetector(
                        onTap: () {
                          if (session.isPlaying) {
                            audioHandler.pause();
                          } else {
                            audioHandler.play();
                          }
                        },
                        child: Container(
                          width: 68,
                          height: 68,
                          decoration: BoxDecoration(
                            color: isEInk
                                ? Colors.black
                                : theme.colorScheme.primary,
                            shape: isEInk ? BoxShape.rectangle : BoxShape.circle,
                            border: isEInk
                                ? Border.all(color: Colors.black, width: 1.5)
                                : null,
                          ),
                          child: Icon(
                            session.isPlaying
                                ? Icons.pause_rounded
                                : Icons.play_arrow_rounded,
                            size: 38,
                            color: isEInk
                                ? Colors.white
                                : theme.colorScheme.onPrimary,
                          ),
                        ),
                      ),
                      _TransportIconButton(
                        icon: Icons.forward_10_rounded,
                        tooltip: '下一句',
                        onTap: () => TtsHandler().playNext(),
                      ),
                      _TransportIconButton(
                        icon: Icons.skip_next_rounded,
                        tooltip: '下一章',
                        onTap: () => TtsHandler().playNextChapter(),
                      ),
                    ],
                  ),
                ),

                const SizedBox(height: 20),

                // Bottom utility bar: Speed / Sleep Timer / Voice / Stop
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.spaceAround,
                    children: [
                      _UtilityButton(
                        icon: Icons.speed_rounded,
                        label: '${session.rate.toStringAsFixed(1)}× 语速',
                        onTap: _showSpeedSheet,
                      ),
                      _UtilityButton(
                        icon: Icons.bedtime_outlined,
                        label: timerLabel.isEmpty ? '定时关闭' : timerLabel,
                        active: timerLabel.isNotEmpty,
                        onTap: _showTimerSheet,
                      ),
                      _UtilityButton(
                        icon: Icons.record_voice_over_outlined,
                        label: _serviceLabel(context),
                        onTap: _showVoiceSheet,
                      ),
                      _UtilityButton(
                        icon: Icons.stop_circle_outlined,
                        label: '结束听书',
                        onTap: () async {
                          final navigator = Navigator.of(context);
                          await audioHandler.stop();
                          if (mounted) navigator.pop();
                        },
                      ),
                    ],
                  ),
                ),
              ],
            );
          },
        ),
      ),
    );
  }

  Future<void> _showSpeedSheet() async {
    final isEInk = isSettingsEInkMode(context);
    await showModalBottomSheet<void>(
      context: context,
      backgroundColor:
          isEInk ? Colors.white : appleGroupedBackgroundColor(context),
      shape: isEInk
          ? const RoundedRectangleBorder(
              borderRadius: BorderRadius.zero,
              side: BorderSide(color: Colors.black, width: 1.5),
            )
          : const RoundedRectangleBorder(
              borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
            ),
      builder: (ctx) => StatefulBuilder(
        builder: (sheetCtx, setSheetState) {
          final current = TtsHandler().rate;
          return SafeArea(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(16, 14, 16, 20),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    '朗读语速 · ${current.toStringAsFixed(1)}×',
                    style: const TextStyle(
                      fontSize: 17,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                  const SizedBox(height: 12),
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: [
                      for (final preset in _speedPresets)
                        AppleNotesFilterPill(
                          label: '${preset.toStringAsFixed(1)}×',
                          selected: (current - preset).abs() < 0.05,
                          onTap: () {
                            TtsHandler().rate = preset;
                            setSheetState(() {});
                            if (mounted) setState(() {});
                          },
                        ),
                    ],
                  ),
                ],
              ),
            ),
          );
        },
      ),
    );
  }

  Future<void> _showTimerSheet() async {
    final isEInk = isSettingsEInkMode(context);
    await showModalBottomSheet<void>(
      context: context,
      backgroundColor:
          isEInk ? Colors.white : appleGroupedBackgroundColor(context),
      shape: isEInk
          ? const RoundedRectangleBorder(
              borderRadius: BorderRadius.zero,
              side: BorderSide(color: Colors.black, width: 1.5),
            )
          : const RoundedRectangleBorder(
              borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
            ),
      builder: (ctx) {
        final session = TtsHandler().sessionNotifier.value;
        return SafeArea(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(16, 14, 16, 20),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  '定时关闭',
                  style: TextStyle(fontSize: 17, fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 12),
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    AppleNotesFilterPill(
                      label: '不开启',
                      selected: session.sleepTimerMode == TtsSleepTimerMode.off,
                      onTap: () {
                        TtsHandler().cancelSleepTimer();
                        Navigator.pop(ctx);
                      },
                    ),
                    for (final mins in const [15, 30, 45, 60])
                      AppleNotesFilterPill(
                        label: '$mins 分钟',
                        selected: session.sleepTimerMode ==
                                TtsSleepTimerMode.minutes &&
                            session.sleepTimerMinutes == mins,
                        onTap: () {
                          TtsHandler().setSleepTimerMinutes(mins);
                          Navigator.pop(ctx);
                        },
                      ),
                    AppleNotesFilterPill(
                      label: '读完本章',
                      selected: session.sleepTimerMode ==
                          TtsSleepTimerMode.endOfChapter,
                      onTap: () {
                        TtsHandler().setSleepTimerEndOfChapter();
                        Navigator.pop(ctx);
                      },
                    ),
                  ],
                ),
              ],
            ),
          ),
        );
      },
    );
  }

  Future<void> _showVoiceSheet() async {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      builder: (_) => const FractionallySizedBox(
        heightFactor: 0.75,
        child: Padding(
          padding: EdgeInsets.only(top: 12),
          child: NarrateSettings(),
        ),
      ),
    );
    if (mounted) setState(() {});
  }
}

class _TransportIconButton extends StatelessWidget {
  const _TransportIconButton({
    required this.icon,
    required this.tooltip,
    required this.onTap,
  });

  final IconData icon;
  final String tooltip;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    return IconButton(
      tooltip: tooltip,
      iconSize: 30,
      constraints: BoxConstraints.tightFor(
        width: isEInk ? 56 : 48,
        height: isEInk ? 56 : 48,
      ),
      color: isEInk ? Colors.black : Theme.of(context).colorScheme.onSurface,
      onPressed: onTap,
      icon: Icon(icon),
    );
  }
}

class _UtilityButton extends StatelessWidget {
  const _UtilityButton({
    required this.icon,
    required this.label,
    required this.onTap,
    this.active = false,
  });

  final IconData icon;
  final String label;
  final VoidCallback onTap;
  final bool active;

  @override
  Widget build(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    final theme = Theme.of(context);
    final color = active
        ? (isEInk ? Colors.black : theme.colorScheme.primary)
        : (isEInk ? Colors.black : appleSecondaryLabelColor(context));
    return InkWell(
      borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
      splashFactory: isEInk ? NoSplash.splashFactory : null,
      onTap: onTap,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 22, color: color),
            const SizedBox(height: 4),
            Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontSize: 12,
                fontWeight: active ? FontWeight.w600 : FontWeight.w500,
                color: color,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
