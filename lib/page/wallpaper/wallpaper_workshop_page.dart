import 'dart:async';
import 'dart:io';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/page/wallpaper/online_wallpapers_page.dart';
import 'package:anx_reader/page/wallpaper/standby_rotation_page.dart';
import 'package:anx_reader/page/wallpaper/workshop_ui.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:anx_reader/service/wallpaper/builtin_wallpapers.dart';
import 'package:anx_reader/service/wallpaper/online_wallpapers.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_renderer.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:path/path.dart' as p;
import 'package:share_plus/share_plus.dart';

String _newDocumentId() => DateTime.now().microsecondsSinceEpoch.toString();

String _templateName(WallpaperTemplate template) => switch (template) {
      WallpaperTemplate.badge => '工牌',
      WallpaperTemplate.calligraphy => '毛笔书法',
      WallpaperTemplate.poster => '开机海报',
      WallpaperTemplate.photo => '全屏图片',
    };

class WallpaperWorkshopPage extends StatefulWidget {
  const WallpaperWorkshopPage({super.key, this.store});
  final WallpaperStore? store;
  @override
  State<WallpaperWorkshopPage> createState() => _WallpaperWorkshopPageState();
}

class _WallpaperWorkshopPageState extends State<WallpaperWorkshopPage>
    with WidgetsBindingObserver {
  final _device = DevicePlatform.instance;
  late final StreamSubscription<void> _rotationChanges;
  WallpaperStore? _store;
  List<WallpaperDocument> _drafts = [];
  List<WallpaperArtwork> _gallery = [];
  String? _error;
  bool _rotationSupported = false;
  StandbyRotationStatus? _rotation;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _rotationChanges =
        _device.standbyRotationChanges.listen((_) => _loadRotation());
    _load();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _rotationChanges.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _loadRotation();
  }

  Future<void> _loadRotation() async {
    if (!_rotationSupported) return;
    StandbyRotationStatus? rotation;
    try {
      rotation = await _device.getStandbyRotation();
    } on PlatformException {/* The settings page exposes the error. */}
    if (mounted) setState(() => _rotation = rotation);
  }

  Future<void> _load() async {
    try {
      final store = widget.store ?? await WallpaperStore.open();
      final drafts = await store.drafts();
      final gallery = await store.gallery();
      if (!mounted) return;
      setState(() {
        _store = store;
        _drafts = drafts;
        _gallery = gallery;
        _error = null;
      });
      if (!_rotationSupported) {
        try {
          final capabilities = await _device.getCapabilities();
          if (!mounted) return;
          setState(() => _rotationSupported =
              capabilities['standbyRotationSupported'] == true);
        } on PlatformException {/* Do not block the offline gallery. */}
      }
      await _loadRotation();
    } catch (error) {
      if (mounted) setState(() => _error = '无法读取本机作品：$error');
    }
  }

  Future<void> _edit(WallpaperDocument document) async {
    await _open(
        (_) => _WallpaperEditorPage(document: document, store: _store!));
  }

  Future<void> _open(WidgetBuilder builder) async {
    await Navigator.of(context).push(workshopRoute(builder));
    await _load();
  }

  Widget _preview(WallpaperArtwork artwork,
          [WorkshopPreviewControls? controls]) =>
      _WallpaperPreviewPage(
          artwork: artwork, store: _store!, controls: controls);

  Future<void> _importPortraits() async {
    try {
      final selected = await FilePicker.platform.pickFiles(
          allowMultiple: true,
          type: FileType.custom,
          allowedExtensions: ['png']);
      if (!mounted || selected == null) return;
      final result = await _store!
          .importPortraits(selected.paths.whereType<String>().toList());
      await _load();
      if (!mounted) return;
      final skipped = selected.files.length - result.imported;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(
          content: Text(
              '已导入 ${result.imported} 张${skipped == 0 ? '' : '，跳过 $skipped 张（限 1440 × 1920 PNG）'}')));
    } catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text('导入失败：$error')));
      }
    }
  }

  ListTile _row(IconData icon, String title, VoidCallback onTap,
          {String? detail, Widget? leading}) =>
      ListTile(
        leading: leading ?? Icon(icon),
        title: Text(title),
        subtitle: detail == null ? null : Text(detail),
        trailing: const Icon(Icons.chevron_right),
        onTap: onTap,
      );

  void _new() => _open((_) => WorkshopSurface(
        child: Scaffold(
          appBar: AppBar(title: const Text('新建壁纸')),
          body: ListView(padding: const EdgeInsets.all(16), children: [
            WorkshopSection(title: '模板', rows: [
              for (final template in WallpaperTemplate.values)
                _row(
                    switch (template) {
                      WallpaperTemplate.badge => Icons.badge_outlined,
                      WallpaperTemplate.calligraphy => Icons.brush_outlined,
                      WallpaperTemplate.poster => Icons.image_outlined,
                      WallpaperTemplate.photo => Icons.crop_portrait_outlined,
                    },
                    _templateName(template),
                    () => _edit(WallpaperDocument(
                          id: _newDocumentId(),
                          template: template,
                          title: switch (template) {
                            WallpaperTemplate.calligraphy => '宁静致远',
                            WallpaperTemplate.photo => '我的壁纸',
                            _ => '读书，遇见更大的世界',
                          },
                          border: template != WallpaperTemplate.photo,
                          name: '你的名字',
                          company: '你的单位',
                          role: '职位',
                        ))),
            ]),
          ]),
        ),
      ));

  void _license(BuildContext context) async {
    final license =
        await rootBundle.loadString('assets/fonts/MaShanZheng-OFL.txt');
    if (!context.mounted) return;
    showDialog<void>(
        context: context,
        builder: (context) => AlertDialog(
              title: const Text('马善政字体 · SIL OFL 1.1'),
              content: SingleChildScrollView(child: SelectableText(license)),
              actions: [
                TextButton(
                    onPressed: () => Navigator.pop(context),
                    child: const Text('关闭'))
              ],
            ));
  }

  @override
  Widget build(BuildContext context) {
    final rotation = _rotation;
    final current = rotation?.current;
    return WorkshopSurface(
        child: Builder(
            builder: (context) => Scaffold(
                  appBar: AppBar(title: const Text('壁纸工坊'), actions: [
                    IconButton(
                        tooltip: '字体许可',
                        icon: const Icon(Icons.info_outline),
                        onPressed: () => _license(context)),
                  ]),
                  body: _error != null
                      ? Center(
                          child:
                              Column(mainAxisSize: MainAxisSize.min, children: [
                          Text(_error!),
                          TextButton(onPressed: _load, child: const Text('重试')),
                        ]))
                      : _store == null
                          ? const Center(child: Text('正在读取…'))
                          : ListView(
                              padding: const EdgeInsets.all(16),
                              children: [
                                  if (_rotationSupported)
                                    WorkshopSection(title: '待机壁纸', rows: [
                                      _row(
                                          Icons.wallpaper_outlined,
                                          '随机待机壁纸',
                                          () => _open((_) =>
                                              StandbyRotationPage(
                                                  store: _store!)),
                                          leading: SizedBox(
                                              width: 36,
                                              child: WorkshopThumbnail(
                                                  current?.path)),
                                          detail: rotation == null
                                              ? '状态未读取'
                                              : '${rotation.uncertain ? '当前壁纸未核实' : rotation.enabled ? (rotation.error == null ? '随机轮换' : '轮换已暂停') : '固定壁纸'} · ${rotation.images.length} 张'
                                                  '${current == null ? '' : '\n${current.title}'}'),
                                    ]),
                                  WorkshopSection(title: '图库', rows: [
                                    _row(
                                        Icons.photo_library_outlined,
                                        '本机作品',
                                        () =>
                                            _open((_) => LocalWallpaperGallery(
                                                  store: _store!,
                                                  rotationSupported:
                                                      _rotationSupported,
                                                  preview: _preview,
                                                  onImport: _importPortraits,
                                                )),
                                        detail: '${_gallery.length} 张'),
                                    _row(
                                        Icons.collections_outlined,
                                        '内置墨水屏壁纸',
                                        () => _open((_) =>
                                            _BuiltinWallpapersPage(
                                                store: _store!))),
                                    _row(
                                        Icons.cloud_download_outlined,
                                        '在线壁纸',
                                        () => _open((_) => OnlineWallpapersPage(
                                            store: _store!,
                                            library: OnlineWallpapers(),
                                            buildLocalPreview: _preview))),
                                  ]),
                                  WorkshopSection(title: '创作', rows: [
                                    _row(Icons.add, '新建壁纸', _new),
                                    _row(
                                        Icons.edit_outlined,
                                        '本机草稿',
                                        () => _open(
                                            (_) => _DraftsPage(store: _store!)),
                                        detail: '${_drafts.length} 份'),
                                  ]),
                                ]),
                )));
  }
}

