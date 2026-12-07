import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/main.dart';
import 'package:anx_reader/page/book_player/epub_player.dart';
import 'package:anx_reader/page/settings_page/narrate.dart';
import 'package:anx_reader/page/tts_immersive_page.dart';
import 'package:anx_reader/service/tts/base_tts.dart';
import 'package:anx_reader/service/tts/models/tts_session_state.dart';
import 'package:anx_reader/service/tts/tts_handler.dart';
import 'package:anx_reader/service/tts/tts_service.dart' as tts_svc;
import 'package:anx_reader/widgets/bookshelf/book_cover.dart';
import 'package:anx_reader/widgets/reading_note/apple_notes_ui.dart';
import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:flutter/material.dart';

enum _TtsInlinePanel { none, speed, timer, more }

/// State 2 of the redesigned 3-state TTS UX:
/// Apple / WeRead-inspired bottom control panel replacing the legacy slider
/// wall, with live sentence preview, quick speed/timer/voice/more tabs,
/// persistent sleep timer (including End-of-Chapter), tap-to-read toggle, and
/// 1-tap entry to full-screen "专注听书" immersive mode.
class TtsWidget extends StatefulWidget {
  const TtsWidget({
    super.key,
    required this.epubPlayerKey,
    this.onClosePanel,
  });

  final GlobalKey<EpubPlayerState> epubPlayerKey;
  final VoidCallback? onClosePanel;

  @override
  State<TtsWidget> createState() => _TtsWidgetState();
}

class _TtsWidgetState extends State<TtsWidget> {
  static const _speedPresets = <double>[0.6, 0.8, 1.0, 1.2, 1.5, 1.8, 2.0];
  _TtsInlinePanel _activePanel = _TtsInlinePanel.none;

  @override
  void initState() {
    super.initState();
    final player = widget.epubPlayerKey.currentState;
    if (player != null &&
        TtsHandler().ttsStateNotifier.value == TtsStateEnum.stopped) {
      TtsHandler()
          .init(
            player.initTts,
            player.ttsNext,
            player.ttsPrev,
          )
          .then((_) => audioHandler.play());
    } else {
      player?.syncTtsVisualOptions();
    }
  }

  String _serviceLabel(BuildContext context) {
    final serviceId = Prefs().ttsService;
    if (serviceId == 'system') {
      return L10n.of(context).ttsTypeSystem;
    }
    return tts_svc.getTtsService(serviceId).getLabel(context);
  }

  void _togglePanel(_TtsInlinePanel target) {
    setState(() {
      _activePanel = _activePanel == target ? _TtsInlinePanel.none : target;
    });
  }

