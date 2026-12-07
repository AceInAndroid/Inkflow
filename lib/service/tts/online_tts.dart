import 'dart:async';

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/page/reading_page.dart';
import 'package:anx_reader/service/tts/base_tts.dart';
import 'package:anx_reader/service/tts/models/tts_segment.dart';
import 'package:anx_reader/service/tts/models/tts_sentence.dart';
import 'package:anx_reader/service/tts/models/tts_session_state.dart';
import 'package:anx_reader/service/tts/models/tts_voice.dart';
import 'package:anx_reader/service/tts/tts_service.dart';
import 'package:anx_reader/service/tts/tts_service_provider.dart';
import 'package:anx_reader/utils/log/common.dart';
import 'package:audioplayers/audioplayers.dart';
import 'package:flutter/material.dart';

class OnlineTts extends BaseTts {
  static final OnlineTts _instance = OnlineTts._internal();

  factory OnlineTts() {
    return _instance;
  }

  OnlineTts._internal();

  static const int _bufferCapacity = 10;
  static const int _batchSize = 5;
  static const int _fetchTimeoutSeconds = 10;
  static const int _maxRetries = 2;

  AudioPlayer? _player;
  StreamSubscription<void>? _playerCompleteSubscription;

  final List<TtsSegment> _buffer = [];
  final Set<String> _bufferKeys = {};
  TtsSegment? _currentSegment;
  String? _currentVoiceText;
  int _audioFetchVersion = 0;

  bool _isPrefetcherRunning = false;
  bool _sectionExhausted = false;
  Completer<void>? _prefetcherCompleter;

  bool _isPlayerRunning = false;
  Completer<void>? _playerCompleter;
  Completer<void>? _playbackCompleter;

  late Function getHereFunction;
  late Function getNextTextFunction;
  late Function getPrevTextFunction;
  bool isInit = false;
  bool _shouldStop = false;

  TtsServiceProvider? _currentBackend;

  TtsServiceProvider get backend {
    final service = getTtsService(Prefs().ttsService);
    if (_currentBackend?.service != service) {
      _currentBackend = service.provider;
    }
    return _currentBackend!;
  }

  @override
  final ValueNotifier<TtsStateEnum> ttsStateNotifier =
      ValueNotifier<TtsStateEnum>(TtsStateEnum.stopped);

  @override
  void updateTtsState(TtsStateEnum newState) {
    ttsStateNotifier.value = newState;
  }

  @override
  double get volume => Prefs().ttsVolume;

  @override
  set volume(double volume) {
    Prefs().ttsVolume = volume;
    _player?.setVolume(volume);
  }

  @override
  double get pitch => Prefs().ttsPitch;

  @override
  set pitch(double pitch) {
    Prefs().ttsPitch = pitch;
    _clearPendingAudio();
  }

  @override
  set rate(double rate) {
    Prefs().ttsRate = rate;
    _clearPendingAudio();
  }

  @override
  double get rate => Prefs().ttsRate;

  @override
  bool get isPlaying => ttsStateNotifier.value == TtsStateEnum.playing;

  @override
  String? get currentVoiceText => _currentVoiceText;

  @override
  Future<List<TtsVoice>> getVoices() async {
    return await backend.getVoices();
  }

  @override
  Future<void> init(Function getCurrentText, Function getNextText,
      Function getPrevText) async {
    getHereFunction = getCurrentText;
    getNextTextFunction = getNextText;
    getPrevTextFunction = getPrevText;
    isInit = true;
  }

  Future<AudioPlayer> _ensurePlayer() async {
    if (_player != null) return _player!;

    _player = AudioPlayer();
    await _player!.setReleaseMode(ReleaseMode.stop);
    await _player!.setPlayerMode(PlayerMode.mediaPlayer);
    await _player!.setVolume(volume);

    _playerCompleteSubscription = _player!.onPlayerComplete.listen((_) {
      if (_playbackCompleter != null && !_playbackCompleter!.isCompleted) {
        _playbackCompleter!.complete();
      }
    });

    return _player!;
  }