class _DraftsPage extends StatefulWidget {
  const _DraftsPage({required this.store});
  final WallpaperStore store;

  @override
  State<_DraftsPage> createState() => _DraftsPageState();
}

class _DraftsPageState extends State<_DraftsPage> {
  late var _drafts = widget.store.drafts();

  @override
  Widget build(BuildContext context) => WorkshopSurface(
          child: Scaffold(
        appBar: AppBar(title: const Text('本机草稿')),
        body: FutureBuilder<List<WallpaperDocument>>(
            future: _drafts,
            builder: (context, snapshot) {
              if (snapshot.hasError) {
                return Center(
                    child: TextButton(
                        onPressed: () =>
                            setState(() => _drafts = widget.store.drafts()),
                        child: const Text('无法读取草稿 · 重试')));
              }
              final items = snapshot.data;
              if (items == null) return const Center(child: Text('正在读取…'));
              if (items.isEmpty) return const Center(child: Text('暂无草稿'));
              return ListView.separated(
                padding: const EdgeInsets.all(16),
                itemCount: items.length,
                separatorBuilder: (_, __) => const Divider(height: 1),
                itemBuilder: (context, index) {
                  final item = items[index];
                  return ListTile(
                    title: Text(item.template == WallpaperTemplate.badge
                        ? item.name
                        : item.title),
                    subtitle: Text(_templateName(item.template)),
                    trailing: const Icon(Icons.chevron_right),
                    onTap: () async {
                      await Navigator.of(context).push(workshopRoute((_) =>
                          _WallpaperEditorPage(
                              document: item, store: widget.store)));
                      if (mounted) {
                        setState(() => _drafts = widget.store.drafts());
                      }
                    },
                  );
                },
              );
            }),
      ));
}

