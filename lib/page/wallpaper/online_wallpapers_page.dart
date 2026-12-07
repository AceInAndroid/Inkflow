import 'dart:typed_data';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/page/wallpaper/workshop_ui.dart';
import 'package:anx_reader/service/wallpaper/online_wallpapers.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:flutter/material.dart';

class OnlineWallpapersPage extends StatefulWidget {
  const OnlineWallpapersPage({
    super.key,
    required this.store,
    required this.library,
    required this.buildLocalPreview,
  });

  final WallpaperStore store;
  final OnlineWallpapers library;
  final Widget Function(WallpaperArtwork) buildLocalPreview;

  @override
  State<OnlineWallpapersPage> createState() => _OnlineWallpapersPageState();
}

class _OnlineWallpapersPageState extends State<OnlineWallpapersPage> {
  late var _catalog = widget.library.load();
  int _selected = 0;

  void _reload() => setState(() {
        _selected = 0;
        _catalog = widget.library.load();
      });

  @override
  Widget build(BuildContext context) => WorkshopSurface(
          child: Scaffold(
        appBar: AppBar(title: const Text('在线壁纸'), actions: [
          IconButton(
              tooltip: '刷新图库',
              onPressed: _reload,
              icon: const Icon(Icons.refresh)),
        ]),
        body: FutureBuilder<List<OnlineWallpaperSection>>(
          future: _catalog,
          builder: (context, snapshot) {
            if (snapshot.connectionState != ConnectionState.done) {
              return const Center(child: Text('正在加载图库…'));
            }
            if (snapshot.hasError) {
              return Center(
                child: Column(mainAxisSize: MainAxisSize.min, children: [
                  const Text('无法加载在线壁纸，请检查网络后重试'),
                  TextButton(onPressed: _reload, child: const Text('重试')),
                ]),
              );
            }
            final sections = snapshot.requireData;
            if (sections.first.count == 0) {
              return const Center(child: Text('暂无在线壁纸'));
            }
            final section = sections[_selected];
            return Column(children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(12, 8, 12, 0),
                child: InputDecorator(
                  decoration: const InputDecoration(
                    labelText: '图片分类',
                    border: OutlineInputBorder(),
                    contentPadding: EdgeInsets.symmetric(horizontal: 12),
                  ),
                  child: DropdownButtonHideUnderline(
                    child: DropdownButton<int>(
                      isExpanded: true,
                      value: _selected,
                      items: [
                        for (final (index, group) in sections.indexed)
                          DropdownMenuItem(
                            value: index,
                            child: Text(
                              '${group.name ?? '全部'} · ${group.count} 张',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                      ],
                      onChanged: (index) {
                        if (index != null) {
                          setState(() => _selected = index);
                        }
                      },
                    ),
                  ),
                ),
              ),
              Expanded(
                child: _OnlineGrid(
                  key: ObjectKey(section),
                  section: section,
                  library: widget.library,
                  store: widget.store,
                  buildLocalPreview: widget.buildLocalPreview,
                ),
              ),
            ]);
          },
        ),
      ));
}

class _OnlineGrid extends StatefulWidget {
  const _OnlineGrid({
    super.key,
    required this.section,
    required this.library,
    required this.store,
    required this.buildLocalPreview,
  });

  final OnlineWallpaperSection section;
  final OnlineWallpapers library;
  final WallpaperStore store;
  final Widget Function(WallpaperArtwork) buildLocalPreview;

  @override
  State<_OnlineGrid> createState() => _OnlineGridState();
}

class _OnlineGridState extends State<_OnlineGrid> {
  final _scroll = ScrollController(keepScrollOffset: false);
  final _items = <OnlineWallpaper>[];
  final _seen = <String>{};
  OnlineWallpaperBatch? _last;
  Future<void>? _pending;
  bool _loading = false;
  bool _failed = false;

  bool get _hasMore => _items.length < widget.section.count;

  @override
  void initState() {
    super.initState();
    _scroll.addListener(_loadNearEnd);
    _loadNext();
  }