  Future<void> _disposePlayer() async {
    await _player?.stop();
    await _playerCompleteSubscription?.cancel();
    _playerCompleteSubscription = null;
    await _player?.dispose();
    _player = null;
  }

  String _segmentKey(TtsSentence sentence) {
    if (sentence.cfi != null && sentence.cfi!.isNotEmpty) {
      return sentence.cfi!;
    }
    return '${sentence.text.hashCode}';
  }

  void _resetBuffer() {
    _buffer.clear();
    _bufferKeys.clear();
    _currentSegment = null;
    _currentVoiceText = null;
    _sectionExhausted = false;
  }

  void _clearPendingAudio() {
    _audioFetchVersion++;
    for (final segment in _buffer) {
      segment.audio = null;
      segment.isSilent = false;
      segment.fetchVersion = _audioFetchVersion;
    }
  }

  Future<void> _startPrefetcher() async {
    if (_isPrefetcherRunning) return;
    _isPrefetcherRunning = true;
    _prefetcherCompleter = Completer<void>();

    try {
      while (!_shouldStop) {
        final segmentsNeedingAudio =
            _buffer.where((s) => !s.isReady && !s.isSilent).toList();

        if (segmentsNeedingAudio.isNotEmpty) {
          for (var i = 0; i < segmentsNeedingAudio.length; i += _batchSize) {
            if (_shouldStop) break;
            final batch =
                segmentsNeedingAudio.skip(i).take(_batchSize).toList();
            await Future.wait(batch.map(_fetchAudioForSegment));
          }
        }

        final neededCount = _bufferCapacity - _buffer.length;
        if (neededCount <= 0 || _sectionExhausted) {
          await Future.delayed(const Duration(milliseconds: 60));
          continue;
        }

        final batchResult = await _collectSentences(neededCount);
        if (batchResult.reachedSectionEnd) {
          _sectionExhausted = true;
        }
        final sentences = batchResult.newSentences;
        if (sentences.isEmpty) {
          await Future.delayed(const Duration(milliseconds: 80));
          continue;
        }

        final newSegments = <TtsSegment>[];
        for (final sentence in sentences) {
          if (_shouldStop) break;
          final key = _segmentKey(sentence);
          if (_bufferKeys.contains(key)) continue;

          _bufferKeys.add(key);
          final segment = TtsSegment(sentence: sentence)
            ..fetchVersion = _audioFetchVersion;
          newSegments.add(segment);
          _buffer.add(segment);
        }

        for (var i = 0; i < newSegments.length; i += _batchSize) {
          if (_shouldStop) break;
          final batch = newSegments.skip(i).take(_batchSize).toList();
          await Future.wait(batch.map(_fetchAudioForSegment));
        }
      }
    } catch (e) {
      AnxLog.severe('Prefetcher error: $e');
    } finally {
      _isPrefetcherRunning = false;
      if (_prefetcherCompleter != null && !_prefetcherCompleter!.isCompleted) {
        _prefetcherCompleter!.complete();
      }
      _prefetcherCompleter = null;
    }
  }

  /// Computes deterministic JS peek parameters for rolling prefetch without
  /// re-peeking already-buffered sentences or prematurely flagging end-of-chapter.
  static ({bool includeCurrent, int offset}) computePrefetchParams({
    required int bufferLength,
    required bool hasCurrentSegment,
  }) {
    final includeCurrent = bufferLength == 0 && !hasCurrentSegment;
    final offset = includeCurrent ? 1 : bufferLength + 1;
    return (includeCurrent: includeCurrent, offset: offset);
  }