class _BuiltinWallpapersPage extends StatefulWidget {
  const _BuiltinWallpapersPage({required this.store});
  final WallpaperStore store;

  @override
  State<_BuiltinWallpapersPage> createState() => _BuiltinWallpapersPageState();
}

class _BuiltinWallpapersPageState extends State<_BuiltinWallpapersPage> {
  late final _catalog = BuiltinWallpaper.load();
  String? _category;
  bool _opening = false;

  Future<void> _open(List<BuiltinWallpaper> items, int index) async {
    if (_opening) return;
    setState(() => _opening = true);
    try {
      final store = widget.store;
      final staged = <int, WallpaperArtwork>{
        index: await store.stageBuiltin(items[index]),
      };
      if (!mounted) return;
      Future<bool> stage(int next) async {
        staged[next] = await store.stageBuiltin(items[next]);
        return true;
      }

      await Navigator.of(context)
          .push(workshopRoute((_) => WorkshopPreviewPager(
                initialIndex: index,
                count: items.length,
                prepare: (next) =>
                    staged.containsKey(next) ? null : stage(next),
                builder: (current, controls, switching) =>
                    _WallpaperPreviewPage(
                  artwork: staged[current]!,
                  store: store,
                  controls: controls,
                  switching: switching,
                ),
              )));
    } catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text('无法打开壁纸：$error')));
      }
    } finally {
      if (mounted) setState(() => _opening = false);
    }
  }

  @override
  Widget build(BuildContext context) => WorkshopSurface(
          child: Scaffold(
        appBar: AppBar(title: const Text('内置墨水屏壁纸')),
        body: FutureBuilder<List<BuiltinWallpaper>>(
          future: _catalog,
          builder: (context, snapshot) {
            final items = snapshot.data;
            if (snapshot.hasError) return const Center(child: Text('无法读取内置壁纸'));
            if (items == null) {
              return const Center(child: Text('正在读取…'));
            }
            final filtered = items
                .where(
                    (item) => _category == null || item.category == _category)
                .toList();
            return Column(children: [
              Padding(
                  padding: const EdgeInsets.fromLTRB(16, 4, 16, 8),
                  child: Wrap(
                    spacing: 8,
                    children: [
                      for (final category in <String?>{
                        null,
                        ...items.map((item) => item.category)
                      })
                        ChoiceChip(
                            label: Text(category ?? '全部'),
                            selected: category == _category,
                            onSelected: (_) =>
                                setState(() => _category = category)),
                    ],
                  )),
              Expanded(
                  child: GridView.builder(
                padding: const EdgeInsets.all(16),
                gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
                    maxCrossAxisExtent: 240,
                    childAspectRatio: .64,
                    mainAxisSpacing: 12,
                    crossAxisSpacing: 12),
                itemCount: filtered.length,
                itemBuilder: (context, index) {
                  final item = filtered[index];
                  return Card(
                    margin: EdgeInsets.zero,
                    elevation: 0,
                    shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(6),
                        side: BorderSide(
                            color: Theme.of(context).colorScheme.outline)),
                    clipBehavior: Clip.antiAlias,
                    child: InkWell(
                      onTap: _opening ? null : () => _open(filtered, index),
                      child: Column(children: [
                        Flexible(
                            child: AspectRatio(
                                aspectRatio: 3 / 4,
                                child: Image.asset(item.asset,
                                    fit: BoxFit.contain,
                                    cacheWidth: 360,
                                    errorBuilder: (_, __, ___) => const Icon(
                                        Icons.broken_image_outlined)))),
                        Padding(
                            padding: const EdgeInsets.all(8),
                            child: Text(item.title,
                                maxLines: 1, overflow: TextOverflow.ellipsis)),
                      ]),
                    ),
                  );
                },
              )),
            ]);
          },
        ),
      ));
}