  @override
  void dispose() {
    _scroll.dispose();
    super.dispose();
  }

  void _loadNearEnd() {
    if (!_failed && _scroll.position.extentAfter < 240) _loadNext();
  }

  Future<void> _loadNext() {
    if (!_hasMore) return Future.value();
    return _pending ??= _readNext().whenComplete(() => _pending = null);
  }

  Future<void> _readNext() async {
    setState(() {
      _loading = true;
      _failed = false;
    });
    try {
      final batch = await widget.library.loadPage(widget.section, after: _last);
      if (!mounted) return;
      final ids = batch.items.map((item) => item.imageHash);
      if (ids.any(_seen.contains)) {
        throw const FormatException('重复的在线壁纸编号');
      }
      setState(() {
        _seen.addAll(ids);
        _items.addAll(batch.items);
        _last = batch;
        _loading = false;
      });
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _failed = true;
        _loading = false;
      });
    }
  }

  Future<bool> _preparePreview(int index) async {
    await _loadNext();
    return mounted && index < _items.length;
  }

  void _open(int index, Future<Uint8List>? thumbnail) {
    Navigator.of(context).push(workshopRoute((_) => WorkshopPreviewPager(
          initialIndex: index,
          count: widget.section.count,
          prepare: (next) =>
              next < _items.length ? null : _preparePreview(next),
          builder: (current, controls, switching) => _OnlinePreview(
            item: _items[current],
            store: widget.store,
            library: widget.library,
            thumbnail: current == index ? thumbnail : null,
            buildLocalPreview: widget.buildLocalPreview,
            controls: controls,
            switching: switching,
          ),
        )));
  }

  Widget _footer() {
    if (_loading) return const Text('正在加载壁纸…');
    if (_failed) {
      return Column(mainAxisSize: MainAxisSize.min, children: [
        const Text('无法加载壁纸，请检查网络后重试'),
        TextButton(onPressed: _loadNext, child: const Text('重试加载')),
      ]);
    }
    return TextButton(onPressed: _loadNext, child: const Text('加载更多'));
  }

  @override
  Widget build(BuildContext context) => CustomScrollView(
        controller: _scroll,
        cacheExtent: 0,
        slivers: [
          SliverPadding(
            padding: const EdgeInsets.all(16),
            sliver: SliverGrid.builder(
              gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
                maxCrossAxisExtent: 220,
                childAspectRatio: .65,
                crossAxisSpacing: 10,
                mainAxisSpacing: 10,
              ),
              itemCount: _items.length,
              itemBuilder: (context, index) {
                final item = _items[index];
                return _OnlineTile(
                  key: ValueKey(item.imageHash),
                  item: item,
                  library: widget.library,
                  onOpen: (thumbnail) => _open(index, thumbnail),
                );
              },
            ),
          ),
          if (_hasMore)
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.only(bottom: 16),
                child: Center(child: _footer()),
              ),
            ),
        ],
      );
}

class _OnlineTile extends StatefulWidget {
  const _OnlineTile(
      {super.key,
      required this.item,
      required this.library,
      required this.onOpen});

  final OnlineWallpaper item;
  final OnlineWallpapers library;
  final void Function(Future<Uint8List>?) onOpen;

  @override
  State<_OnlineTile> createState() => _OnlineTileState();
}

class _OnlineTileState extends State<_OnlineTile> {
  late final _thumbnail = widget.library.thumbnail(widget.item);

  @override
  Widget build(BuildContext context) => Card(
        margin: EdgeInsets.zero,
        elevation: 0,
        clipBehavior: Clip.antiAlias,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(6),
          side: BorderSide(color: Theme.of(context).colorScheme.outline),
        ),
        child: FutureBuilder<Uint8List>(
          future: _thumbnail,
          builder: (context, snapshot) => InkWell(
            onTap: () => widget.onOpen(snapshot.hasError ? null : _thumbnail),
            child: Column(children: [
              Flexible(
                  child:
                      AspectRatio(aspectRatio: 3 / 4, child: _image(snapshot))),
              Padding(
                padding: const EdgeInsets.all(8),
                child: Text(widget.item.title,
                    maxLines: 1, overflow: TextOverflow.ellipsis),
              ),
            ]),
          ),
        ),
      );
}

