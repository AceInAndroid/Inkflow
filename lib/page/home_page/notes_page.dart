import 'dart:async';

import 'package:anx_reader/config/feature_flags.dart';
import 'package:anx_reader/models/book.dart';
import 'package:anx_reader/models/reading_note.dart';
import 'package:anx_reader/page/book_reading_notes_page.dart';
import 'package:anx_reader/providers/reading_note_workspace.dart';
import 'package:anx_reader/service/book.dart';
import 'package:anx_reader/utils/toast/common.dart';
import 'package:anx_reader/widgets/book_share/excerpt_share_service.dart';
import 'package:anx_reader/widgets/reading_note/apple_notes_ui.dart';
import 'package:anx_reader/widgets/reading_note/note_book_summary_card.dart';
import 'package:anx_reader/widgets/reading_note/reading_note_card.dart';
import 'package:anx_reader/widgets/reading_note/reading_note_detail.dart';
import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

export 'package:anx_reader/widgets/reading_note/reading_note_detail.dart'
    show ReadingNoteDetail;

/// Apple-style dual-view Notes home page (`按书整理` ↔ `全部笔记`) with full
/// Light, Dark, and E-INK monochrome print support.
class NotesPage extends ConsumerStatefulWidget {
  const NotesPage({super.key, this.controller});

  final ScrollController? controller;

  @override
  ConsumerState<NotesPage> createState() => _NotesPageState();
}

class _NotesPageState extends ConsumerState<NotesPage> {
  final _searchController = TextEditingController();
  Timer? _searchDebounce;
  bool _selectionMode = false;
  final Set<String> _selectedIds = {};
  int? _tabletSelectedBookId;

  @override
  void dispose() {
    _searchDebounce?.cancel();
    _searchController.dispose();
    super.dispose();
  }

  void _onSearchChanged(String value) {
    _searchDebounce?.cancel();
    _searchDebounce = Timer(const Duration(milliseconds: 220), () {
      if (!mounted) return;
      ref.read(readingNoteWorkspaceProvider.notifier).setSearch(value);
    });
  }

  @override
  Widget build(BuildContext context) {
    final workspace = ref.watch(readingNoteWorkspaceProvider);
    final isWide = MediaQuery.sizeOf(context).width >= 900;

    return Scaffold(
      backgroundColor: appleGroupedBackgroundColor(context),
      body: SafeArea(
        bottom: false,
        child: workspace.when(
          loading: () => const AppleNotesLoadingView(label: '正在加载笔记…'),
          error: (error, _) => AppleNotesEmptyState(
            icon: Icons.error_outline_rounded,
            title: '加载笔记失败',
            subtitle: error.toString(),
            action: FilledButton(
              onPressed: () =>
                  ref.read(readingNoteWorkspaceProvider.notifier).refresh(),
              child: const Text('重试'),
            ),
          ),
          data: (state) => isWide
              ? _buildWideLayout(context, state)
              : _buildMobileLayout(context, state),
        ),
      ),
    );
  }

  Widget _buildMobileLayout(
    BuildContext context,
    ReadingNoteWorkspaceState state,
  ) {
    return Column(
      children: [
        _buildTopHeader(context, state),
        if (state.homeMode == ReadingNoteHomeMode.allNotes)
          _buildCollectionStrip(context, state),
        Expanded(
          child: state.homeMode == ReadingNoteHomeMode.byBook
              ? _buildBookSummariesList(context, state, isWide: false)
              : _buildAllNotesList(context, state, isWide: false),
        ),
        if (_selectionMode && state.homeMode == ReadingNoteHomeMode.allNotes)
          _buildAllNotesBatchBar(context, state),
      ],
    );
  }