class _WallpaperEditorPage extends StatefulWidget {
  const _WallpaperEditorPage({required this.document, required this.store});
  final WallpaperDocument document;
  final WallpaperStore store;
  @override
  State<_WallpaperEditorPage> createState() => _WallpaperEditorPageState();
}

class _WallpaperEditorPageState extends State<_WallpaperEditorPage> {
  late WallpaperDocument _document = widget.document;
  bool _busy = false;

  Future<void> _run(Future<void> Function() action) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await action();
    } catch (error) {
      if (mounted) _message('操作失败：$error');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _message(String value) => ScaffoldMessenger.of(context)
      .showSnackBar(SnackBar(content: Text(value)));

  Future<void> _import(bool font) => _run(() async {
        final result = await FilePicker.platform.pickFiles(
          type: FileType.custom,
          allowedExtensions:
              font ? ['ttf', 'otf'] : ['png', 'jpg', 'jpeg', 'webp'],
        );
        final source = result?.files.single.path;
        if (source == null) return;
        final path = await widget.store.importAsset(source, font: font);
        // Validate before assigning a file to a persistent draft.
        try {
          if (font) await WallpaperRenderer.loadFont(path);
          if (!font) (await WallpaperRenderer.loadPhoto(path)).dispose();
        } catch (_) {
          await File(path).delete();
          rethrow;
        }
        if (!mounted) return;
        setState(() => _document = font
            ? _document.copyWith(fontPath: path)
            : _document.copyWith(
                imagePath: path,
                imageScale: 1,
                imageOffsetX: 0,
                imageOffsetY: 0));
      });

  Future<void> _preview() => _run(() async {
        if (_document.template == WallpaperTemplate.photo &&
            _document.imagePath == null) {
          throw const FormatException('请先导入图片');
        }
        await widget.store.saveDraft(_document);
        final png = await WallpaperRenderer.render(_document);
        final artwork = await widget.store.saveArtwork(_document, png);
        if (!mounted) return;
        await Navigator.of(context).push(workshopRoute((_) =>
            _WallpaperPreviewPage(artwork: artwork, store: widget.store)));
      });

  Widget _field(String label, String value, ValueChanged<String> update,
          {int lines = 1, int limit = 120}) =>
      Padding(
          padding: const EdgeInsets.only(bottom: 16),
          child: TextFormField(
            initialValue: value,
            decoration: InputDecoration(
                labelText: label, border: const OutlineInputBorder()),
            maxLines: lines,
            maxLength: limit,
            onChanged: (value) => setState(() => update(value)),
          ));

  Widget _slider(String label, double value, double min, double max,
          ValueChanged<double> update) =>
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text('$label：${value.toStringAsFixed(max <= 3 ? 1 : 0)}'),
          Slider(
              value: value,
              min: min,
              max: max,
              onChanged: (value) => setState(() => update(value))),
        ],
      );

  @override
  Widget build(BuildContext context) {
    final document = _document;
    return WorkshopSurface(
        child: Scaffold(
      appBar: AppBar(
          title: Text('制作${_templateName(document.template)}'),
          actions: [
            TextButton(
                onPressed: _busy
                    ? null
                    : () => _run(() async {
                          await widget.store.saveDraft(_document);
                          if (mounted) _message('草稿已保存在本机');
                        }),
                child: const Text('保存草稿')),
          ]),
      body: AbsorbPointer(
          absorbing: _busy,
          child: ListView(padding: const EdgeInsets.all(24), children: [
            if (document.template == WallpaperTemplate.badge) ...[
              _field('姓名', document.name,
                  (value) => _document = _document.copyWith(name: value),
                  limit: 60),
              _field('单位', document.company,
                  (value) => _document = _document.copyWith(company: value)),
              _field('职位', document.role,
                  (value) => _document = _document.copyWith(role: value)),
              _field('底部说明', document.footer,
                  (value) => _document = _document.copyWith(footer: value)),
            ] else ...[
              _field(
                  switch (document.template) {
                    WallpaperTemplate.calligraphy => '书法文字',
                    WallpaperTemplate.photo => '作品名称',
                    _ => '标题',
                  },
                  document.title,
                  (value) => _document = _document.copyWith(title: value),
                  lines: 3),
              if (document.template == WallpaperTemplate.poster)
                _field('副标题', document.subtitle,
                    (value) => _document = _document.copyWith(subtitle: value),
                    lines: 2),
            ],
            if (document.template == WallpaperTemplate.calligraphy) ...[
              SwitchListTile(
                  contentPadding: EdgeInsets.zero,
                  title: const Text('竖排，从右向左'),
                  value: document.vertical,
                  onChanged: (value) => setState(
                      () => _document = _document.copyWith(vertical: value))),
              _field('落款', document.signature,
                  (value) => _document = _document.copyWith(signature: value),
                  limit: 40),
              _field('印章文字（留空不显示）', document.seal,
                  (value) => _document = _document.copyWith(seal: value),
                  limit: 2),
              _slider('字间距', document.spacing, 0, 60,
                  (value) => _document = _document.copyWith(spacing: value)),
            ],
            if (document.template == WallpaperTemplate.calligraphy ||
                document.template == WallpaperTemplate.poster)
              _slider('字号', document.fontSize, 36, 260,
                  (value) => _document = _document.copyWith(fontSize: value)),
            if (document.template != WallpaperTemplate.calligraphy) ...[
              OutlinedButton.icon(
                  onPressed: () => _import(false),
                  icon: const Icon(Icons.add_photo_alternate_outlined),
                  label: Text(document.imagePath == null ? '导入照片或图片' : '更换图片')),
              if (document.imagePath != null) ...[
                TextButton(
                    onPressed: () => setState(
                        () => _document = _document.copyWith(clearImage: true)),
                    child: const Text('移除图片')),
                SizedBox(
                    height: 180,
                    child: Image.file(File(document.imagePath!),
                        fit: BoxFit.contain,
                        errorBuilder: (_, __, ___) =>
                            const Center(child: Text('图片已丢失，请重新导入')))),
                _slider(
                    '图片放大裁剪',
                    document.imageScale,
                    1,
                    3,
                    (value) =>
                        _document = _document.copyWith(imageScale: value)),
                _slider(
                    '水平位置',
                    document.imageOffsetX,
                    -1,
                    1,
                    (value) =>
                        _document = _document.copyWith(imageOffsetX: value)),
                _slider(
                    '垂直位置',
                    document.imageOffsetY,
                    -1,
                    1,
                    (value) =>
                        _document = _document.copyWith(imageOffsetY: value)),
              ],
            ],
            if (document.template != WallpaperTemplate.photo) ...[
              const Divider(height: 32),
              OutlinedButton.icon(
                  onPressed: () => _import(true),
                  icon: const Icon(Icons.font_download_outlined),
                  label: Text(document.fontPath == null
                      ? '导入本地字体（TTF / OTF）'
                      : '已使用本地字体 · 更换')),
              if (document.fontPath == null)
                Text(document.template == WallpaperTemplate.calligraphy
                    ? '内置字体：马善政毛笔楷书（OFL）'
                    : '内置字体：思源宋体'),
              if (document.fontPath != null)
                TextButton(
                    onPressed: () => setState(
                        () => _document = _document.copyWith(clearFont: true)),
                    child: const Text('恢复内置字体')),
            ],
            SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('横版画布'),
                subtitle: const Text('锁屏应用使用竖版；横版可导出图片'),
                value: document.landscape,
                onChanged: (value) => setState(
                    () => _document = _document.copyWith(landscape: value))),
            SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('边框'),
                value: document.border,
                onChanged: (value) => setState(
                    () => _document = _document.copyWith(border: value))),
            _slider('对比度', document.contrast, .5, 2,
                (value) => _document = _document.copyWith(contrast: value)),
            SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('黑白抖动'),
                subtitle: const Text('将灰度转为黑白网点，适合部分照片'),
                value: document.dither,
                onChanged: (value) => setState(
                    () => _document = _document.copyWith(dither: value))),
            const SizedBox(height: 16),
            FilledButton.icon(
                onPressed: _busy ? null : _preview,
                icon: const Icon(Icons.visibility_outlined),
                label: Text(_busy
                    ? '正在制作…'
                    : '生成预览 · ${document.width} × ${document.height}')),
            if (_busy)
              const Padding(padding: EdgeInsets.all(12), child: Text('正在处理…')),
          ])),
    ));
  }
}

