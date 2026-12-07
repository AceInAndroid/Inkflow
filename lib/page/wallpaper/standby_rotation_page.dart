import 'dart:async';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/page/wallpaper/workshop_ui.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

String artworkTitle(WallpaperArtwork artwork) =>
    artwork.document.template == WallpaperTemplate.badge
        ? artwork.document.name
        : artwork.document.title;

Future<StandbyRotationStatus> addRotationWorks(
        Iterable<WallpaperArtwork> artworks) =>
    DevicePlatform.instance.addStandbyRotationImages(artworks
        .map((artwork) => (path: artwork.path, title: artworkTitle(artwork))));

String rotationError(Object error) =>
    error is PlatformException ? error.message ?? '设备操作失败' : '$error';

class StandbyRotationPage extends StatefulWidget {
  const StandbyRotationPage({super.key, required this.store});
  final WallpaperStore store;

  @override
  State<StandbyRotationPage> createState() => _StandbyRotationPageState();
}

class _StandbyRotationPageState extends State<StandbyRotationPage>
    with WidgetsBindingObserver {
  final _device = DevicePlatform.instance;
  late final StreamSubscription<void> _changes;
  StandbyRotationStatus? _state;
  bool _busy = false;
  String? _message;
  int _readGeneration = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _changes = _device.standbyRotationChanges.listen((_) => _load());
    _load();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _changes.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _load();
  }

  Future<void> _load() async {
    if (_busy) return;
    final ticket = ++_readGeneration;
    try {
      final state = await _device.getStandbyRotation();
      if (mounted && ticket == _readGeneration) setState(() => _state = state);
    } catch (error) {
      if (mounted && ticket == _readGeneration) {
        setState(() => _message = rotationError(error));
      }
    }
  }

  Future<void> _run(Future<String?> Function() action) async {
    if (_busy) return;
    _readGeneration++;
    setState(() {
      _busy = true;
      _message = null;
    });
    try {
      final message = await action();
      if (mounted) setState(() => _message = message);
    } catch (error) {
      if (mounted) setState(() => _message = rotationError(error));
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        await _load();
      }
    }
  }

  Future<void> _change(Future<StandbyRotationStatus> Function() action) =>
      _run(() async {
        await action();
        return null;
      });

  Future<bool> _confirm(String title, String detail, String action) async =>
      await showDialog<bool>(
          context: context,
          builder: (context) => AlertDialog(
                title: Text(title),
                content: Text(detail),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(context),
                      child: const Text('取消')),
                  TextButton(
                      onPressed: () => Navigator.pop(context, true),
                      child: Text(action)),
                ],
              )) ==
      true;

  Future<void> _toggle(bool on) async {
    if (on &&
        !await _confirm(
            '开启随机轮换？',
            '请先在 Magisk 31.1 中授予 Anx Reader Root 权限。开启时备份当前壁纸，并为下次待机准备第一张。',
            '开启')) {
      return;
    }
    if (mounted) {
      await _change(
          on ? _device.startStandbyRotation : _device.stopStandbyRotation);
    }
  }

  Future<void> _restore() async {
    if (await _confirm('恢复开启前的壁纸？', '将停止轮换，并恢复本次开启前的待机壁纸。', '恢复') && mounted) {
      await _change(_device.restoreBeforeStandbyRotation);
    }
  }

  Future<void> _folder() => _run(() async {
        final documents = await _device.pickStandbyFolder();
        if (documents == null) return null;
        try {
          final result = await widget.store
              .importPortraitFolder(documents, _device.readStandbyFolderImage);
          final added = result.artworks.isEmpty
              ? 0
              : (await addRotationWorks(result.artworks)).added;
          return '导入 ${result.imported} 张，加入轮换 $added 张，跳过 ${result.skipped} 张';
        } finally {
          await _device.closeStandbyFolder();
        }
      });

  Future<void> _local() async {
    await Navigator.of(context).push(workshopRoute((_) =>
        LocalWallpaperGallery(store: widget.store, rotationSupported: true)));
    if (mounted) await _load();
  }

  @override
  Widget build(BuildContext context) {
    final state = _state;
    final current = state?.current;
    final enabled = state?.enabled == true;
    final count = state?.images.length ?? 0;
    final canStart = count >= 2 && state?.uncertain != true;
    return WorkshopSurface(
      child: Scaffold(
        appBar: AppBar(title: const Text('随机待机壁纸')),
        body: PopScope(
          canPop: !_busy,
          child: ListView.builder(
            padding: const EdgeInsets.all(16),
            itemCount: count + 1,
            itemBuilder: (context, index) {
              if (index > 0) {
                final item = state!.images[index - 1];
                return ListTile(
                  key: ValueKey(item.hash),
                  contentPadding: EdgeInsets.zero,
                  leading:
                      SizedBox(width: 36, child: WorkshopThumbnail(item.path)),
                  title: Text(item.title,
                      maxLines: 2, overflow: TextOverflow.ellipsis),
                  subtitle:
                      item.hash == current?.hash ? const Text('当前') : null,
                  trailing: IconButton(
                    tooltip: '移除 ${item.title}',
                    icon: const Icon(Icons.remove_circle_outline),
                    onPressed: _busy
                        ? null
                        : () => _change(() =>
                            _device.removeStandbyRotationImage(item.hash)),
                  ),
                );
              }
              return Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    WorkshopSection(title: '待机壁纸', rows: [
                      ListTile(
                        leading: SizedBox(
                            width: 36, child: WorkshopThumbnail(current?.path)),
                        title: Text(current?.title ??
                            (state?.uncertain == true ? '当前壁纸未核实' : '当前系统壁纸')),
                        subtitle: Text(state == null
                            ? '状态未读取'
                            : enabled
                                ? (state.error == null
                                    ? '随机轮换 · $count 张'
                                    : '轮换已暂停 · $count 张')
                                : '未开启轮换 · $count 张'),
                      ),
                      SwitchListTile(
                        title: const Text('随机轮换'),
                        subtitle: enabled
                            ? const Text('停止后保留当前壁纸')
                            : count < 2
                                ? const Text('至少添加两张有效壁纸')
                                : null,
                        value: enabled,
                        onChanged:
                            !_busy && (enabled || canStart) ? _toggle : null,
                      ),
                      if (enabled)
                        ListTile(
                          leading: const Icon(Icons.shuffle),
                          title: Text(state?.error == null ? '换一张' : '重试换一张'),
                          enabled: !_busy && count >= 2,
                          onTap: !_busy && count >= 2
                              ? () => _change(_device.nextStandbyRotation)
                              : null,
                        ),
                      if (state?.hasBaseline == true)
                        ListTile(
                          leading: const Icon(Icons.history),
                          title: const Text('恢复开启前的壁纸'),
                          enabled: !_busy,
                          onTap: _busy ? null : _restore,
                        ),
                    ]),
                    if (_busy)
                      const Padding(
                          padding: EdgeInsets.only(bottom: 12),
                          child: Text('正在处理…')),
                    if ((_message ?? state?.error) case final message?)
                      Padding(
                          padding: const EdgeInsets.only(bottom: 12),
                          child: Text(message)),
                    if (state == null && !_busy && _message != null)
                      OutlinedButton(
                          onPressed: _load, child: const Text('重试读取')),
                    WorkshopSection(title: '添加图片', rows: [
                      ListTile(
                          leading: const Icon(Icons.folder_outlined),
                          title: const Text('从文件夹导入'),
                          subtitle: const Text('1440 × 1920 PNG · 每张不超过 4 MB'),
                          enabled: !_busy,
                          onTap: _busy ? null : _folder),
                      ListTile(
                          leading: const Icon(Icons.photo_library_outlined),
                          title: const Text('从本机作品选择'),
                          enabled: !_busy,
                          onTap: _busy ? null : _local),
                    ]),
                    Padding(
                        padding: const EdgeInsets.only(bottom: 8),
                        child: Text('轮换列表 · $count 张',
                            style:
                                const TextStyle(fontWeight: FontWeight.w700))),
                    if (count == 0) const Text('暂无轮换图片'),
                  ]);
            },
          ),
        ),
      ),
    );
  }
}