  Widget _buildWideLayout(
    BuildContext context,
    ReadingNoteWorkspaceState state,
  ) {
    final isEInk = isSettingsEInkMode(context);
    final dividerColor = appleGroupedDividerColor(context);

    Widget rightPane;
    if (state.homeMode == ReadingNoteHomeMode.byBook) {
      final selectedSummary = state.bookSummaries
          .where((s) => s.book.id == _tabletSelectedBookId)
          .firstOrNull ??
          state.bookSummaries.firstOrNull;
      rightPane = selectedSummary == null
          ? const AppleNotesEmptyState(
              icon: Icons.library_books_outlined,
              title: '选择一本书查看笔记',
            )
          : BookReadingNotesPage(
              key: ValueKey('book-pane-${selectedSummary.book.id}'),
              book: selectedSummary.book,
              embedded: true,
            );
    } else {
      final selectedItem = state.selected ?? state.items.firstOrNull;
      rightPane = selectedItem == null
          ? const AppleNotesEmptyState(
              icon: Icons.format_quote_rounded,
              title: '选择一条笔记查看与编辑',
            )
          : ReadingNoteDetail(
              key: ValueKey('detail-pane-${selectedItem.identity}'),
              item: selectedItem,
            );
    }

    return Row(
      children: [
        SizedBox(
          width: 390,
          child: Column(
            children: [
              _buildTopHeader(context, state),
              if (state.homeMode == ReadingNoteHomeMode.allNotes)
                _buildCollectionStrip(context, state),
              Expanded(
                child: state.homeMode == ReadingNoteHomeMode.byBook
                    ? _buildBookSummariesList(context, state, isWide: true)
                    : _buildAllNotesList(context, state, isWide: true),
              ),
              if (_selectionMode &&
                  state.homeMode == ReadingNoteHomeMode.allNotes)
                _buildAllNotesBatchBar(context, state),
            ],
          ),
        ),
        VerticalDivider(
          width: isEInk ? 1.5 : 1,
          thickness: isEInk ? 1.5 : 0.7,
          color: dividerColor,
        ),
        Expanded(child: rightPane),
      ],
    );
  }

