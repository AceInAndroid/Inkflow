import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/main.dart';
import 'package:anx_reader/service/tts/models/tts_session_state.dart';
import 'package:anx_reader/service/tts/tts_handler.dart';
import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:flutter/material.dart';
import 'package:pointer_interceptor/pointer_interceptor.dart';

/// State 1 of the redesigned 3-state TTS UX:
/// A sleek Apple/WeRead-inspired floating mini-player capsule anchored near the
/// bottom of the reader while reading along, plus a contextual free-browse bar
/// (`回到朗读处` | `从当前页朗读`) whenever the user manually flips away.
class TtsMiniPlayerBar extends StatefulWidget {
  const TtsMiniPlayerBar({
    super.key,
    this.onOpenPanel,
    this.onOpenImmersive,
  });

  final VoidCallback? onOpenPanel;
  final VoidCallback? onOpenImmersive;

  @override
  State<TtsMiniPlayerBar> createState() => _TtsMiniPlayerBarState();
}

class _TtsMiniPlayerBarState extends State<TtsMiniPlayerBar>
    with SingleTickerProviderStateMixin {
  late final AnimationController _waveController;

  @override
  void initState() {
    super.initState();
    _waveController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 900),
    );
  }

  @override
  void dispose() {
    _waveController.dispose();
    super.dispose();
  }

  void _syncWave(bool shouldAnimate) {
    if (shouldAnimate) {
      if (!_waveController.isAnimating) {
        _waveController.repeat(reverse: true);
      }
    } else if (_waveController.isAnimating) {
      _waveController.stop();
    }
  }

  @override
  Widget build(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    final theme = Theme.of(context);
    final isDark = theme.brightness == Brightness.dark;

    return ValueListenableBuilder<TtsSessionState>(
      valueListenable: TtsHandler().sessionNotifier,
      builder: (context, session, _) {
        final active = session.isActive;
        final animateWave =
            session.isPlaying && !isEInk && !Prefs().reduceMotion;
        _syncWave(animateWave);

        if (!active) {
          return const SizedBox.shrink();
        }

        final surfaceColor = isEInk
            ? Colors.white
            : (isDark ? const Color(0xFF1C1C1E) : Colors.white);
        final borderColor = isEInk
            ? Colors.black
            : (isDark
                ? const Color(0xFF38383A)
                : Colors.black.withValues(alpha: 0.08));
        final textColor = isEInk ? Colors.black : theme.colorScheme.onSurface;
        final secondaryColor = appleSecondaryLabelColor(context);
        final rateLabel = '${session.rate.toStringAsFixed(1)}×';
        final timerLabel = session.sleepTimerBadgeLabel;
        final preview = session.currentText.trim().isNotEmpty
            ? session.currentText.trim()
            : (session.chapterTitle.trim().isNotEmpty
                ? session.chapterTitle.trim()
                : '正在听书');

        return PointerInterceptor(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              // Contextual Free-Browse Return Bar when user manually turned pages
              if (!session.isFollowing) ...[
                _FreeBrowseBar(isEInk: isEInk),
                const SizedBox(height: 8),
              ],
              // Main floating mini-player capsule
              ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 460),
                child: Container(
                  height: isEInk ? 56 : 54,
                  decoration: BoxDecoration(
                    color: surfaceColor,
                    borderRadius: BorderRadius.circular(isEInk ? 0 : 28),
                    border: Border.all(
                      color: borderColor,
                      width: isEInk ? 1.5 : 0.8,
                    ),
                    boxShadow: isEInk
                        ? null
                        : [
                            BoxShadow(
                              color: Colors.black.withValues(
                                alpha: isDark ? 0.42 : 0.12,
                              ),
                              blurRadius: 18,
                              offset: const Offset(0, 6),
                            ),
                          ],
                  ),
                  child: Row(
                    children: [
                      const SizedBox(width: 12),
                      // Left indicator (equalizer wave on OLED, static icon on E-INK)
                      GestureDetector(
                        onTap: widget.onOpenImmersive ?? widget.onOpenPanel,
                        behavior: HitTestBehavior.opaque,
                        child: SizedBox(
                          width: 28,
                          height: 28,
                          child: Center(
                            child: isEInk
                                ? Icon(
                                    session.isPlaying
                                        ? Icons.volume_up_rounded
                                        : Icons.pause_rounded,
                                    size: 20,
                                    color: Colors.black,
                                  )
                                : _AnimatedWaveBars(
                                    controller: _waveController,
                                    playing: session.isPlaying,
                                    color: theme.colorScheme.primary,
                                  ),
                          ),
                        ),
                      ),
                      const SizedBox(width: 8),
                      // Center tappable text + meta badges -> opens full TTS sheet
                      Expanded(
                        child: GestureDetector(
                          onTap: widget.onOpenPanel,
                          behavior: HitTestBehavior.opaque,
                          child: Column(
                            mainAxisAlignment: MainAxisAlignment.center,
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                preview,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(
                                  fontSize: 13.5,
                                  fontWeight: FontWeight.w600,
                                  color: textColor,
                                ),
                              ),
                              const SizedBox(height: 1),
                              Row(
                                children: [
                                  Text(
                                    '语速 $rateLabel',
                                    style: TextStyle(
                                      fontSize: 11.5,
                                      color: secondaryColor,
                                    ),
                                  ),
                                  if (timerLabel.isNotEmpty) ...[
                                    Text(
                                      ' · 定时 $timerLabel',
                                      style: TextStyle(
                                        fontSize: 11.5,
                                        fontWeight: FontWeight.w500,
                                        color: isEInk
                                            ? Colors.black
                                            : theme.colorScheme.primary,
                                      ),
                                    ),
                                  ],
                                  if (session.tapToRead) ...[
                                    Text(
                                      ' · 点哪读哪',
                                      style: TextStyle(
                                        fontSize: 11.5,
                                        color: secondaryColor,
                                      ),
                                    ),
                                  ],
                                ],
                              ),
                            ],
                          ),
                        ),
                      ),
                      // Play / Pause primary pill button
                      SizedBox(
                        width: 42,
                        height: 42,
                        child: IconButton(
                          padding: EdgeInsets.zero,
                          tooltip: session.isPlaying ? '暂停' : '继续播放',
                          onPressed: () {
                            if (session.isPlaying) {
                              audioHandler.pause();
                            } else {
                              audioHandler.play();
                            }
                          },
                          icon: Icon(
                            session.isPlaying
                                ? Icons.pause_circle_filled_rounded
                                : Icons.play_circle_filled_rounded,
                            size: 32,
                            color: isEInk
                                ? Colors.black
                                : theme.colorScheme.primary,
                          ),
                        ),
                      ),
                      // Close / Stop button
                      SizedBox(
                        width: 38,
                        height: 42,
                        child: IconButton(
                          padding: EdgeInsets.zero,
                          tooltip: '停止听书',
                          onPressed: () => audioHandler.stop(),
                          icon: Icon(
                            Icons.close_rounded,
                            size: 20,
                            color: secondaryColor,
                          ),
                        ),
                      ),
                      const SizedBox(width: 4),
                    ],
                  ),
                ),
              ),
            ],
          ),
        );
      },
    );
  }
}