class LocalWallpaperGallery extends StatefulWidget {
  const LocalWallpaperGallery(
      {super.key,
      required this.store,
      required this.rotationSupported,
      this.preview,
      this.onImport});
  final WallpaperStore store;
  final bool rotationSupported;
  final Widget Function(WallpaperArtwork, WorkshopPreviewControls?)? preview;
  final Future<void> Function()? onImport;

  @override
  State<LocalWallpaperGallery> createState() => _LocalWallpaperGalleryState();
}

class _LocalWallpaperGalleryState extends State<LocalWallpaperGallery> {
  late Future<List<WallpaperArtwork>> _items = widget.store.gallery();
  late bool _selecting = widget.preview == null;
  final _selected = <String>{};
  bool _busy = false;

  Future<void> _add(List<WallpaperArtwork> items) async {
    setState(() => _busy = true);
    try {
      final result = await addRotationWorks(
          items.where((artwork) => _selected.contains(artwork.path)));
      if (!mounted) return;
      final message =
          '已加入 ${result.added} 张${result.invalid > 0 ? '，跳过 ${result.invalid} 张无效图片' : ''}';
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text(message)));
      if (widget.preview == null) {
        Navigator.of(context).pop();
      } else {
        setState(() {
          _selected.clear();
          _selecting = false;
        });
      }
    } catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(rotationError(error))));
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _import() async {
    setState(() => _busy = true);
    try {
      await widget.onImport!();
    } finally {
      if (mounted) {
        setState(() {
          _busy = false;
          _items = widget.store.gallery();
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) => WorkshopSurface(
        child: FutureBuilder<List<WallpaperArtwork>>(
          future: _items,
          builder: (context, snapshot) {
            final items = snapshot.data
                ?.where((item) => !_selecting || !item.document.landscape)
                .toList();
            return Scaffold(
              appBar: AppBar(title: const Text('本机作品'), actions: [
                if (widget.onImport != null && !_selecting)
                  IconButton(
                      tooltip: '批量导入竖版 PNG',
                      icon: const Icon(Icons.file_download_outlined),
                      onPressed: _busy ? null : _import),
                if (widget.rotationSupported && widget.preview != null)
                  TextButton(
                      onPressed: _busy
                          ? null
                          : () => setState(() {
                                _selecting = !_selecting;
                                _selected.clear();
                              }),
                      child: Text(_selecting ? '取消' : '选择')),
              ]),
              body: snapshot.hasError
                  ? Center(
                      child: TextButton(
                          onPressed: () =>
                              setState(() => _items = widget.store.gallery()),
                          child: const Text('无法读取作品 · 重试')))
                  : items == null
                      ? const Center(child: Text('正在读取…'))
                      : items.isEmpty
                          ? Center(
                              child: Text(_selecting ? '暂无竖版本机作品' : '暂无本机作品'))
                          : GridView.builder(
                              padding: const EdgeInsets.all(16),
                              gridDelegate:
                                  const SliverGridDelegateWithMaxCrossAxisExtent(
                                      maxCrossAxisExtent: 192,
                                      childAspectRatio: .59,
                                      crossAxisSpacing: 12,
                                      mainAxisSpacing: 12),
                              itemCount: items.length,
                              itemBuilder: (context, index) {
                                final item = items[index];
                                final selected = _selected.contains(item.path);
                                return Semantics(
                                  selected: _selecting ? selected : null,
                                  child: InkWell(
                                    onTap: _busy
                                        ? null
                                        : () async {
                                            if (_selecting) {
                                              setState(() {
                                                if (!_selected.add(item.path)) {
                                                  _selected.remove(item.path);
                                                }
                                              });
                                            } else {
                                              await Navigator.of(context).push(
                                                workshopRoute(
                                                  (_) => WorkshopPreviewPager(
                                                    initialIndex: index,
                                                    count: items.length,
                                                    builder: (current, controls,
                                                            _) =>
                                                        widget.preview!(
                                                            items[current],
                                                            controls),
                                                  ),
                                                ),
                                              );
                                              if (mounted) {
                                                setState(() => _items =
                                                    widget.store.gallery());
                                              }
                                            }
                                          },
                                    child: Column(
                                        crossAxisAlignment:
                                            CrossAxisAlignment.stretch,
                                        children: [
                                          Stack(children: [
                                            WorkshopThumbnail(item.path),
                                            if (_selecting)
                                              Positioned(
                                                  top: 5,
                                                  right: 5,
                                                  child: DecoratedBox(
                                                      decoration: BoxDecoration(
                                                          color: Colors.white,
                                                          border: Border.all(
                                                              color:
                                                                  Colors.black,
                                                              width: selected
                                                                  ? 2
                                                                  : 1)),
                                                      child: Icon(
                                                          selected
                                                              ? Icons.check
                                                              : Icons.remove,
                                                          size: 22))),
                                          ]),
                                          Expanded(
                                              child: Padding(
                                                  padding:
                                                      const EdgeInsets.only(
                                                          top: 4),
                                                  child: Text(
                                                      artworkTitle(item),
                                                      maxLines: 2,
                                                      overflow: TextOverflow
                                                          .ellipsis))),
                                        ]),
                                  ),
                                );
                              },
                            ),
              bottomNavigationBar: !_selecting || items == null
                  ? null
                  : SafeArea(
                      minimum: const EdgeInsets.all(16),
                      child: FilledButton.icon(
                        onPressed: _busy || _selected.isEmpty
                            ? null
                            : () => _add(items),
                        icon: const Icon(Icons.playlist_add),
                        label:
                            Text(_busy ? '正在加入…' : '加入轮换（${_selected.length}）'),
                      ),
                    ),
            );
          },
        ),
      );
}