  Widget _buildTopHeader(
    BuildContext context,
    ReadingNoteWorkspaceState state,
  ) {
    final isEInk = isSettingsEInkMode(context);
    final theme = Theme.of(context);
    final secondary = appleSecondaryLabelColor(context);

    final totalBooks = state.bookSummaries.length;
    final totalNotes = state.bookSummaries.fold<int>(
      0,
      (sum, item) => sum + item.totalCount,
    );

    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 10, 16, 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            crossAxisAlignment: CrossAxisAlignment.center,
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      '笔记',
                      style: TextStyle(
                        fontSize: 28,
                        fontWeight: FontWeight.w700,
                        letterSpacing: -0.5,
                        color: isEInk
                            ? Colors.black
                            : theme.colorScheme.onSurface,
                      ),
                    ),
                    if (totalNotes > 0)
                      Text(
                        '$totalBooks 本书 · 共 $totalNotes 条笔记',
                        style: TextStyle(
                          fontSize: 12.5,
                          color: secondary,
                        ),
                      ),
                  ],
                ),
              ),
              if (state.homeMode == ReadingNoteHomeMode.allNotes &&
                  state.items.isNotEmpty)
                TextButton(
                  onPressed: () => setState(() {
                    _selectionMode = !_selectionMode;
                    _selectedIds.clear();
                  }),
                  child: Text(
                    _selectionMode ? '完成' : '选择',
                    style: TextStyle(
                      fontSize: 15,
                      fontWeight: FontWeight.w600,
                      color: isEInk
                          ? Colors.black
                          : theme.colorScheme.primary,
                    ),
                  ),
                ),
            ],
          ),
          const SizedBox(height: 10),
          AppleSettingsSearchBar(
            controller: _searchController,
            placeholder: '搜索书名、章节、划线或想法…',
            onChanged: _onSearchChanged,
            onClear: () {
              _searchDebounce?.cancel();
              ref.read(readingNoteWorkspaceProvider.notifier).setSearch('');
            },
          ),
          const SizedBox(height: 10),
          AppleNotesSegmentedControl<ReadingNoteHomeMode>(
            segments: const [
              (ReadingNoteHomeMode.byBook, '按书整理'),
              (ReadingNoteHomeMode.allNotes, '全部笔记'),
            ],
            selected: state.homeMode,
            onChanged: (mode) {
              if (_selectionMode) {
                setState(() {
                  _selectionMode = false;
                  _selectedIds.clear();
                });
              }
              ref
                  .read(readingNoteWorkspaceProvider.notifier)
                  .setHomeMode(mode);
            },
          ),
        ],
      ),
    );
  }

  Widget _buildCollectionStrip(
    BuildContext context,
    ReadingNoteWorkspaceState state,
  ) {
    final notifier = ref.read(readingNoteWorkspaceProvider.notifier);
    final activeTag = state.collection == ReadingNoteCollection.tag
        ? state.tags.where((t) => t.id == state.tagId).firstOrNull
        : null;

    return SizedBox(
      height: isSettingsEInkMode(context) ? 46 : 40,
      child: ListView(
        scrollDirection: Axis.horizontal,
        padding: const EdgeInsets.fromLTRB(16, 0, 16, 6),
        children: [
          AppleNotesFilterPill(
            label: '全部',
            selected: state.collection == ReadingNoteCollection.recent ||
                state.collection == ReadingNoteCollection.allBooks,
            onTap: () => notifier.setCollection(ReadingNoteCollection.recent),
          ),
          const SizedBox(width: 8),
          AppleNotesFilterPill(
            label: '收藏',
            icon: Icons.star_outline_rounded,
            selected: state.collection == ReadingNoteCollection.favorites,
            onTap: () =>
                notifier.setCollection(ReadingNoteCollection.favorites),
          ),
          const SizedBox(width: 8),
          AppleNotesFilterPill(
            label: '未整理',
            icon: Icons.inbox_outlined,
            selected: state.collection == ReadingNoteCollection.inbox,
            onTap: () => notifier.setCollection(ReadingNoteCollection.inbox),
          ),
          const SizedBox(width: 8),
          AppleNotesFilterPill(
            label: '难点',
            icon: Icons.help_outline_rounded,
            selected: state.collection == ReadingNoteCollection.questions,
            onTap: () =>
                notifier.setCollection(ReadingNoteCollection.questions),
          ),
          if (FeatureFlags.readingCoach) ...[
            const SizedBox(width: 8),
            AppleNotesFilterPill(
              label: '主动阅读',
              icon: Icons.auto_awesome_outlined,
              selected:
                  state.collection == ReadingNoteCollection.activeReading,
              onTap: () =>
                  notifier.setCollection(ReadingNoteCollection.activeReading),
            ),
          ],
          if (state.tags.isNotEmpty) ...[
            const SizedBox(width: 8),
            AppleNotesFilterPill(
              label: activeTag != null ? '#${activeTag.name}' : '标签',
              icon: Icons.sell_outlined,
              trailingIcon: Icons.keyboard_arrow_down_rounded,
              selected: state.collection == ReadingNoteCollection.tag,
              onTap: () => _openTagFilterSheet(context, state),
            ),
          ],
          const SizedBox(width: 8),
          AppleNotesFilterPill(
            label: '回收站',
            icon: Icons.delete_outline_rounded,
            selected: state.collection == ReadingNoteCollection.trash,
            onTap: () => notifier.setCollection(ReadingNoteCollection.trash),
          ),
        ],
      ),
    );
  }

  Widget _buildBookSummariesList(
    BuildContext context,
    ReadingNoteWorkspaceState state, {
    required bool isWide,
  }) {
    final summaries = state.bookSummaries;
    if (summaries.isEmpty) {
      return AppleNotesEmptyState(
        icon: Icons.auto_stories_outlined,
        title: state.search.isNotEmpty ? '没有匹配的书籍或笔记' : '还没有阅读笔记',
        subtitle: state.search.isNotEmpty
            ? '试试更换搜索关键词'
            : '在阅读页长按或滑动选中原文，即可记下划线与想法',
      );
    }

    final activeBookId = _tabletSelectedBookId ?? summaries.first.book.id;

    return RefreshIndicator(
      onRefresh: () =>
          ref.read(readingNoteWorkspaceProvider.notifier).refresh(),
      child: ListView.builder(
        controller: widget.controller,
        padding: const EdgeInsets.fromLTRB(16, 4, 16, 96),
        itemCount: summaries.length,
        itemBuilder: (context, index) {
          final summary = summaries[index];
          return NoteBookSummaryCard(
            summary: summary,
            selected: isWide && summary.book.id == activeBookId,
            onTap: () => _openBookWorkspace(summary.book, isWide: isWide),
          );
        },
      ),
    );
  }

  Widget _buildAllNotesList(
    BuildContext context,
    ReadingNoteWorkspaceState state, {
    required bool isWide,
  }) {
    final items = state.items;
    if (items.isEmpty) {
      final (icon, title, subtitle) = switch (state.collection) {
        ReadingNoteCollection.trash => (
            Icons.delete_outline_rounded,
            '回收站为空',
            '移入回收站的笔记会暂存在这里，支持随时恢复',
          ),
        ReadingNoteCollection.favorites => (
            Icons.star_outline_rounded,
            '还没有收藏的笔记',
            '点击笔记卡片右上角星标即可快速收藏',
          ),
        ReadingNoteCollection.inbox => (
            Icons.inbox_outlined,
            '没有待整理的笔记',
            '标记为「稍后整理」的笔记会汇聚在这里',
          ),
        _ => (
            Icons.format_quote_rounded,
            state.search.isNotEmpty ? '没有匹配的笔记' : '还没有阅读笔记',
            state.search.isNotEmpty
                ? '试试更换关键词或切换筛选条件'
                : '在阅读页长按或滑动选中原文即可开始记录',
          ),
      };
      return AppleNotesEmptyState(
        icon: icon,
        title: title,
        subtitle: subtitle,
      );
    }

    final isTrash = state.collection == ReadingNoteCollection.trash;

    return RefreshIndicator(
      onRefresh: () =>
          ref.read(readingNoteWorkspaceProvider.notifier).refresh(),
      child: ListView.builder(
        controller: widget.controller,
        padding: const EdgeInsets.fromLTRB(16, 4, 16, 96),
        itemCount: items.length,
        itemBuilder: (context, index) {
          final item = items[index];
          final checked = _selectedIds.contains(item.identity);
          return ReadingNoteCard(
            item: item,
            showBookTitle: true,
            selected: isWide && state.selectedIdentity == item.identity,
            selectionMode: _selectionMode,
            checked: checked,
            onTap: () => _selectionMode
                ? _toggleSelected(item)
                : _openNoteDetail(item, isWide: isWide),
            onLongPress: () {
              if (!_selectionMode) {
                setState(() {
                  _selectionMode = true;
                  _selectedIds.add(item.identity);
                });
              }
            },
            onToggleFavorite: isTrash
                ? null
                : () => ref
                    .read(readingNoteWorkspaceProvider.notifier)
                    .toggleFavorite(item),
            onJumpToSource: () => _jumpToSource(item),
            onShareExcerpt: () => _shareExcerpt(item),
            onExport: () => showNotesExportSheet(
              context: context,
              book: item.book,
              items: [item],
              title: '导出本条笔记',
            ),
            onTrash: isTrash
                ? null
                : () async {
                    await ref
                        .read(readingNoteWorkspaceProvider.notifier)
                        .trashItem(item);
                    if (mounted) AnxToast.show('已移入回收站');
                  },
          );
        },
      ),
    );
  }

  Widget _buildAllNotesBatchBar(
    BuildContext context,
    ReadingNoteWorkspaceState state,
  ) {
    final isEInk = isSettingsEInkMode(context);
    final selectedItems = state.items
        .where((item) => _selectedIds.contains(item.identity))
        .toList();
    final singleBook = selectedItems.isNotEmpty &&
        selectedItems.every((i) => i.book.id == selectedItems.first.book.id);

    return Container(
      decoration: BoxDecoration(
        color: isEInk ? Colors.white : appleGroupedCardColor(context),
        border: Border(
          top: BorderSide(
            color: isEInk ? Colors.black : appleGroupedDividerColor(context),
            width: isEInk ? 1.5 : 0.6,
          ),
        ),
      ),
      child: SafeArea(
        top: false,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
          child: Row(
            children: [
              Text(
                '已选 ${selectedItems.length} 条',
                style: TextStyle(
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: appleSecondaryLabelColor(context),
                ),
              ),
              const Spacer(),
              if (singleBook) ...[
                SizedBox(
                  height: isEInk ? 44 : 40,
                  child: OutlinedButton.icon(
                    onPressed: () => showNotesExportSheet(
                      context: context,
                      book: selectedItems.first.book,
                      items: selectedItems,
                      title: '导出已选 ${selectedItems.length} 条笔记',
                    ),
                    icon: const Icon(Icons.ios_share_rounded, size: 17),
                    label: const Text('导出'),
                  ),
                ),
                const SizedBox(width: 8),
              ],
              if (state.collection != ReadingNoteCollection.trash)
                SizedBox(
                  height: isEInk ? 44 : 40,
                  child: FilledButton.icon(
                    style: isEInk
                        ? FilledButton.styleFrom(
                            backgroundColor: Colors.black,
                            foregroundColor: Colors.white,
                            shape: const RoundedRectangleBorder(),
                          )
                        : FilledButton.styleFrom(
                            backgroundColor:
                                Theme.of(context).colorScheme.error,
                            foregroundColor:
                                Theme.of(context).colorScheme.onError,
                          ),
                    onPressed: selectedItems.isEmpty
                        ? null
                        : () async {
                            await ref
                                .read(readingNoteWorkspaceProvider.notifier)
                                .batchTrash(selectedItems);
                            if (mounted) {
                              setState(() {
                                _selectionMode = false;
                                _selectedIds.clear();
                              });
                              AnxToast.show(
                                  '已将 ${selectedItems.length} 条笔记移入回收站');
                            }
                          },
                    icon: const Icon(Icons.delete_outline_rounded, size: 17),
                    label: const Text('移入回收站'),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  void _toggleSelected(ReadingNoteListItem item) {
    setState(() {
      if (!_selectedIds.remove(item.identity)) {
        _selectedIds.add(item.identity);
      }
    });
  }

  Future<void> _openBookWorkspace(Book book, {required bool isWide}) async {
    if (isWide) {
      setState(() => _tabletSelectedBookId = book.id);
      return;
    }
    await Navigator.push<void>(
      context,
      MaterialPageRoute(builder: (_) => BookReadingNotesPage(book: book)),
    );
    if (mounted) {
      await ref.read(readingNoteWorkspaceProvider.notifier).refresh();
    }
  }

  Future<void> _openNoteDetail(
    ReadingNoteListItem item, {
    required bool isWide,
  }) async {
    if (isWide) {
      ref.read(readingNoteWorkspaceProvider.notifier).select(item.identity);
      return;
    }
    await Navigator.push<void>(
      context,
      MaterialPageRoute(
        builder: (routeContext) => Scaffold(
          backgroundColor: appleGroupedBackgroundColor(routeContext),
          appBar: AppBar(
            backgroundColor: appleGroupedBackgroundColor(routeContext),
            surfaceTintColor: Colors.transparent,
            elevation: 0,
            title: Text(
              item.title.trim().isEmpty ? '笔记详情' : item.title.trim(),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w600),
            ),
          ),
          body: SafeArea(
            top: false,
            child: ReadingNoteDetail(
              item: item,
              onDeleted: () {
                if (Navigator.of(routeContext).canPop()) {
                  Navigator.of(routeContext).pop();
                }
              },
            ),
          ),
        ),
      ),
    );
    if (mounted) {
      await ref.read(readingNoteWorkspaceProvider.notifier).refresh();
    }
  }

  Future<void> _openTagFilterSheet(
    BuildContext context,
    ReadingNoteWorkspaceState state,
  ) async {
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
      builder: (sheetContext) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 14, 16, 20),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Text(
                    '按标签筛选',
                    style: TextStyle(
                      fontSize: 17,
                      fontWeight: FontWeight.w700,
                      color: isEInk
                          ? Colors.black
                          : Theme.of(sheetContext).colorScheme.onSurface,
                    ),
                  ),
                  const Spacer(),
                  if (state.collection == ReadingNoteCollection.tag)
                    TextButton(
                      onPressed: () {
                        Navigator.pop(sheetContext);
                        ref
                            .read(readingNoteWorkspaceProvider.notifier)
                            .setCollection(ReadingNoteCollection.recent);
                      },
                      child: const Text('清除标签筛选'),
                    ),
                ],
              ),
              const SizedBox(height: 12),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (final tag in state.tags)
                    AppleNotesFilterPill(
                      label: '#${tag.name}',
                      selected: state.collection == ReadingNoteCollection.tag &&
                          state.tagId == tag.id,
                      onTap: () {
                        Navigator.pop(sheetContext);
                        ref
                            .read(readingNoteWorkspaceProvider.notifier)
                            .setCollection(
                              ReadingNoteCollection.tag,
                              tagId: tag.id,
                            );
                      },
                    ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _jumpToSource(ReadingNoteListItem item) async {
    final cfi = item.cfi;
    if (item.book.isDeleted || cfi == null || cfi.isEmpty) {
      AnxToast.show('原位置不可用，已保留文本快照');
      return;
    }
    await pushToReadingPage(ref, context, item.book, cfi: cfi);
  }

  Future<void> _shareExcerpt(ReadingNoteListItem item) async {
    final excerpt =
        item.quote.trim().isNotEmpty ? item.quote.trim() : item.body.trim();
    if (excerpt.isEmpty) {
      AnxToast.show('暂无可分享的摘录内容');
      return;
    }
    await ExcerptShareService.showShareExcerpt(
      context: context,
      bookTitle: item.book.title,
      author: item.book.author,
      excerpt: excerpt,
      chapter: item.chapter.isEmpty ? null : item.chapter,
    );
  }
}

extension _FirstOrNull<T> on Iterable<T> {
  T? get firstOrNull => isEmpty ? null : first;
}
