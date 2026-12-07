import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/enums/lang_list.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/reading_lookup.dart';
import 'package:anx_reader/service/dictionary/pronunciation_player.dart';
import 'package:anx_reader/service/dictionary/reading_lookup_router.dart';
import 'package:anx_reader/service/translate/index.dart';
import 'package:anx_reader/service/vocabulary_capture_service.dart';
import 'package:anx_reader/utils/toast/common.dart';
import 'package:flutter/material.dart';
import 'package:flutter_html/flutter_html.dart';

typedef SelectionLookup = Future<ReadingLookupResult> Function({
  required ReadingLookupCandidate candidate,
  required NetworkPolicy networkPolicy,
  String? contextText,
});

/// Card-based dictionary lookup & contextual translation view (WeRead
/// ReaderDicPopup paradigm). Constructing this widget only reads local
/// dictionaries and caches; all network requests require explicit user intent.
class TranslationMenu extends StatefulWidget {
  const TranslationMenu({
    super.key,
    required this.content,
    required this.decoration,
    required this.axis,
    required this.candidate,
    this.contextText,
    this.position,
    this.offline = false,
    this.embedded = false,
    this.translateImmediately = false,
    this.onExplainWithAi,
    this.onSearchInBook,
    this.aiGenerating = false,
    this.bookId,
    this.bookTitle,
    this.chapterHref,
    this.chapterTitle,
    this.lookup = ReadingLookupRouter.lookup,
    this.translationBuilder,
    this.pronounce,
  });

  final String content;
  final BoxDecoration decoration;
  final Axis axis;
  final String? contextText;
  final String? position;
  final bool offline;
  final bool embedded;

  /// Only set by the explicit passage translation action, never by selection.
  final bool translateImmediately;
  final VoidCallback? onExplainWithAi;
  final VoidCallback? onSearchInBook;
  final bool aiGenerating;
  final ReadingLookupCandidate candidate;
  final int? bookId;
  final String? bookTitle;
  final String? chapterHref;
  final String? chapterTitle;
  final SelectionLookup lookup;
  final Widget Function(String text, String? contextText)? translationBuilder;
  final Future<void> Function(String text, String? audioUrl)? pronounce;

  @override
  State<TranslationMenu> createState() => _TranslationMenuState();
}

class _TranslationMenuState extends State<TranslationMenu> {
  late final String _text;
  late final String? _contextText;
  late final String? _position;
  late final ReadingLookupCandidate _candidate;
  late final int? _bookId;
  late final String? _bookTitle;
  late final String? _chapterHref;
  late final String? _chapterTitle;
  late final Future<ReadingLookupResult> _localLookup;
  late final VoidCallback? _onExplainWithAi;
  late final VoidCallback? _onSearchInBook;
  ReadingLookupResult? _result;
  Widget? _translation;
  bool _loading = true;
  bool _failed = false;
  bool _pronouncing = false;
  bool _adding = false;
  bool _added = false;
  int _requestRevision = 0;
  NetworkPolicy _lastLookupPolicy = NetworkPolicy.offlineOnly;

  @override
  void initState() {
    super.initState();
    _text = widget.content.trim();
    _contextText = widget.contextText?.trim();
    _position = widget.position;
    _candidate = widget.candidate;
    _onExplainWithAi = widget.onExplainWithAi;
    _onSearchInBook = widget.onSearchInBook;
    _bookId = widget.bookId;
    _bookTitle = widget.bookTitle;
    _chapterHref = widget.chapterHref;
    _chapterTitle = widget.chapterTitle;
    _localLookup = _lookup(NetworkPolicy.offlineOnly);
    _readLocalResult();
    if (widget.translateImmediately && !widget.offline) _startTranslation();
  }