  Future<({List<TtsSentence> newSentences, bool reachedSectionEnd})>
      _collectSentences(int count) async {
    final state = epubPlayerKey.currentState;
    if (state == null) {
      return (newSentences: const <TtsSentence>[], reachedSectionEnd: false);
    }

    try {
      final params = computePrefetchParams(
        bufferLength: _buffer.length,
        hasCurrentSegment: _currentSegment != null,
      );
      final sentences = await state.ttsCollectDetails(
        count: count,
        includeCurrent: params.includeCurrent,
        offset: params.offset,
      );

      final newSentences = <TtsSentence>[];
      for (final s in sentences) {
        final key = _segmentKey(s);
        if (!_bufferKeys.contains(key)) {
          newSentences.add(s);
        }
      }
      // Only mark the section exhausted when JS actually ran out of sentences
      // beyond the requested offset, never just because deduplication filtered
      // out an overlapping pre-highlight peek.
      final reachedEnd = sentences.length < count;
      return (newSentences: newSentences, reachedSectionEnd: reachedEnd);
    } catch (e) {
      AnxLog.severe('Collect sentences error: $e');
      return (newSentences: const <TtsSentence>[], reachedSectionEnd: false);
    }
  }

  Future<void> _fetchAudioForSegment(TtsSegment segment) async {
    if (_shouldStop || segment.isReady) return;

    final targetVersion = segment.fetchVersion;

    for (var attempt = 0; attempt <= _maxRetries; attempt++) {
      if (_shouldStop || segment.isReady) return;

      try {
        final bytes = await backend
            .speak(
              segment.sentence.text,
              null,
              rate,
              pitch,
            )
            .timeout(const Duration(seconds: _fetchTimeoutSeconds));

        if (segment.fetchVersion != targetVersion) return;

        if (bytes.isEmpty) {
          segment.isSilent = true;
        } else {
          segment.audio = bytes;
        }
        return;
      } on TimeoutException {
        if (attempt == _maxRetries && segment.fetchVersion == targetVersion) {
          segment.isSilent = true;
        }
      } catch (e) {
        AnxLog.severe('Fetch error (attempt ${attempt + 1}): $e');
        if (attempt == _maxRetries && segment.fetchVersion == targetVersion) {
          segment.isSilent = true;
        }
      }
    }
  }

  Future<void> _startPlayer() async {
    if (_isPlayerRunning) return;
    _isPlayerRunning = true;
    _playerCompleter = Completer<void>();

    final audioPlayer = await _ensurePlayer();

    try {
      while (!_shouldStop) {
        while (_buffer.isEmpty && !_shouldStop) {
          if (_sectionExhausted) {
            final nextChapterFirst =
                await epubPlayerKey.currentState?.ttsNextSectionDetail();
            if (nextChapterFirst == null || _shouldStop) {
              _shouldStop = true;
              break;
            }
            if (onChapterBoundaryReached != null) {
              final shouldContinue =
                  await onChapterBoundaryReached!(nextChapterFirst);
              if (!shouldContinue || _shouldStop) {
                _shouldStop = true;
                break;
              }
            }
            _bufferKeys.clear();
            _currentSegment = null;
            _sectionExhausted = false;
            continue;
          }
          await Future.delayed(const Duration(milliseconds: 50));
        }
        if (_shouldStop) break;

        final segment = _buffer.first;
        while (!segment.isReady && !_shouldStop) {
          await Future.delayed(const Duration(milliseconds: 30));
        }
        if (_shouldStop) break;

        _buffer.removeAt(0);
        _currentSegment = segment;
        _currentVoiceText = segment.sentence.text;

        final detail = await _highlightSegment(segment);
        if (detail != null && onSentenceActive != null) {
          final shouldContinue = await onSentenceActive!(detail);
          if (!shouldContinue || _shouldStop) {
            _shouldStop = true;
            break;
          }
        }

        if (segment.isSilent) {
          await Future.delayed(const Duration(milliseconds: 80));
          _currentSegment = null;
          continue;
        }

        _playbackCompleter = Completer<void>();
        final source = BytesSource(segment.audio!, mimeType: 'audio/mp3');

        try {
          await audioPlayer.play(source);
          await _playbackCompleter!.future;
        } catch (e) {
          AnxLog.severe('Playback error: $e');
        }

        _playbackCompleter = null;
        _currentSegment = null;
      }
    } catch (e) {
      AnxLog.severe('Player loop error: $e');
    } finally {
      _isPlayerRunning = false;
      if (_playerCompleter != null && !_playerCompleter!.isCompleted) {
        _playerCompleter!.complete();
      }
      _playerCompleter = null;
      if (ttsStateNotifier.value == TtsStateEnum.playing && _shouldStop) {
        updateTtsState(TtsStateEnum.stopped);
        epubPlayerKey.currentState?.ttsStop();
      }
    }
  }