class _WallpaperPreviewPage extends StatefulWidget {
  const _WallpaperPreviewPage({
    required this.artwork,
    required this.store,
    this.controls,
    this.switching = false,
  });
  final WallpaperArtwork artwork;
  final WallpaperStore store;
  final WorkshopPreviewControls? controls;
  final bool switching;
  @override
  State<_WallpaperPreviewPage> createState() => _WallpaperPreviewPageState();
}

class _WallpaperPreviewPageState extends State<_WallpaperPreviewPage> {
  late Future<bool> _standbySupported = _checkStandbySupport();
  bool _busy = false;
  bool _rotationAvailable = false;
  bool get _actionsDisabled => _busy || widget.switching;

  Future<bool> _checkStandbySupport() async {
    final result = await DevicePlatform.instance.getCapabilities();
    _rotationAvailable = result['standbyRotationSupported'] == true;
    return result['isAoc8r1'] == true;
  }

  void _editCopy({required bool portrait}) {
    final document = widget.artwork.document
        .copyWith(id: _newDocumentId(), landscape: portrait ? false : null);
    Navigator.of(context).push(workshopRoute(
        (_) => _WallpaperEditorPage(document: document, store: widget.store)));
  }

  Future<void> _action(Future<void> Function() action) async {
    setState(() => _busy = true);
    try {
      await action();
    } catch (error) {
      if (mounted) _message('操作失败：$error');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _message(String text) =>
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(text)));

