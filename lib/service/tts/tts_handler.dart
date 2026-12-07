import 'dart:async';

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/page/reading_page.dart';
import 'package:anx_reader/service/tts/base_tts.dart';
import 'package:anx_reader/service/tts/models/tts_session_state.dart';
import 'package:anx_reader/service/tts/tts_factory.dart';
import 'package:anx_reader/utils/toast/common.dart';
import 'package:audio_service/audio_service.dart';
import 'package:audio_session/audio_session.dart';
import 'package:flutter/material.dart';

class TtsHandler extends BaseAudioHandler with QueueHandler, SeekHandler {
  final TtsFactory _ttsFactory = TtsFactory();

  static final TtsHandler _instance = TtsHandler._internal();

  factory TtsHandler() {
    return _instance;
  }

  TtsHandler._internal() {
    _initAudioSession();
    _attachTtsListeners();
  }

  BaseTts get tts => _ttsFactory.current;

  final ValueNotifier<TtsSessionState> sessionNotifier =
      ValueNotifier<TtsSessionState>(const TtsSessionState());

  Function? _getCurrentText;
  Function? _getNextText;
  Function? _getPrevText;
  BaseTts? _attachedTts;
  Timer? _sleepTimer;

  void _attachTtsListeners() {
    final current = tts;
    if (_attachedTts == current) return;
    _attachedTts?.ttsStateNotifier.removeListener(_onTtsEngineStateChanged);
    _attachedTts = current;
    current.ttsStateNotifier.addListener(_onTtsEngineStateChanged);
    current.onSentenceActive = _handleSentenceActive;
    current.onChapterBoundaryReached = _handleChapterBoundary;
    _syncPrefsIntoSession();
  }

  void _syncPrefsIntoSession() {
    try {
      final style = Prefs().ttsHighlightStyle == 'underline'
          ? TtsHighlightStyle.underline
          : TtsHighlightStyle.background;
      sessionNotifier.value = sessionNotifier.value.copyWith(
        tapToRead: Prefs().ttsTapToRead,
        highlightStyle: style,
        wordHighlight: Prefs().ttsWordHighlight,
        rate: Prefs().ttsRate,
      );
    } catch (_) {}
  }

  Future<bool> _handleChapterBoundary(TtsSentenceDetail nextChapterFirst) async {
    if (sessionNotifier.value.sleepTimerMode ==
        TtsSleepTimerMode.endOfChapter) {
      cancelSleepTimer();
      AnxToast.show('本章已朗读完毕，已自动停止');
      unawaited(stop());
      return false;
    }
    return true;
  }

  void _onTtsEngineStateChanged() {
    final nextState = tts.ttsStateNotifier.value;
    if (nextState == TtsStateEnum.stopped) {
      sessionNotifier.value = sessionNotifier.value.copyWith(
        state: TtsStateEnum.stopped,
        isFollowing: true,
      );
    } else {
      sessionNotifier.value = sessionNotifier.value.copyWith(state: nextState);
    }
  }

  Future<bool> _handleSentenceActive(TtsSentenceDetail detail) async {
    if (detail.chapterChanged &&
        sessionNotifier.value.sleepTimerMode ==
            TtsSleepTimerMode.endOfChapter) {
      cancelSleepTimer();
      AnxToast.show('本章已朗读完毕，已自动停止');
      unawaited(stop());
      return false;
    }

    final resolvedChapter = detail.chapterTitle.isNotEmpty
        ? detail.chapterTitle
        : (epubPlayerKey.currentState?.chapterTitle ??
            sessionNotifier.value.chapterTitle);

    final chapterUpdated =
        resolvedChapter.isNotEmpty &&
        resolvedChapter != sessionNotifier.value.chapterTitle;

    sessionNotifier.value = sessionNotifier.value.copyWith(
      state: TtsStateEnum.playing,
      currentText: detail.text,
      prevText: detail.prevText,
      nextText: detail.nextText,
      currentCfi: detail.cfi,
      chapterTitle: resolvedChapter,
    );

    if (chapterUpdated) {
      _updateMediaItem(chapterTitleOverride: resolvedChapter);
    }
    return true;
  }

  Future<void> init(Function getCurrentText, Function getNextText,
      Function getPrevText) async {
    _getCurrentText = getCurrentText;
    _getNextText = getNextText;
    _getPrevText = getPrevText;
    _attachTtsListeners();
    await tts.init(getCurrentText, getNextText, getPrevText);
  }

  Future<void> switchTtsType(String serviceId) async {
    await _ttsFactory.switchTtsType(serviceId);
    _attachTtsListeners();
    if (_getCurrentText != null &&
        _getNextText != null &&
        _getPrevText != null) {
      await tts.init(_getCurrentText!, _getNextText!, _getPrevText!);
    }
  }