  Future<TtsSentenceDetail?> _highlightSegment(TtsSegment segment) async {
    final state = epubPlayerKey.currentState;
    final cfi = segment.sentence.cfi;
    if (state == null || cfi == null || cfi.isEmpty) {
      return TtsSentenceDetail(text: segment.sentence.text, cfi: cfi);
    }
    try {
      return await state.ttsHighlightByCfi(cfi) ??
          TtsSentenceDetail(text: segment.sentence.text, cfi: cfi);
    } catch (_) {
      return TtsSentenceDetail(text: segment.sentence.text, cfi: cfi);
    }
  }

  Future<void> _startLoops() async {
    _shouldStop = false;
    _sectionExhausted = false;
    updateTtsState(TtsStateEnum.playing);
    unawaited(_startPrefetcher());
    await _startPlayer();
  }

  @override
  Future<void> speak({String? content}) async {
    await epubPlayerKey.currentState?.ttsStartHereDetail();
    await _startLoops();
  }

  @override
  Future<void> speakFromCfi(String cfi) async {
    await stop();
    await epubPlayerKey.currentState?.ttsStartFromCfiDetail(cfi);
    await _startLoops();
  }

  @override
  Future<void> speakFromCurrentView() async {
    await stop();
    await epubPlayerKey.currentState?.ttsStartHereDetail();
    await _startLoops();
  }

  @override
  Future<void> stop() async {
    _shouldStop = true;
    updateTtsState(TtsStateEnum.stopped);

    if (_playbackCompleter != null && !_playbackCompleter!.isCompleted) {
      _playbackCompleter!.complete();
    }

    await _prefetcherCompleter?.future;
    await _playerCompleter?.future;

    await _disposePlayer();
    _resetBuffer();
  }

  @override
  Future<void> pause() async {
    await _player?.pause();
    updateTtsState(TtsStateEnum.paused);
  }

  @override
  Future<void> resume() async {
    await _player?.resume();
    updateTtsState(TtsStateEnum.playing);
  }

  @override
  Future<void> prev() async {
    await stop();
    await epubPlayerKey.currentState?.ttsPrevDetail();
    await _startLoops();
  }

  @override
  Future<void> next() async {
    await stop();
    await epubPlayerKey.currentState?.ttsNextDetail();
    await _startLoops();
  }

  @override
  Future<void> nextSection() async {
    await stop();
    await epubPlayerKey.currentState?.ttsNextSectionDetail();
    await _startLoops();
  }

  @override
  Future<void> prevSection() async {
    await stop();
    await epubPlayerKey.currentState?.ttsPrevSectionDetail(last: false);
    await _startLoops();
  }

  @override
  Future<void> restart() async {
    await stop();
    await epubPlayerKey.currentState?.ttsCurrentSentenceDetail();
    await _startLoops();
  }

  Future<void> speakWithVoice(String content, String voice) async {
    await stop();
    final audioPlayer = await _ensurePlayer();

    final bytes = await backend.speak(content, voice, rate, pitch);
    if (bytes.isNotEmpty) {
      final source = BytesSource(bytes, mimeType: 'audio/mp3');
      await audioPlayer.play(source);
    }
  }

  @override
  Future<void> dispose() async {
    await stop();
    isInit = false;
  }
}
