import 'package:anx_reader/service/tts/base_tts.dart';

enum TtsSleepTimerMode { off, minutes, endOfChapter }

enum TtsHighlightStyle { background, underline }

class TtsSentenceDetail {
  const TtsSentenceDetail({
    required this.text,
    this.cfi,
    this.prevText = '',
    this.nextText = '',
    this.chapterTitle = '',
    this.chapterChanged = false,
    this.sentenceIndex = 0,
  });

  final String text;
  final String? cfi;
  final String prevText;
  final String nextText;
  final String chapterTitle;
  final bool chapterChanged;
  final int sentenceIndex;

  bool get isEmpty => text.trim().isEmpty;

  static TtsSentenceDetail? fromDynamic(dynamic raw) {
    if (raw is! Map) return null;
    final text = raw['text']?.toString() ?? '';
    if (text.trim().isEmpty) return null;
    return TtsSentenceDetail(
      text: text,
      cfi: raw['cfi']?.toString(),
      prevText: raw['prevText']?.toString() ?? '',
      nextText: raw['nextText']?.toString() ?? '',
      chapterTitle: raw['chapterTitle']?.toString() ?? '',
      chapterChanged: raw['chapterChanged'] == true,
      sentenceIndex: (raw['sentenceIndex'] as num?)?.toInt() ?? 0,
    );
  }
}

class TtsSessionState {
  const TtsSessionState({
    this.state = TtsStateEnum.stopped,
    this.currentText = '',
    this.prevText = '',
    this.nextText = '',
    this.currentCfi,
    this.chapterTitle = '',
    this.isFollowing = true,
    this.tapToRead = false,
    this.sleepTimerMode = TtsSleepTimerMode.off,
    this.sleepTimerMinutes = 0,
    this.sleepRemaining = Duration.zero,
    this.highlightStyle = TtsHighlightStyle.background,
    this.wordHighlight = true,
    this.rate = 0.6,
  });

  final TtsStateEnum state;
  final String currentText;
  final String prevText;
  final String nextText;
  final String? currentCfi;
  final String chapterTitle;
  final bool isFollowing;
  final bool tapToRead;
  final TtsSleepTimerMode sleepTimerMode;
  final int sleepTimerMinutes;
  final Duration sleepRemaining;
  final TtsHighlightStyle highlightStyle;
  final bool wordHighlight;
  final double rate;

  bool get isPlaying => state == TtsStateEnum.playing;
  bool get isPaused => state == TtsStateEnum.paused;
  bool get isActive => isPlaying || isPaused;

  String get sleepTimerBadgeLabel {
    switch (sleepTimerMode) {
      case TtsSleepTimerMode.off:
        return '';
      case TtsSleepTimerMode.endOfChapter:
        return '本章末';
      case TtsSleepTimerMode.minutes:
        final totalSecs = sleepRemaining.inSeconds;
        if (totalSecs <= 0) return '';
        final mins = totalSecs ~/ 60;
        final secs = totalSecs % 60;
        if (mins >= 1) {
          return '${mins.toString().padLeft(2, '0')}:${secs.toString().padLeft(2, '0')}';
        }
        return '00:${secs.toString().padLeft(2, '0')}';
    }
  }

  TtsSessionState copyWith({
    TtsStateEnum? state,
    String? currentText,
    String? prevText,
    String? nextText,
    String? currentCfi,
    bool clearCfi = false,
    String? chapterTitle,
    bool? isFollowing,
    bool? tapToRead,
    TtsSleepTimerMode? sleepTimerMode,
    int? sleepTimerMinutes,
    Duration? sleepRemaining,
    TtsHighlightStyle? highlightStyle,
    bool? wordHighlight,
    double? rate,
  }) =>
      TtsSessionState(
        state: state ?? this.state,
        currentText: currentText ?? this.currentText,
        prevText: prevText ?? this.prevText,
        nextText: nextText ?? this.nextText,
        currentCfi: clearCfi ? null : (currentCfi ?? this.currentCfi),
        chapterTitle: chapterTitle ?? this.chapterTitle,
        isFollowing: isFollowing ?? this.isFollowing,
        tapToRead: tapToRead ?? this.tapToRead,
        sleepTimerMode: sleepTimerMode ?? this.sleepTimerMode,
        sleepTimerMinutes: sleepTimerMinutes ?? this.sleepTimerMinutes,
        sleepRemaining: sleepRemaining ?? this.sleepRemaining,
        highlightStyle: highlightStyle ?? this.highlightStyle,
        wordHighlight: wordHighlight ?? this.wordHighlight,
        rate: rate ?? this.rate,
      );
}