  Future<void> _openVoiceSettings() async {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      builder: (_) => const FractionallySizedBox(
        heightFactor: 0.72,
        child: Padding(
          padding: EdgeInsets.only(top: 12),
          child: NarrateSettings(),
        ),
      ),
    );
    if (mounted) {
      await widget.epubPlayerKey.currentState?.syncTtsVisualOptions();
      setState(() {});
    }
  }

  void _openImmersiveMode() {
    final book = widget.epubPlayerKey.currentState?.book;
    if (book == null) return;
    widget.onClosePanel?.call();
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => TtsImmersivePage(book: book),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    final theme = Theme.of(context);
    final secondary = appleSecondaryLabelColor(context);
    final player = widget.epubPlayerKey.currentState;
    final book = player?.book;

    return ValueListenableBuilder<TtsSessionState>(
      valueListenable: TtsHandler().sessionNotifier,
      builder: (context, session, _) {
        final chapter = session.chapterTitle.trim().isNotEmpty
            ? session.chapterTitle.trim()
            : (player?.chapterTitle ?? L10n.of(context).ttsNarrator);
        final currentLine = session.currentText.trim().isNotEmpty
            ? session.currentText.trim()
            : '正在准备原文朗读…';
        final rateLabel = '${session.rate.toStringAsFixed(1)}×';
        final timerLabel = session.sleepTimerBadgeLabel;

        return Container(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 14),
          color: isEInk ? Colors.white : null,
          child: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
              // 1. Header Card: mini cover + chapter + live sentence + Immersive button
              AppleNoteSurfaceCard(
                padding: const EdgeInsets.all(12),
                onTap: book != null ? _openImmersiveMode : null,
                child: Row(
                  children: [
                    if (book != null) ...[
                      Container(
                        decoration: isEInk
                            ? BoxDecoration(
                                border:
                                    Border.all(color: Colors.black, width: 1),
                              )
                            : null,
                        child: BookCover(
                          book: book,
                          width: 38,
                          height: 52,
                          radius: isEInk ? 0 : 5,
                        ),
                      ),
                      const SizedBox(width: 12),
                    ],
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            chapter,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontSize: 12.5,
                              fontWeight: FontWeight.w600,
                              color: secondary,
                            ),
                          ),
                          const SizedBox(height: 3),
                          Text(
                            currentLine,
                            maxLines: 2,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontSize: 14,
                              height: 1.4,
                              fontWeight: FontWeight.w500,
                              color: isEInk
                                  ? Colors.black
                                  : theme.colorScheme.onSurface,
                            ),
                          ),
                        ],
                      ),
                    ),
                    if (book != null) ...[
                      const SizedBox(width: 8),
                      AppleNotesFilterPill(
                        label: '专注听书',
                        icon: Icons.open_in_full_rounded,
                        selected: false,
                        onTap: _openImmersiveMode,
                      ),
                    ],
                  ],
                ),
              ),

              if (!session.isFollowing) ...[
                const SizedBox(height: 10),
                Row(
                  children: [
                    Expanded(
                      child: SizedBox(
                        height: isEInk ? 44 : 38,
                        child: FilledButton.icon(
                          style: isEInk
                              ? FilledButton.styleFrom(
                                  backgroundColor: Colors.black,
                                  foregroundColor: Colors.white,
                                  shape: const RoundedRectangleBorder(),
                                )
                              : null,
                          onPressed: () => TtsHandler().snapToCurrentPosition(),
                          icon: const Icon(Icons.my_location_rounded, size: 16),
                          label: const Text('回到朗读处'),
                        ),
                      ),
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: SizedBox(
                        height: isEInk ? 44 : 38,
                        child: OutlinedButton.icon(
                          style: isEInk
                              ? OutlinedButton.styleFrom(
                                  foregroundColor: Colors.black,
                                  side: const BorderSide(
                                    color: Colors.black,
                                    width: 1.3,
                                  ),
                                  shape: const RoundedRectangleBorder(),
                                )
                              : null,
                          onPressed: () => TtsHandler().startFromCurrentPage(),
                          icon: const Icon(Icons.play_arrow_rounded, size: 18),
                          label: const Text('从当前页朗读'),
                        ),
                      ),
                    ),
                  ],
                ),
              ],

              const SizedBox(height: 14),

              // 2. Primary 5-button Transport Controls
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                children: [
                  _TransportButton(
                    icon: Icons.skip_previous_rounded,
                    tooltip: '上一章',
                    onTap: () => TtsHandler().playPrevChapter(),
                  ),
                  _TransportButton(
                    icon: Icons.chevron_left_rounded,
                    tooltip: '上一句',
                    iconSize: 30,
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
                      width: isEInk ? 58 : 56,
                      height: isEInk ? 58 : 56,
                      decoration: BoxDecoration(
                        color:
                            isEInk ? Colors.black : theme.colorScheme.primary,
                        shape: isEInk ? BoxShape.rectangle : BoxShape.circle,
                        border: isEInk
                            ? Border.all(color: Colors.black, width: 1.5)
                            : null,
                      ),
                      child: Icon(
                        session.isPlaying
                            ? Icons.pause_rounded
                            : Icons.play_arrow_rounded,
                        size: 34,
                        color:
                            isEInk ? Colors.white : theme.colorScheme.onPrimary,
                      ),
                    ),
                  ),
                  _TransportButton(
                    icon: Icons.chevron_right_rounded,
                    tooltip: '下一句',
                    iconSize: 30,
                    onTap: () => TtsHandler().playNext(),
                  ),
                  _TransportButton(
                    icon: Icons.skip_next_rounded,
                    tooltip: '下一章',
                    onTap: () => TtsHandler().playNextChapter(),
                  ),
                ],
              ),

              const SizedBox(height: 14),

              // 3. 4-Tile Apple/WeRead Quick Control Strip
              Row(
                children: [
                  Expanded(
                    child: _QuickTile(
                      icon: Icons.speed_rounded,
                      label: rateLabel,
                      caption: '语速',
                      selected: _activePanel == _TtsInlinePanel.speed,
                      onTap: () => _togglePanel(_TtsInlinePanel.speed),
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: _QuickTile(
                      icon: Icons.bedtime_outlined,
                      label: timerLabel.isEmpty ? '关闭' : timerLabel,
                      caption: '定时',
                      selected: _activePanel == _TtsInlinePanel.timer ||
                          timerLabel.isNotEmpty,
                      onTap: () => _togglePanel(_TtsInlinePanel.timer),
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: _QuickTile(
                      icon: Icons.record_voice_over_outlined,
                      label: _serviceLabel(context),
                      caption: '声音',
                      selected: false,
                      onTap: _openVoiceSettings,
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: _QuickTile(
                      icon: Icons.tune_rounded,
                      label: '调节',
                      caption: '更多',
                      selected: _activePanel == _TtsInlinePanel.more,
                      onTap: () => _togglePanel(_TtsInlinePanel.more),
                    ),
                  ),
                ],
              ),

              // 4. Contextual Inline Sub-panel (Speed / Timer / More)
              if (_activePanel != _TtsInlinePanel.none) ...[
                const SizedBox(height: 12),
                _buildInlineSubPanel(context, session),
              ],
            ],
          ),
          ),
        );
      },
    );
  }

  Widget _buildInlineSubPanel(BuildContext context, TtsSessionState session) {
    final isEInk = isSettingsEInkMode(context);
    final secondary = appleSecondaryLabelColor(context);

    switch (_activePanel) {
      case _TtsInlinePanel.speed:
        final currentRate = session.rate;
        return AppleNoteSurfaceCard(
          padding: const EdgeInsets.all(12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (final preset in _speedPresets)
                    AppleNotesFilterPill(
                      label: '${preset.toStringAsFixed(1)}×',
                      selected: (currentRate - preset).abs() < 0.05,
                      onTap: () => setState(() {
                        TtsHandler().rate = preset;
                      }),
                    ),
                ],
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  Text('微调', style: TextStyle(fontSize: 12.5, color: secondary)),
                  Expanded(
                    child: Slider(
                      value: currentRate.clamp(0.2, 2.0),
                      min: 0.2,
                      max: 2.0,
                      divisions: 18,
                      label: '${currentRate.toStringAsFixed(1)}×',
                      onChanged: (value) => setState(() {
                        TtsHandler().rate = value;
                      }),
                    ),
                  ),
                  Text(
                    '${currentRate.toStringAsFixed(1)}×',
                    style: const TextStyle(
                      fontSize: 13,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ],
              ),
            ],
          ),
        );

      case _TtsInlinePanel.timer:
        return AppleNoteSurfaceCard(
          padding: const EdgeInsets.all(12),
          child: Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              AppleNotesFilterPill(
                label: '不开启',
                selected: session.sleepTimerMode == TtsSleepTimerMode.off,
                onTap: () => TtsHandler().cancelSleepTimer(),
              ),
              for (final mins in const [15, 30, 45, 60])
                AppleNotesFilterPill(
                  label: '$mins 分钟',
                  selected:
                      session.sleepTimerMode == TtsSleepTimerMode.minutes &&
                          session.sleepTimerMinutes == mins,
                  onTap: () => TtsHandler().setSleepTimerMinutes(mins),
                ),
              AppleNotesFilterPill(
                label: '读完本章',
                selected:
                    session.sleepTimerMode == TtsSleepTimerMode.endOfChapter,
                onTap: () => TtsHandler().setSleepTimerEndOfChapter(),
              ),
            ],
          ),
        );

      case _TtsInlinePanel.more:
        return AppleNoteSurfaceCard(
          padding: const EdgeInsets.all(12),
          child: Column(
            children: [
              Row(
                children: [
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Text(
                          '点按正文跳转朗读',
                          style: TextStyle(
                            fontSize: 14,
                            fontWeight: FontWeight.w500,
                          ),
                        ),
                        Text(
                          '开启后听书期间单击任意句子即可从该句起读',
                          style: TextStyle(fontSize: 11.5, color: secondary),
                        ),
                      ],
                    ),
                  ),
                  Switch.adaptive(
                    value: session.tapToRead,
                    onChanged: (v) => TtsHandler().setTapToRead(v),
                  ),
                ],
              ),
              if (!isEInk) ...[
                Divider(
                  height: 12,
                  thickness: 0.5,
                  color: appleGroupedDividerColor(context),
                ),
                Row(
                  children: [
                    const Expanded(
                      child: Text(
                        '逐词跟读高亮',
                        style: TextStyle(
                          fontSize: 14,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                    ),
                    Switch.adaptive(
                      value: session.wordHighlight,
                      onChanged: (v) => TtsHandler().setWordHighlight(v),
                    ),
                  ],
                ),
                const SizedBox(height: 6),
                AppleNotesSegmentedControl<TtsHighlightStyle>(
                  segments: const [
                    (TtsHighlightStyle.background, '柔和底色高亮'),
                    (TtsHighlightStyle.underline, '简洁底部下划线'),
                  ],
                  selected: session.highlightStyle,
                  onChanged: (style) => TtsHandler().setHighlightStyle(style),
                ),
              ],
              const SizedBox(height: 8),
              Row(
                children: [
                  Text(
                    L10n.of(context).ttsVolume,
                    style: TextStyle(fontSize: 12.5, color: secondary),
                  ),
                  Expanded(
                    child: Slider(
                      value: TtsHandler().volume.clamp(0.0, 1.0),
                      min: 0.0,
                      max: 1.0,
                      divisions: 10,
                      onChanged: (v) => setState(() {
                        TtsHandler().volume = v;
                      }),
                    ),
                  ),
                  Text(
                    L10n.of(context).ttsPitch,
                    style: TextStyle(fontSize: 12.5, color: secondary),
                  ),
                  Expanded(
                    child: Slider(
                      value: TtsHandler().pitch.clamp(0.5, 2.0),
                      min: 0.5,
                      max: 2.0,
                      divisions: 15,
                      onChanged: (v) => setState(() {
                        TtsHandler().pitch = v;
                      }),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 6),
              SizedBox(
                width: double.infinity,
                height: isEInk ? 46 : 40,
                child: OutlinedButton.icon(
                  style: isEInk
                      ? OutlinedButton.styleFrom(
                          foregroundColor: Colors.black,
                          side: const BorderSide(color: Colors.black, width: 1.3),
                          shape: const RoundedRectangleBorder(),
                        )
                      : OutlinedButton.styleFrom(
                          foregroundColor: Theme.of(context).colorScheme.error,
                        ),
                  onPressed: () {
                    audioHandler.stop();
                    widget.onClosePanel?.call();
                  },
                  icon: const Icon(Icons.stop_circle_outlined, size: 18),
                  label: const Text('停止听书'),
                ),
              ),
            ],
          ),
        );

      case _TtsInlinePanel.none:
        return const SizedBox.shrink();
    }
  }
}