  Future<void> _export() => _action(() async {
        final bytes = await File(widget.artwork.path).readAsBytes();
        final desktop =
            Platform.isMacOS || Platform.isWindows || Platform.isLinux;
        final path = await FilePicker.platform.saveFile(
          dialogTitle: '导出 PNG',
          fileName: p.basename(widget.artwork.path),
          type: FileType.custom,
          allowedExtensions: ['png'],
          bytes: desktop ? null : bytes,
        );
        if (path != null && desktop) {
          await File(path).writeAsBytes(bytes, flush: true);
        }
        if (path != null && mounted) _message('PNG 已导出');
      });

  Future<void> _share() => _action(() async {
        final box = context.findRenderObject() as RenderBox?;
        await SharePlus.instance.share(ShareParams(
          files: [XFile(widget.artwork.path)],
          title: 'Anx 壁纸',
          sharePositionOrigin:
              box == null ? null : box.localToGlobal(Offset.zero) & box.size,
        ));
      });

  Future<void> _apply() => _action(() async {
        final rotating = _rotationAvailable &&
            (await DevicePlatform.instance.getStandbyRotation()).enabled;
        if (!mounted) return;
        final confirm = await showDialog<bool>(
            context: context,
            builder: (context) => AlertDialog(
                  title: const Text('设为待机壁纸？'),
                  content: Text(rotating
                      ? '设为固定壁纸后将停止随机轮换。此操作需要 Root。'
                      : '此操作需要 Root，并会备份原来的待机图片。可在设备设置中恢复原图。'),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(context, false),
                        child: const Text('取消')),
                    TextButton(
                        onPressed: () => Navigator.pop(context, true),
                        child: const Text('应用'))
                  ],
                ));
        if (confirm != true || !mounted) return;
        await DevicePlatform.instance.applyStandbyWallpaper(widget.artwork.path,
            title: _rotationAvailable ? artworkTitle(widget.artwork) : null);
        if (mounted) _message('待机图片已写入，请在设备上关屏检查效果');
      });

  Future<void> _addToRotation() => _action(() async {
        final result = await addRotationWorks([widget.artwork]);
        if (mounted) {
          _message(result.invalid > 0
              ? '图片无法加入轮换'
              : result.added == 0
                  ? '图片已在轮换列表中'
                  : '已加入轮换列表');
        }
      });

  Widget _standbyAction() => FutureBuilder<bool>(
        future: _standbySupported,
        builder: (context, snapshot) {
          if (snapshot.connectionState != ConnectionState.done) {
            return const Text('正在检测待机壁纸支持…');
          }
          if (snapshot.hasError) {
            return Wrap(
              crossAxisAlignment: WrapCrossAlignment.center,
              alignment: WrapAlignment.center,
              spacing: 8,
              children: [
                const Text('无法检测待机壁纸支持'),
                TextButton(
                  onPressed: _actionsDisabled
                      ? null
                      : () => setState(() {
                            _standbySupported = _checkStandbySupport();
                          }),
                  child: const Text('重试'),
                ),
              ],
            );
          }
          if (snapshot.data != true) {
            return const Text('此设备不支持从工坊设置待机壁纸', textAlign: TextAlign.center);
          }
          final landscape = widget.artwork.document.landscape;
          return Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                FilledButton.icon(
                  onPressed: _actionsDisabled
                      ? null
                      : (landscape ? () => _editCopy(portrait: true) : _apply),
                  icon: const Icon(Icons.wallpaper_outlined),
                  label: Text(landscape ? '制作竖版待机壁纸' : '设为待机壁纸'),
                ),
                if (_rotationAvailable && !landscape)
                  OutlinedButton.icon(
                      onPressed: _actionsDisabled ? null : _addToRotation,
                      icon: const Icon(Icons.playlist_add),
                      label: const Text('加入轮换')),
              ]);
        },
      );

  @override
  Widget build(BuildContext context) => WorkshopSurface(
          child: Scaffold(
        appBar: AppBar(
          title: Text(
              widget.controls == null ? '壁纸预览' : artworkTitle(widget.artwork),
              maxLines: 1,
              overflow: TextOverflow.ellipsis),
          bottom: widget.controls?.call(!_busy),
        ),
        body: SafeArea(
            child: InteractiveViewer(
                child: Image.file(File(widget.artwork.path),
                    fit: BoxFit.contain,
                    errorBuilder: (_, __, ___) =>
                        const Center(child: Text('作品文件已丢失，请从草稿重新生成'))))),
        bottomNavigationBar: SafeArea(
            top: false,
            minimum: const EdgeInsets.all(16),
            child: Column(mainAxisSize: MainAxisSize.min, children: [
              _standbyAction(),
              const SizedBox(height: 8),
              if (widget.artwork.document.landscape)
                Text(
                  widget.artwork.document.template == WallpaperTemplate.poster
                      ? '横版开机海报仅供导出和分享，不会更换开机画面。'
                      : '横版作品不能直接设为待机壁纸。',
                  textAlign: TextAlign.center,
                ),
              Wrap(
                  spacing: 12,
                  runSpacing: 8,
                  alignment: WrapAlignment.center,
                  children: [
                    OutlinedButton.icon(
                        onPressed: _actionsDisabled ? null : _export,
                        icon: const Icon(Icons.download_outlined),
                        label: const Text('导出 PNG')),
                    OutlinedButton.icon(
                        onPressed: _actionsDisabled ? null : _share,
                        icon: const Icon(Icons.share_outlined),
                        label: const Text('分享图片')),
                    if (widget.artwork.document.template ==
                            WallpaperTemplate.photo &&
                        !widget.artwork.document.landscape)
                      OutlinedButton.icon(
                          onPressed: _actionsDisabled
                              ? null
                              : () => _editCopy(portrait: false),
                          icon: const Icon(Icons.tune_outlined),
                          label: const Text('调整图片')),
                  ]),
              if (_busy)
                const Padding(
                    padding: EdgeInsets.only(top: 8), child: Text('正在处理…')),
            ])),
      ));
}