Widget _image(AsyncSnapshot<Uint8List> snapshot) {
  const unavailable = Center(child: Icon(Icons.broken_image_outlined));
  if (snapshot.hasError) return unavailable;
  final bytes = snapshot.data;
  if (bytes == null) return const Center(child: Icon(Icons.image_outlined));
  return Image.memory(bytes,
      fit: BoxFit.contain, errorBuilder: (_, __, ___) => unavailable);
}

class _OnlinePreview extends StatefulWidget {
  const _OnlinePreview(
      {required this.item,
      required this.store,
      required this.library,
      required this.thumbnail,
      required this.buildLocalPreview,
      required this.controls,
      required this.switching});

  final OnlineWallpaper item;
  final WallpaperStore store;
  final OnlineWallpapers library;
  final Future<Uint8List>? thumbnail;
  final Widget Function(WallpaperArtwork) buildLocalPreview;
  final WorkshopPreviewControls? controls;
  final bool switching;

  @override
  State<_OnlinePreview> createState() => _OnlinePreviewState();
}

class _OnlinePreviewState extends State<_OnlinePreview> {
  late var _thumbnail =
      widget.thumbnail ?? widget.library.thumbnail(widget.item);
  WallpaperArtwork? _saved;
  bool _busy = true;
  bool _saving = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _prepare(download: false);
  }

  Future<void> _prepare({required bool download}) async {
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      var artwork = await widget.store.downloadedWallpaper(widget.item);
      if (artwork == null && download && mounted) {
        final bytes = await widget.library.download(widget.item);
        if (!mounted) return;
        setState(() => _saving = true);
        artwork = await widget.store.saveOnlineWallpaper(widget.item, bytes);
      }
      if (mounted) {
        final local = artwork;
        setState(() => _saved = local);
        if (download && local != null) {
          Navigator.of(context)
              .push(workshopRoute((_) => widget.buildLocalPreview(local)));
        }
      }
    } catch (_) {
      if (mounted) {
        setState(() => _error = download ? '下载失败，请重试' : '无法读取下载状态');
      }
    } finally {
      if (mounted) {
        setState(() {
          _busy = false;
          _saving = false;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final saved = _saved;
    return WorkshopSurface(
        child: PopScope(
      canPop: !_saving,
      child: Scaffold(
        appBar: AppBar(
          title: Text(widget.item.title, maxLines: 1),
          bottom: widget.controls?.call(!_busy),
        ),
        body: Column(children: [
          Expanded(
            child: Center(
              child: FutureBuilder<Uint8List>(
                future: _thumbnail,
                builder: (context, snapshot) => snapshot.connectionState ==
                            ConnectionState.done &&
                        snapshot.hasError
                    ? TextButton.icon(
                        onPressed: () => setState(() =>
                            _thumbnail = widget.library.thumbnail(widget.item)),
                        icon: const Icon(Icons.refresh),
                        label: const Text('重试加载预览'),
                      )
                    : _image(snapshot),
              ),
            ),
          ),
          SafeArea(
            top: false,
            minimum: const EdgeInsets.all(16),
            child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text('${widget.item.credit} · 1440 × 1920',
                      textAlign: TextAlign.center),
                  if (_error case final error?)
                    Text(error, textAlign: TextAlign.center),
                  const SizedBox(height: 8),
                  FilledButton.icon(
                    onPressed: _busy || widget.switching
                        ? null
                        : saved != null
                            ? () => Navigator.of(context).push(workshopRoute(
                                (_) => widget.buildLocalPreview(saved)))
                            : () => _prepare(download: true),
                    icon: Icon(saved == null ? Icons.download : Icons.check),
                    label: Text(_busy
                        ? '请稍候…'
                        : saved == null
                            ? '下载到本机'
                            : '打开已下载作品'),
                  ),
                ]),
          ),
        ]),
      ),
    ));
  }
}
