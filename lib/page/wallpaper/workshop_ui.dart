import 'dart:io';

import 'package:flutter/material.dart';

Route<void> workshopRoute(WidgetBuilder builder) => PageRouteBuilder<void>(
      transitionDuration: Duration.zero,
      reverseTransitionDuration: Duration.zero,
      pageBuilder: (_, __, ___) =>
          WorkshopSurface(child: Builder(builder: builder)),
    );

typedef WorkshopPreviewControls = PreferredSizeWidget Function(bool enabled);

class WorkshopPreviewPager extends StatefulWidget {
  const WorkshopPreviewPager({
    super.key,
    required this.initialIndex,
    required this.count,
    required this.builder,
    this.prepare,
  });

  final int initialIndex;
  final int count;
  final Widget Function(int, WorkshopPreviewControls?, bool switching) builder;
  final Future<bool>? Function(int)? prepare;

  @override
  State<WorkshopPreviewPager> createState() => _WorkshopPreviewPagerState();
}

class _WorkshopPreviewPagerState extends State<WorkshopPreviewPager> {
  late int _index = widget.initialIndex;
  bool _loading = false;

  Future<void> _move(int offset) async {
    final next = _index + offset;
    if (_loading || next < 0 || next >= widget.count) return;
    try {
      final pending = widget.prepare?.call(next);
      if (pending != null) {
        setState(() => _loading = true);
        if (!await pending) throw StateError('Preview unavailable');
      }
      if (mounted) setState(() => _index = next);
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context)
          ..hideCurrentSnackBar()
          ..showSnackBar(const SnackBar(content: Text('无法打开这张壁纸，请重试')));
      }
    } finally {
      if (mounted && _loading) setState(() => _loading = false);
    }
  }

  PreferredSizeWidget _controls(bool enabled) {
    final canMove = enabled && !_loading;
    return PreferredSize(
      preferredSize: const Size.fromHeight(48),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 12),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            TextButton.icon(
              onPressed: canMove && _index > 0 ? () => _move(-1) : null,
              icon: const Icon(Icons.chevron_left),
              label: const Text('上一张'),
            ),
            Flexible(
              child: Text(
                _loading ? '加载中…' : '${_index + 1} / ${widget.count}',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            TextButton.icon(
              onPressed:
                  canMove && _index + 1 < widget.count ? () => _move(1) : null,
              iconAlignment: IconAlignment.end,
              icon: const Icon(Icons.chevron_right),
              label: const Text('下一张'),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) => KeyedSubtree(
        key: ValueKey(_index),
        child: widget.builder(
            _index, widget.count > 1 ? _controls : null, _loading),
      );
}

class WorkshopSurface extends StatelessWidget {
  const WorkshopSurface({super.key, required this.child});
  final Widget child;

  @override
  Widget build(BuildContext context) {
    const colors = ColorScheme.light(
      primary: Colors.black,
      onPrimary: Colors.white,
      secondary: Colors.black,
      onSecondary: Colors.white,
      secondaryContainer: Colors.black,
      onSecondaryContainer: Colors.white,
      surface: Colors.white,
      onSurface: Colors.black,
      onSurfaceVariant: Colors.black,
      outline: Colors.black,
      error: Colors.black,
    );
    const buttonShape = RoundedRectangleBorder(
        borderRadius: BorderRadius.all(Radius.circular(8)));
    final theme = ThemeData(
      colorScheme: colors,
      scaffoldBackgroundColor: Colors.white,
      dividerColor: Colors.black26,
      splashFactory: NoSplash.splashFactory,
      visualDensity: VisualDensity.standard,
      appBarTheme: const AppBarTheme(
        backgroundColor: Colors.white,
        foregroundColor: Colors.black,
        scrolledUnderElevation: 0,
        surfaceTintColor: Colors.transparent,
        centerTitle: true,
      ),
      chipTheme: const ChipThemeData(
        backgroundColor: Colors.white,
        selectedColor: Colors.black,
        secondarySelectedColor: Colors.black,
        labelStyle: TextStyle(color: Colors.black),
        secondaryLabelStyle: TextStyle(color: Colors.white),
        side: BorderSide(color: Colors.black),
        checkmarkColor: Colors.white,
        showCheckmark: true,
        shape: buttonShape,
        elevation: 0,
        pressElevation: 0,
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
            minimumSize: const Size(48, 48), shape: buttonShape),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          minimumSize: const Size(48, 48),
          shape: buttonShape,
          side: const BorderSide(color: Colors.black),
        ),
      ),
      textButtonTheme: TextButtonThemeData(
        style: TextButton.styleFrom(minimumSize: const Size(48, 48)),
      ),
    );
    return Theme(
      data: theme,
      child: MediaQuery(
        data: MediaQuery.of(context).copyWith(disableAnimations: true),
        child: child,
      ),
    );
  }
}

class WorkshopSection extends StatelessWidget {
  const WorkshopSection({super.key, required this.title, required this.rows});
  final String title;
  final List<Widget> rows;

  @override
  Widget build(BuildContext context) => Padding(
        padding: const EdgeInsets.only(bottom: 24),
        child:
            Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 8),
            child: Text(title,
                style:
                    const TextStyle(fontSize: 14, fontWeight: FontWeight.w700)),
          ),
          const Divider(height: 1),
          Column(children: [
            for (var i = 0; i < rows.length; i++) ...[
              if (i > 0) const Divider(height: 1, indent: 12, endIndent: 12),
              rows[i],
            ],
          ]),
        ]),
      );
}

class WorkshopThumbnail extends StatelessWidget {
  const WorkshopThumbnail(this.path, {super.key});
  final String? path;

  @override
  Widget build(BuildContext context) => AspectRatio(
        aspectRatio: 3 / 4,
        child: DecoratedBox(
          decoration: BoxDecoration(border: Border.all(color: Colors.black)),
          child: Padding(
            padding: const EdgeInsets.all(1),
            child: path == null
                ? const Center(child: Icon(Icons.wallpaper_outlined))
                : Image.file(File(path!),
                    cacheWidth: 360,
                    fit: BoxFit.contain,
                    errorBuilder: (_, __, ___) =>
                        const Center(child: Icon(Icons.broken_image_outlined))),
          ),
        ),
      );
}
