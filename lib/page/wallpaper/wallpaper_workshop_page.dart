import 'dart:io';

import 'package:anx_reader/models/wallpaper_document.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_renderer.dart';
import 'package:anx_reader/service/wallpaper/wallpaper_store.dart';
import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:path/path.dart' as p;
import 'package:share_plus/share_plus.dart';

String _templateName(WallpaperTemplate template) => switch (template) {
      WallpaperTemplate.badge => '工牌',
      WallpaperTemplate.calligraphy => '毛笔书法',
      WallpaperTemplate.poster => '开机海报',
    };

class WallpaperWorkshopPage extends StatefulWidget {
  const WallpaperWorkshopPage({super.key, this.store});
  final WallpaperStore? store;
  @override
  State<WallpaperWorkshopPage> createState() => _WallpaperWorkshopPageState();
}

class _WallpaperWorkshopPageState extends State<WallpaperWorkshopPage> {
  WallpaperStore? _store;
  List<WallpaperDocument> _drafts = [];
  List<WallpaperArtwork> _gallery = [];
  String? _error;

  @override
  void initState() {
    super.initState();
    _load();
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
    } catch (error) {
      if (mounted) setState(() => _error = '无法读取本机作品：$error');
    }
  }

  Future<void> _edit(WallpaperDocument document) async {
    await Navigator.of(context).push(MaterialPageRoute<void>(
        builder: (_) =>
            _WallpaperEditorPage(document: document, store: _store!)));
    await _load();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(title: const Text('壁纸工坊'), actions: [
          IconButton(
              tooltip: '字体许可',
              icon: const Icon(Icons.info_outline),
              onPressed: () async {
                final license = await rootBundle
                    .loadString('assets/fonts/MaShanZheng-OFL.txt');
                if (!context.mounted) return;
                showDialog<void>(
                    context: context,
                    builder: (context) => AlertDialog(
                          title: const Text('马善政字体 · SIL OFL 1.1'),
                          content: SingleChildScrollView(
                              child: SelectableText(license)),
                          actions: [
                            TextButton(
                                onPressed: () => Navigator.pop(context),
                                child: const Text('关闭'))
                          ],
                        ));
              }),
        ]),
        body: _error != null
            ? Center(
                child: Column(mainAxisSize: MainAxisSize.min, children: [
                Text(_error!),
                TextButton(onPressed: _load, child: const Text('重试')),
              ]))
            : _store == null
                ? const Center(child: CircularProgressIndicator())
                : ListView(padding: const EdgeInsets.all(24), children: [
                    const Text('制作一张属于自己的屏保',
                        style: TextStyle(
                            fontSize: 26, fontWeight: FontWeight.bold)),
                    const SizedBox(height: 8),
                    const Text('文字、照片和字体都保存在本机，断网也可以制作。'),
                    const SizedBox(height: 24),
                    ...WallpaperTemplate.values.map((template) => Card(
                          elevation: 0,
                          shape: RoundedRectangleBorder(
                              side: const BorderSide(),
                              borderRadius: BorderRadius.circular(8)),
                          child: ListTile(
                            contentPadding: const EdgeInsets.symmetric(
                                horizontal: 20, vertical: 12),
                            leading: Icon(switch (template) {
                              WallpaperTemplate.badge => Icons.badge_outlined,
                              WallpaperTemplate.calligraphy =>
                                Icons.brush_outlined,
                              WallpaperTemplate.poster => Icons.image_outlined,
                            }),
                            title: Text(_templateName(template)),
                            subtitle: Text(switch (template) {
                              WallpaperTemplate.badge => '姓名、照片与单位，作为桌上的电子工牌',
                              WallpaperTemplate.calligraphy => '横书或竖排，配上落款与印章',
                              WallpaperTemplate.poster => '标题、图片与留白，导出开机画面素材',
                            }),
                            trailing: const Icon(Icons.chevron_right),
                            onTap: () => _edit(WallpaperDocument(
                              id: DateTime.now()
                                  .microsecondsSinceEpoch
                                  .toString(),
                              template: template,
                              title: template == WallpaperTemplate.calligraphy
                                  ? '宁静致远'
                                  : '读书，遇见更大的世界',
                              name: '你的名字',
                              company: '你的单位',
                              role: '职位',
                            )),
                          ),
                        )),
                    const SizedBox(height: 24),
                    const Text('本机草稿',
                        style: TextStyle(
                            fontSize: 20, fontWeight: FontWeight.bold)),
                    if (_drafts.isEmpty)
                      const Padding(
                          padding: EdgeInsets.symmetric(vertical: 16),
                          child: Text('保存的草稿会显示在这里。')),
                    ..._drafts.map((document) => ListTile(
                          title: Text(
                              document.template == WallpaperTemplate.badge
                                  ? document.name
                                  : document.title,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis),
                          subtitle: Text(_templateName(document.template)),
                          trailing: const Icon(Icons.edit_outlined),
                          onTap: () => _edit(document),
                        )),
                    const Divider(height: 40),
                    const Text('已生成作品',
                        style: TextStyle(
                            fontSize: 20, fontWeight: FontWeight.bold)),
                    if (_gallery.isEmpty)
                      const Padding(
                          padding: EdgeInsets.symmetric(vertical: 16),
                          child: Text('生成预览后，作品会保存在这里。')),
                    ..._gallery.map((artwork) => ListTile(
                          leading: Image.file(File(artwork.path),
                              width: 48,
                              height: 64,
                              fit: BoxFit.contain,
                              errorBuilder: (_, __, ___) =>
                                  const Icon(Icons.broken_image_outlined)),
                          title: Text(
                              artwork.document.template ==
                                      WallpaperTemplate.badge
                                  ? artwork.document.name
                                  : artwork.document.title,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis),
                          subtitle: Text(
                              '${artwork.document.width} × ${artwork.document.height} · ${artwork.createdAt.toLocal().toString().substring(0, 16)}'),
                          onTap: () => Navigator.of(context).push(
                              MaterialPageRoute<void>(
                                  builder: (_) =>
                                      _WallpaperPreviewPage(artwork: artwork))),
                        )),
                  ]),
      );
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
        await widget.store.saveDraft(_document);
        final png = await WallpaperRenderer.render(_document);
        final artwork = await widget.store.saveArtwork(_document, png);
        if (!mounted) return;
        await Navigator.of(context).push(MaterialPageRoute<void>(
            builder: (_) => _WallpaperPreviewPage(artwork: artwork)));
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
    return Scaffold(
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
                  document.template == WallpaperTemplate.calligraphy
                      ? '书法文字'
                      : '标题',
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
            if (document.template != WallpaperTemplate.badge)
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
              const Padding(
                  padding: EdgeInsets.all(12),
                  child: LinearProgressIndicator()),
          ])),
    );
  }
}