  Future<void> _initAudioSession() async {
    final session = await AudioSession.instance;
    final allowMix = Prefs().allowMixWithOtherAudio;

    await session.configure(AudioSessionConfiguration(
      avAudioSessionCategory: AVAudioSessionCategory.playback,
      avAudioSessionCategoryOptions: allowMix
          ? AVAudioSessionCategoryOptions.mixWithOthers
          : AVAudioSessionCategoryOptions.none,
      avAudioSessionMode: AVAudioSessionMode.spokenAudio,
    ));
    session.interruptionEventStream.listen((event) {
      if (!event.begin) {
        switch (event.type) {
          case AudioInterruptionType.pause:
          case AudioInterruptionType.duck:
            if (!tts.isPlaying && sessionNotifier.value.isPaused) {
              play();
            }
            break;
          case AudioInterruptionType.unknown:
            break;
        }
      }
    });
    session.becomingNoisyEventStream.listen((_) {
      if (tts.isPlaying) pause();
    });
  }

  Future<void> _activateMediaSession({String? chapterTitleOverride}) async {
    final session = await AudioSession.instance;
    await session.setActive(true);
    _updateMediaItem(chapterTitleOverride: chapterTitleOverride);
    playbackState.add(playbackState.value.copyWith(
      controls: [
        MediaControl.skipToPrevious,
        MediaControl.pause,
        MediaControl.stop,
        MediaControl.skipToNext,
      ],
      processingState: AudioProcessingState.ready,
      playing: true,
      queueIndex: 0,
      updatePosition: Duration.zero,
      bufferedPosition: Duration.zero,
    ));
  }

  void _updateMediaItem({String? chapterTitleOverride}) {
    final player = epubPlayerKey.currentState;
    if (player == null) return;
    final title = (chapterTitleOverride?.isNotEmpty ?? false)
        ? chapterTitleOverride!
        : player.chapterTitle;
    final item = MediaItem(
      id: title,
      title: title,
      album: player.book.title,
      artist: player.book.author,
      duration: const Duration(milliseconds: -1),
      artUri: Uri.tryParse('file://${player.book.coverFullPath}'),
    );
    queue.add([item]);
    mediaItem.add(item);
  }

  @override
  Future<void> play() async {
    _attachTtsListeners();
    await _activateMediaSession();
    if (tts.ttsStateNotifier.value == TtsStateEnum.paused) {
      tts.updateTtsState(TtsStateEnum.playing);
      await tts.resume();
    } else {
      sessionNotifier.value = sessionNotifier.value.copyWith(isFollowing: true);
      tts.updateTtsState(TtsStateEnum.playing);
      await tts.speak();
    }
  }

  Future<void> startFromCfi(String cfi) async {
    _attachTtsListeners();
    await _activateMediaSession();
    sessionNotifier.value = sessionNotifier.value.copyWith(isFollowing: true);
    tts.updateTtsState(TtsStateEnum.playing);
    await tts.speakFromCfi(cfi);
  }

  Future<void> startFromCurrentPage() async {
    _attachTtsListeners();
    await _activateMediaSession();
    sessionNotifier.value = sessionNotifier.value.copyWith(isFollowing: true);
    await epubPlayerKey.currentState?.ttsSetAutoFollow(true);
    tts.updateTtsState(TtsStateEnum.playing);
    await tts.speakFromCurrentView();
  }

  void notifyUserBrowsedAway() {
    final current = sessionNotifier.value;
    if (!current.isActive || !current.isFollowing) return;
    sessionNotifier.value = current.copyWith(isFollowing: false);
  }

  Future<void> snapToCurrentPosition() async {
    await epubPlayerKey.currentState?.ttsSnapToCurrent();
    sessionNotifier.value = sessionNotifier.value.copyWith(isFollowing: true);
  }

  @override
  Future<void> pause() async {
    playbackState.add(playbackState.value.copyWith(
      controls: [MediaControl.play, MediaControl.stop],
      queueIndex: queue.value.isNotEmpty ? 0 : null,
      processingState: AudioProcessingState.ready,
      playing: false,
    ));

    await tts.pause();
    tts.updateTtsState(TtsStateEnum.paused);
  }

  @override
  Future<void> stop() async {
    cancelSleepTimer();
    playbackState.add(playbackState.value.copyWith(
      controls: [],
      queueIndex: null,
      processingState: AudioProcessingState.idle,
      playing: false,
    ));

    tts.updateTtsState(TtsStateEnum.stopped);
    await tts.stop();
    epubPlayerKey.currentState?.ttsStop();
    sessionNotifier.value = sessionNotifier.value.copyWith(
      state: TtsStateEnum.stopped,
      currentText: '',
      prevText: '',
      nextText: '',
      clearCfi: true,
      isFollowing: true,
    );
  }

  // ============ Persistent Sleep Timer ============