class _FreeBrowseBar extends StatelessWidget {
  const _FreeBrowseBar({required this.isEInk});

  final bool isEInk;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final isDark = theme.brightness == Brightness.dark;
    final radius = BorderRadius.circular(isEInk ? 0 : 20);

    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        GestureDetector(
          onTap: () => TtsHandler().snapToCurrentPosition(),
          child: Container(
            height: isEInk ? 42 : 36,
            padding: const EdgeInsets.symmetric(horizontal: 14),
            decoration: BoxDecoration(
              color: isEInk ? Colors.black : theme.colorScheme.primary,
              borderRadius: radius,
              border: isEInk ? Border.all(color: Colors.black, width: 1.5) : null,
            ),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(
                  Icons.my_location_rounded,
                  size: 15,
                  color: isEInk ? Colors.white : theme.colorScheme.onPrimary,
                ),
                const SizedBox(width: 6),
                Text(
                  '回到朗读处',
                  style: TextStyle(
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    color: isEInk ? Colors.white : theme.colorScheme.onPrimary,
                  ),
                ),
              ],
            ),
          ),
        ),
        const SizedBox(width: 8),
        GestureDetector(
          onTap: () => TtsHandler().startFromCurrentPage(),
          child: Container(
            height: isEInk ? 42 : 36,
            padding: const EdgeInsets.symmetric(horizontal: 14),
            decoration: BoxDecoration(
              color: isEInk
                  ? Colors.white
                  : (isDark ? const Color(0xFF2C2C2E) : Colors.white),
              borderRadius: radius,
              border: Border.all(
                color: isEInk
                    ? Colors.black
                    : (isDark
                        ? const Color(0xFF48484A)
                        : Colors.black.withValues(alpha: 0.12)),
                width: isEInk ? 1.5 : 0.8,
              ),
            ),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(
                  Icons.play_arrow_rounded,
                  size: 16,
                  color: isEInk ? Colors.black : theme.colorScheme.onSurface,
                ),
                const SizedBox(width: 4),
                Text(
                  '从当前页朗读',
                  style: TextStyle(
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    color: isEInk ? Colors.black : theme.colorScheme.onSurface,
                  ),
                ),
              ],
            ),
          ),
        ),
      ],
    );
  }
}

class _AnimatedWaveBars extends StatelessWidget {
  const _AnimatedWaveBars({
    required this.controller,
    required this.playing,
    required this.color,
  });

  final AnimationController controller;
  final bool playing;
  final Color color;

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: controller,
      builder: (context, _) {
        final t = playing ? controller.value : 0.2;
        final h1 = 6 + 10 * t;
        final h2 = 16 - 9 * t;
        final h3 = 8 + 8 * ((t + 0.5) % 1.0);
        return Row(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.end,
          children: [
            _bar(h1),
            const SizedBox(width: 2.5),
            _bar(h2),
            const SizedBox(width: 2.5),
            _bar(h3),
          ],
        );
      },
    );
  }

  Widget _bar(double height) => Container(
        width: 3,
        height: height,
        decoration: BoxDecoration(
          color: color,
          borderRadius: BorderRadius.circular(1.5),
        ),
      );
}