class _WallpaperPreviewPage extends StatefulWidget {
  const _WallpaperPreviewPage({required this.artwork});
  final WallpaperArtwork artwork;
  @override
  State<_WallpaperPreviewPage> createState() => _WallpaperPreviewPageState();
}

class _WallpaperPreviewPageState extends State<_WallpaperPreviewPage> {
  bool _aoc = false, _busy = false;
  @override
  void initState() {
    super.initState();
    _capabilities();
  }

  Future<void> _capabilities() async {
    try {
      final result = await DevicePlatform.instance.getCapabilities();
      if (mounted) setState(() => _aoc = result['isAoc8r1'] == true);
    } catch (_) {/* Export remains available without an Android bridge. */}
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

  Future<void> _apply() async {
    final confirm = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
              title: const Text('设为待机锁屏图？'),
              content: const Text(
                  '将通过 root 修改本机待机图片，并备份原图。充电、低电量版本保留状态提示。此固件接口尚待实机验证，可在设备设置中恢复原图。'),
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
    await _action(() async {
      await DevicePlatform.instance.applyStandbyWallpaper(widget.artwork.path);
      if (mounted) _message('待机图片已写入，请在设备上关屏检查效果');
    });
  }

  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(title: const Text('壁纸预览')),
        body: Column(children: [
          Expanded(
              child: InteractiveViewer(
                  child: Image.file(File(widget.artwork.path),
                      fit: BoxFit.contain,
                      errorBuilder: (_, __, ___) =>
                          const Center(child: Text('作品文件已丢失，请从草稿重新生成'))))),
          Padding(
              padding: const EdgeInsets.all(16),
              child: Column(children: [
                const Text('真正的开机品牌图需要转换为固件格式；当前可制作并导出 PNG，暂不在应用内写入开机分区。'),
                const SizedBox(height: 12),
                Wrap(
                    spacing: 12,
                    runSpacing: 8,
                    alignment: WrapAlignment.center,
                    children: [
                      OutlinedButton.icon(
                          onPressed: _busy ? null : _export,
                          icon: const Icon(Icons.download_outlined),
                          label: const Text('导出 PNG')),
                      OutlinedButton.icon(
                          onPressed: _busy ? null : _share,
                          icon: const Icon(Icons.share_outlined),
                          label: const Text('分享图片')),
                      if (_aoc && !widget.artwork.document.landscape)
                        FilledButton(
                            onPressed: _busy ? null : _apply,
                            child: const Text('设为待机锁屏')),
                    ]),
                if (_busy)
                  const Padding(
                      padding: EdgeInsets.only(top: 12),
                      child: LinearProgressIndicator()),
              ])),
        ]),
      );
}