  void setSleepTimerMinutes(int minutes) {
    _sleepTimer?.cancel();
    if (minutes <= 0) {
      cancelSleepTimer();
      return;
    }
    var remaining = Duration(minutes: minutes);
    sessionNotifier.value = sessionNotifier.value.copyWith(
      sleepTimerMode: TtsSleepTimerMode.minutes,
      sleepTimerMinutes: minutes,
      sleepRemaining: remaining,
    );
    _sleepTimer = Timer.periodic(const Duration(seconds: 1), (timer) {
      if (remaining.inSeconds <= 1) {
        timer.cancel();
        _sleepTimer = null;
        sessionNotifier.value = sessionNotifier.value.copyWith(
          sleepTimerMode: TtsSleepTimerMode.off,
          sleepTimerMinutes: 0,
          sleepRemaining: Duration.zero,
        );
        AnxToast.show('定时关闭时间已到，已停止听书');
        unawaited(stop());
        return;
      }
      remaining -= const Duration(seconds: 1);
      sessionNotifier.value = sessionNotifier.value.copyWith(
        sleepRemaining: remaining,
      );
    });
  }

  void setSleepTimerEndOfChapter() {
    _sleepTimer?.cancel();
    _sleepTimer = null;
    sessionNotifier.value = sessionNotifier.value.copyWith(
      sleepTimerMode: TtsSleepTimerMode.endOfChapter,
      sleepTimerMinutes: 0,
      sleepRemaining: Duration.zero,
    );
  }

  void cancelSleepTimer() {
    _sleepTimer?.cancel();
    _sleepTimer = null;
    if (sessionNotifier.value.sleepTimerMode != TtsSleepTimerMode.off ||
        sessionNotifier.value.sleepTimerMinutes != 0 ||
        sessionNotifier.value.sleepRemaining != Duration.zero) {
      sessionNotifier.value = sessionNotifier.value.copyWith(
        sleepTimerMode: TtsSleepTimerMode.off,
        sleepTimerMinutes: 0,
        sleepRemaining: Duration.zero,
      );
    }
  }

  // ============ Visual & Tap-to-Read Controls ============

  Future<void> setTapToRead(bool enabled) async {
    Prefs().ttsTapToRead = enabled;
    sessionNotifier.value = sessionNotifier.value.copyWith(tapToRead: enabled);
    await epubPlayerKey.currentState?.ttsSetTapToRead(enabled);
  }

  Future<void> setHighlightStyle(TtsHighlightStyle style) async {
    Prefs().ttsHighlightStyle = style.name;
    sessionNotifier.value =
        sessionNotifier.value.copyWith(highlightStyle: style);
    await epubPlayerKey.currentState?.syncTtsVisualOptions();
  }

  Future<void> setWordHighlight(bool enabled) async {
    Prefs().ttsWordHighlight = enabled;
    sessionNotifier.value =
        sessionNotifier.value.copyWith(wordHighlight: enabled);
    await epubPlayerKey.currentState?.syncTtsVisualOptions();
  }

  @override
  Future<void> skipToNext() async {
    await playNext();
  }

  @override
  Future<void> skipToPrevious() async {
    await playPrevious();
  }

  Future<void> playPrevious() async {
    _attachTtsListeners();
    await _activateMediaSession();
    sessionNotifier.value = sessionNotifier.value.copyWith(isFollowing: true);
    await epubPlayerKey.currentState?.ttsSetAutoFollow(true);
    await tts.prev();
  }

  Future<void> playNext() async {
    _attachTtsListeners();
    await _activateMediaSession();
    sessionNotifier.value = sessionNotifier.value.copyWith(isFollowing: true);
    await epubPlayerKey.currentState?.ttsSetAutoFollow(true);
    await tts.next();
  }

  Future<void> playNextChapter() async {
    _attachTtsListeners();
    await _activateMediaSession();
    sessionNotifier.value = sessionNotifier.value.copyWith(isFollowing: true);
    await epubPlayerKey.currentState?.ttsSetAutoFollow(true);
    await tts.nextSection();
  }

  Future<void> playPrevChapter() async {
    _attachTtsListeners();
    await _activateMediaSession();
    sessionNotifier.value = sessionNotifier.value.copyWith(isFollowing: true);
    await epubPlayerKey.currentState?.ttsSetAutoFollow(true);
    await tts.prevSection();
  }

  ValueNotifier<TtsStateEnum> get ttsStateNotifier => tts.ttsStateNotifier;

  bool get isPlaying => tts.isPlaying;

  set volume(double volume) {
    tts.volume = volume;
  }

  double get volume => tts.volume;

  set pitch(double pitch) {
    tts.pitch = pitch;
  }

  double get pitch => tts.pitch;

  set rate(double rate) {
    tts.rate = rate;
    sessionNotifier.value = sessionNotifier.value.copyWith(rate: rate);
  }

  double get rate => tts.rate;
}
