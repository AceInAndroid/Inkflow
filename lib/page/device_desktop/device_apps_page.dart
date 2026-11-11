import 'package:anx_reader/page/device_desktop/desktop_strings.dart';
import 'package:anx_reader/page/wallpaper/wallpaper_workshop_page.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter/material.dart';

class DeviceAppsPage extends StatefulWidget {
  const DeviceAppsPage({super.key, this.platform});
  final DevicePlatform? platform;

  @override
  State<DeviceAppsPage> createState() => _DeviceAppsPageState();
}

class _DeviceAppsPageState extends State<DeviceAppsPage>
    with WidgetsBindingObserver {
  late final platform = widget.platform ?? DevicePlatform.instance;
  late Future<List<DeviceApp>> _apps;
  String _query = '';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _apps = platform.listApps();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _reload();
  }

  void _reload() {
    setState(() {
      _apps = platform.listApps();
    });
  }

  Future<void> _run(Future<void> Function() action) async {
    try {
      await action();
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content:
            Text(desktopText(context, '无法打开：$error', 'Unable to open: $error')),
      ));
      _reload();
    }
  }

  @override
  Widget build(BuildContext context) {
    final workshop = desktopText(context, '壁纸工坊', 'Wallpaper workshop');
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.all(16),
          child: TextField(
            onChanged: (value) =>
                setState(() => _query = value.trim().toLowerCase()),
            decoration: InputDecoration(
              prefixIcon: const Icon(Icons.search),
              labelText: desktopText(context, '搜索应用', 'Search apps'),
              border: const OutlineInputBorder(),
              suffixIcon: IconButton(
                tooltip: desktopText(context, '刷新应用列表', 'Refresh apps'),
                onPressed: _reload,
                icon: const Icon(Icons.refresh),
              ),
            ),
          ),
        ),
        Expanded(
          child: FutureBuilder<List<DeviceApp>>(
            future: _apps,
            builder: (context, snapshot) {
              if (snapshot.hasError) {
                return Center(
                    child: TextButton.icon(
                  onPressed: _reload,
                  icon: const Icon(Icons.refresh),
                  label: Text(desktopText(
                      context, '加载失败，点击重试', 'Unable to load. Retry')),
                ));
              }
              if (!snapshot.hasData) {
                return Center(
                    child:
                        Text(desktopText(context, '正在读取应用…', 'Loading apps…')));
              }
              final apps = snapshot.data!
                  .where((app) =>
                      app.label.toLowerCase().contains(_query) ||
                      app.packageName.toLowerCase().contains(_query))
                  .toList();
              final showWorkshop =
                  _query.isEmpty || workshop.toLowerCase().contains(_query);
              if (apps.isEmpty && !showWorkshop) {
                return Center(
                    child: Text(
                        desktopText(context, '没有匹配的应用', 'No matching apps')));
              }
              return LayoutBuilder(builder: (context, constraints) {
                final desiredColumns =
                    MediaQuery.orientationOf(context) == Orientation.portrait
                        ? 4
                        : 6;
                final columns = desiredColumns.clamp(
                    1, (constraints.maxWidth / 80).floor().clamp(1, 6));
                return GridView.builder(
                  padding: const EdgeInsets.fromLTRB(16, 4, 16, 24),
                  gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                    crossAxisCount: columns,
                    mainAxisExtent: 128,
                    crossAxisSpacing: 8,
                    mainAxisSpacing: 16,
                  ),
                  itemCount: apps.length + (showWorkshop ? 1 : 0),
                  itemBuilder: (context, index) {
                    if (showWorkshop && index == 0) {
                      return _AppTile(
                        label: workshop,
                        icon: const Icon(Icons.draw_outlined, size: 44),
                        onTap: () =>
                            Navigator.of(context).push(MaterialPageRoute<void>(
                          builder: (_) => const WallpaperWorkshopPage(),
                        )),
                      );
                    }
                    final app = apps[index - (showWorkshop ? 1 : 0)];
                    return _AppTile(
                      label: app.label,
                      icon: app.icon == null
                          ? const Icon(Icons.apps, size: 44)
                          : Image.memory(app.icon!,
                              width: 48,
                              height: 48,
                              errorBuilder: (_, __, ___) =>
                                  const Icon(Icons.apps, size: 44)),
                      onTap: () => _run(() =>
                          platform.launchApp(app.packageName, app.className)),
                      onLongPress: () =>
                          _run(() => platform.openAppDetails(app.packageName)),
                    );
                  },
                );
              });
            },
          ),
        ),
      ],
    );
  }
}

class _AppTile extends StatelessWidget {
  const _AppTile(
      {required this.label,
      required this.icon,
      required this.onTap,
      this.onLongPress});
  final String label;
  final Widget icon;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;

  @override
  Widget build(BuildContext context) => Semantics(
        button: true,
        label: label,
        child: InkWell(
          borderRadius: BorderRadius.circular(8),
          onTap: onTap,
          onLongPress: onLongPress,
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: Column(children: [
              SizedBox(height: 56, child: Center(child: icon)),
              const SizedBox(height: 8),
              Text(label,
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  textAlign: TextAlign.center),
            ]),
          ),
        ),
      );
}