class _TransportButton extends StatelessWidget {
  const _TransportButton({
    required this.icon,
    required this.tooltip,
    required this.onTap,
    this.iconSize = 26,
  });

  final IconData icon;
  final String tooltip;
  final VoidCallback onTap;
  final double iconSize;

  @override
  Widget build(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    return IconButton(
      tooltip: tooltip,
      iconSize: iconSize,
      constraints: BoxConstraints.tightFor(
        width: isEInk ? 52 : 46,
        height: isEInk ? 52 : 46,
      ),
      color: isEInk ? Colors.black : Theme.of(context).colorScheme.onSurface,
      onPressed: onTap,
      icon: Icon(icon),
    );
  }
}

class _QuickTile extends StatelessWidget {
  const _QuickTile({
    required this.icon,
    required this.label,
    required this.caption,
    required this.selected,
    required this.onTap,
  });

  final IconData icon;
  final String label;
  final String caption;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    final theme = Theme.of(context);
    final isDark = theme.brightness == Brightness.dark;
    final secondary = appleSecondaryLabelColor(context);

    final Color bg;
    final Color fg;
    final Border border;
    if (isEInk) {
      bg = selected ? Colors.black : Colors.white;
      fg = selected ? Colors.white : Colors.black;
      border = Border.all(color: Colors.black, width: 1.3);
    } else if (selected) {
      bg = theme.colorScheme.primary.withValues(alpha: isDark ? 0.22 : 0.12);
      fg = theme.colorScheme.primary;
      border = Border.all(
        color: theme.colorScheme.primary.withValues(alpha: 0.35),
        width: 1,
      );
    } else {
      bg = isDark ? const Color(0xFF1C1C1E) : Colors.white;
      fg = theme.colorScheme.onSurface;
      border = Border.all(
        color: isDark
            ? const Color(0xFF38383A)
            : Colors.black.withValues(alpha: 0.06),
        width: 0.8,
      );
    }

    return GestureDetector(
      onTap: onTap,
      behavior: HitTestBehavior.opaque,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 9),
        decoration: BoxDecoration(
          color: bg,
          borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
          border: border,
        ),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 18, color: fg),
            const SizedBox(height: 4),
            Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontSize: 12.5,
                fontWeight: FontWeight.w600,
                color: fg,
              ),
            ),
            Text(
              caption,
              maxLines: 1,
              style: TextStyle(
                fontSize: 10.5,
                color: isEInk
                    ? (selected ? Colors.white : const Color(0xFF222222))
                    : secondary,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