  @override
  void didUpdateWidget(covariant TranslationMenu oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.offline &&
        !widget.offline &&
        widget.translateImmediately &&
        _translation == null) {
      _startTranslation();
    }
  }

  Future<ReadingLookupResult> _lookup(NetworkPolicy policy) => widget.lookup(
        candidate: _candidate,
        networkPolicy: policy,
        contextText: _contextText,
      );

  Future<void> _readLocalResult() async {
    final revision = _requestRevision;
    try {
      final result = await _localLookup;
      if (!mounted || revision != _requestRevision) return;
      setState(() {
        _result = result;
        _loading = false;
      });
    } catch (_) {
      if (!mounted || revision != _requestRevision) return;
      setState(() {
        _loading = false;
        _failed = true;
      });
    }
  }

  Future<void> _lookUpOnline() => _requestLookup(NetworkPolicy.networkAllowed);

  Future<void> _requestLookup(NetworkPolicy policy) async {
    if (_loading || (widget.offline && policy.allowsNetwork)) return;
    _lastLookupPolicy = policy;
    final revision = ++_requestRevision;
    setState(() {
      _loading = true;
      _failed = false;
    });
    try {
      final result = await _lookup(policy);
      if (!mounted || revision != _requestRevision) return;
      setState(() {
        _result = result;
        _loading = false;
      });
    } catch (_) {
      if (!mounted || revision != _requestRevision) return;
      setState(() {
        _loading = false;
        _failed = true;
      });
    }
  }

  void _startTranslation() {
    if (widget.offline) return;
    _translation = widget.translationBuilder?.call(_text, _contextText) ??
        translateText(_text, contextText: _contextText);
  }

  Future<void> _playPronunciation() async {
    if (widget.offline || _pronouncing) return;
    setState(() => _pronouncing = true);
    try {
      final result = _result?.audioUrl != null
          ? _result!
          : await _lookup(NetworkPolicy.networkAllowed);
      if (!mounted) return;
      final pronounce = widget.pronounce;
      if (pronounce != null) {
        await pronounce(_text, result.audioUrl);
      } else {
        await PronunciationPlayer()
            .play(text: _text, audioUrl: result.audioUrl);
      }
    } catch (_) {
      if (mounted) AnxToast.show(L10n.of(context).commonFailed);
    } finally {
      if (mounted) setState(() => _pronouncing = false);
    }
  }

  Future<void> _addToVocabulary() async {
    if (_adding || _bookId == null) return;
    setState(() => _adding = true);
    final l10n = L10n.of(context);
    try {
      final result = await VocabularyCaptureService.captureQuick(
        word: _text,
        bookId: _bookId.toString(),
        bookTitle: _bookTitle,
        chapterId: _chapterHref,
        chapterTitle: _chapterTitle,
        contextText: _contextText,
        position: _position,
        translateLookup: (text, {contextText}) async => '',
        dictionaryLookup: (text) async => null,
      );
      if (!mounted) return;
      setState(() => _added = true);
      AnxToast.show(result.created
          ? l10n.vocabularyAddedToast
          : l10n.vocabularyAlreadyExists);
    } catch (_) {
      if (mounted) AnxToast.show(l10n.commonFailed);
    } finally {
      if (mounted) setState(() => _adding = false);
    }
  }

  Widget _card({
    required BuildContext context,
    required Widget child,
    EdgeInsetsGeometry padding = const EdgeInsets.all(14),
  }) {
    final isEInk = Prefs().isEInkMode;
    final theme = Theme.of(context);
    return Container(
      padding: padding,
      decoration: BoxDecoration(
        color: isEInk ? Colors.white : theme.colorScheme.surfaceContainerLow,
        borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
        border: Border.all(
          color: isEInk
              ? Colors.black
              : theme.colorScheme.outlineVariant.withValues(alpha: 0.55),
          width: isEInk ? 1.2 : 1,
        ),
      ),
      child: child,
    );
  }

  Widget _badge(BuildContext context, String text) {
    final isEInk = Prefs().isEInkMode;
    final theme = Theme.of(context);
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
      decoration: BoxDecoration(
        color: isEInk
            ? Colors.white
            : theme.colorScheme.secondaryContainer.withValues(alpha: 0.7),
        borderRadius: BorderRadius.circular(isEInk ? 0 : 6),
        border: isEInk ? Border.all(color: Colors.black) : null,
      ),
      child: Text(
        text,
        style: theme.textTheme.labelSmall?.copyWith(
          color: isEInk
              ? Colors.black
              : theme.colorScheme.onSecondaryContainer,
          fontWeight: FontWeight.w600,
        ),
      ),
    );
  }

  Widget _languagePicker(bool from) => DropdownButton<LangListEnum>(
        value: from ? Prefs().translateFrom : Prefs().translateTo,
        isExpanded: true,
        underline: const SizedBox.shrink(),
        itemHeight: Prefs().isEInkMode ? 56 : 48,
        onChanged: (value) {
          if (value == null) return;
          setState(() {
            if (from) {
              Prefs().translateFrom = value;
            } else {
              Prefs().translateTo = value;
            }
            _translation = null;
          });
        },
        items: [
          for (final language in LangListEnum.values)
            DropdownMenuItem(
              value: language,
              child: Text(
                language.getNative(context),
                overflow: TextOverflow.ellipsis,
              ),
            ),
        ],
      );

  Widget _buildDefinitionSection(
    BuildContext context,
    ButtonStyle buttonStyle,
  ) {
    final l10n = L10n.of(context);
    final theme = Theme.of(context);
    final isEInk = Prefs().isEInkMode;
    if (!_candidate.isDictionaryLookup) return const SizedBox.shrink();

    Widget content;
    if (_loading) {
      content = const Padding(
        padding: EdgeInsets.symmetric(vertical: 8),
        child: Text('…'),
      );
    } else if (_failed) {
      content = Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(l10n.commonFailed),
          const SizedBox(height: 10),
          OutlinedButton.icon(
            style: buttonStyle,
            onPressed: () => _requestLookup(widget.offline
                ? NetworkPolicy.offlineOnly
                : _lastLookupPolicy),
            icon: const Icon(Icons.refresh, size: 18),
            label: Text(l10n.commonRetry),
          ),
        ],
      );
    } else {
      final result = _result;
      if (result == null || !result.found) {
        content = Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              l10n.selectionLookupEmpty,
              style: theme.textTheme.bodyMedium?.copyWith(
                color: isEInk
                    ? Colors.black
                    : theme.colorScheme.onSurfaceVariant,
              ),
            ),
            if (!widget.offline) ...[
              const SizedBox(height: 10),
              OutlinedButton.icon(
                style: buttonStyle,
                onPressed: _loading ? null : _lookUpOnline,
                icon: const Icon(Icons.language, size: 18),
                label: Text(l10n.selectionLookupOnline),
              ),
            ],
          ],
        );
      } else {
        final sourceLabel = result.dictionaryName ??
            (result.source == ReadingLookupSource.englishDictionary
                ? l10n.selectionLookupEnglish
                : l10n.selectionLookupLocal);
        content = Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Wrap(
              spacing: 8,
              runSpacing: 6,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                _badge(context, sourceLabel),
                if (result.partOfSpeech?.isNotEmpty ?? false)
                  _badge(context, result.partOfSpeech!),
              ],
            ),
            const SizedBox(height: 10),
            if (result.source == ReadingLookupSource.localMdx)
              Html(
                data: result.html ?? '',
                onlyRenderTheseTags: const {
                  'html',
                  'body',
                  'p',
                  'div',
                  'span',
                  'a',
                  'b',
                  'strong',
                  'i',
                  'em',
                  'u',
                  's',
                  'br',
                  'hr',
                  'ul',
                  'ol',
                  'li',
                  'dl',
                  'dt',
                  'dd',
                  'h1',
                  'h2',
                  'h3',
                  'h4',
                  'table',
                  'tbody',
                  'tr',
                  'td',
                  'th',
                  'small',
                  'sup',
                  'sub',
                  'blockquote',
                  'pre',
                  'code',
                },
              ),
            if (result.definition?.isNotEmpty ?? false)
              Text(
                result.definition!,
                style: theme.textTheme.bodyMedium?.copyWith(height: 1.5),
              ),
            for (var index = 0; index < result.senses.length; index++) ...[
              const SizedBox(height: 6),
              Text(
                '${index + 1}. ${result.senses[index].definition}',
                style: theme.textTheme.bodyMedium?.copyWith(height: 1.5),
              ),
              if (result.senses[index].example?.isNotEmpty ?? false)
                Container(
                  margin: const EdgeInsets.only(left: 10, top: 6),
                  padding: const EdgeInsets.only(left: 10),
                  decoration: BoxDecoration(
                    border: Border(
                      left: BorderSide(
                        color: isEInk
                            ? Colors.black
                            : theme.colorScheme.outlineVariant,
                        width: 2,
                      ),
                    ),
                  ),
                  child: Text(
                    result.senses[index].example!,
                    style: theme.textTheme.bodySmall?.copyWith(
                      height: 1.45,
                      color: isEInk
                          ? Colors.black
                          : theme.colorScheme.onSurfaceVariant,
                    ),
                  ),
                ),
            ],
            if (result.example?.isNotEmpty ?? false) ...[
              const SizedBox(height: 8),
              Container(
                padding: const EdgeInsets.only(left: 10),
                decoration: BoxDecoration(
                  border: Border(
                    left: BorderSide(
                      color: isEInk
                          ? Colors.black
                          : theme.colorScheme.outlineVariant,
                      width: 2,
                    ),
                  ),
                ),
                child: Text(
                  result.example!,
                  style: theme.textTheme.bodySmall?.copyWith(height: 1.45),
                ),
              ),
            ],
          ],
        );
      }
    }

    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: _card(context: context, child: content),
    );
  }

  @override
  Widget build(BuildContext context) {
    final l10n = L10n.of(context);
    final theme = Theme.of(context);
    final isEInk = Prefs().isEInkMode;
    final minHeight = isEInk ? 56.0 : 48.0;
    final buttonStyle = OutlinedButton.styleFrom(
      minimumSize: Size(48, minHeight),
      foregroundColor: isEInk ? Colors.black : null,
      side: isEInk ? const BorderSide(color: Colors.black, width: 1.2) : null,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(isEInk ? 0 : 10),
      ),
    );
    final pronunciation = _result?.pronunciation?.trim() ?? '';

    final body = Container(
      decoration: widget.decoration,
      padding: EdgeInsets.all(widget.embedded ? 14 : 8),
      child: SingleChildScrollView(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            // Card 1: Headword / excerpt + phonetic + quick pronounce & vocab
            _card(
              context: context,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    _text,
                    style: theme.textTheme.titleMedium?.copyWith(
                      fontWeight: FontWeight.w600,
                      height: 1.35,
                    ),
                  ),
                  if (pronunciation.isNotEmpty) ...[
                    const SizedBox(height: 4),
                    Text(
                      pronunciation,
                      style: theme.textTheme.bodySmall?.copyWith(
                        color: isEInk
                            ? Colors.black
                            : theme.colorScheme.onSurfaceVariant,
                      ),
                    ),
                  ],
                  if (_candidate.isDictionaryLookup &&
                      (!widget.offline ||
                          Prefs().bottomNavigatorShowVocabulary)) ...[
                    const SizedBox(height: 10),
                    Wrap(
                      spacing: 8,
                      runSpacing: 8,
                      children: [
                        if (!widget.offline)
                          OutlinedButton.icon(
                            style: buttonStyle,
                            onPressed: _pronouncing ? null : _playPronunciation,
                            icon: const Icon(Icons.volume_up_outlined, size: 18),
                            label: Text(
                              _pronouncing ? '…' : l10n.selectionPronounce,
                            ),
                          ),
                        if (Prefs().bottomNavigatorShowVocabulary)
                          OutlinedButton.icon(
                            style: buttonStyle,
                            onPressed: _adding || _bookId == null
                                ? null
                                : _addToVocabulary,
                            icon: Icon(
                              _added ? Icons.check : Icons.bookmark_add_outlined,
                              size: 18,
                            ),
                            label: Text(_adding
                                ? l10n.vocabularyAdding
                                : _added
                                    ? l10n.vocabularyAdded
                                    : l10n.vocabularyAdd),
                          ),
                      ],
                    ),
                  ],
                ],
              ),
            ),
            const SizedBox(height: 12),

            if (widget.offline) ...[
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Text(
                  l10n.selectionOfflineUnavailable,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: isEInk
                        ? Colors.black
                        : theme.colorScheme.onSurfaceVariant,
                  ),
                ),
              ),
            ],

            // Card 2: Structured dictionary definition
            _buildDefinitionSection(context, buttonStyle),

            // Card 3: Contextual translation
            _card(
              context: context,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Row(
                    children: [
                      Expanded(child: _languagePicker(true)),
                      const Padding(
                        padding: EdgeInsets.symmetric(horizontal: 6),
                        child: Icon(Icons.arrow_forward, size: 18),
                      ),
                      Expanded(child: _languagePicker(false)),
                    ],
                  ),
                  const SizedBox(height: 8),
                  OutlinedButton.icon(
                    style: buttonStyle,
                    onPressed: widget.offline
                        ? null
                        : () => setState(_startTranslation),
                    icon: const Icon(Icons.translate, size: 18),
                    label: Text(l10n.selectionTranslateNow),
                  ),
                  if (_translation != null) ...[
                    const SizedBox(height: 12),
                    Container(
                      padding: const EdgeInsets.all(10),
                      decoration: BoxDecoration(
                        color: isEInk
                            ? Colors.white
                            : theme.colorScheme.surface,
                        borderRadius: BorderRadius.circular(isEInk ? 0 : 8),
                        border: Border.all(
                          color: isEInk
                              ? Colors.black
                              : theme.colorScheme.outlineVariant
                                  .withValues(alpha: 0.5),
                        ),
                      ),
                      child: _translation!,
                    ),
                  ],
                ],
              ),
            ),

            // Card 4: Ask AI + Search in book
            if (_onExplainWithAi != null || _onSearchInBook != null) ...[
              const SizedBox(height: 12),
              _card(
                context: context,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    if (_onExplainWithAi != null)
                      OutlinedButton.icon(
                        style: buttonStyle,
                        onPressed: _onExplainWithAi,
                        icon: const Icon(Icons.auto_awesome_outlined, size: 18),
                        label: Text(widget.aiGenerating
                            ? l10n.selectionStopAndExplain
                            : l10n.dictionaryAiContext),
                      ),
                    if (_onExplainWithAi != null && _onSearchInBook != null)
                      const SizedBox(height: 8),
                    if (_onSearchInBook != null)
                      OutlinedButton.icon(
                        style: buttonStyle,
                        onPressed: _onSearchInBook,
                        icon: const Icon(Icons.search, size: 18),
                        label: Text(l10n.selectionSearchInBook),
                      ),
                  ],
                ),
              ),
            ],
          ],
        ),
      ),
    );
    if (widget.embedded) return body;
    return Expanded(
      child: SizedBox(
        height: widget.axis == Axis.vertical ? null : 300,
        width: widget.axis == Axis.vertical ? 220 : null,
        child: body,
      ),
    );
  }
}
