import 'dart:async';

import 'package:anx_reader/page/device_desktop/desktop_strings.dart';
import 'package:anx_reader/page/device_desktop/device_apps_page.dart';
import 'package:anx_reader/page/device_desktop/device_desktop_settings_page.dart';
import 'package:anx_reader/page/home_page/bookshelf_page.dart';
import 'package:anx_reader/service/device_desktop/device_platform.dart';
import 'package:flutter/material.dart';

class DeviceDesktopShell extends StatefulWidget {
  const DeviceDesktopShell(
      {super.key,
      this.homeGeneration = 0,
      this.bookshelf,
      this.apps,
      this.settings,
      this.platform});

  final int homeGeneration;
  final Widget? bookshelf;
  final Widget? apps;
  final Widget? settings;
  final DevicePlatform? platform;

  @override
  State<DeviceDesktopShell> createState() => _DeviceDesktopShellState();
}

class _DeviceDesktopShellState extends State<DeviceDesktopShell>
    with WidgetsBindingObserver {
  int _index = 0;
  final Set<int> _visited = {0};
  DateTime _now = DateTime.now();
  Map<String, dynamic> _status = const {};
  Timer? _timer;
  bool _loadingStatus = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _startTimer();
    _refreshStatus();
  }

  @override
  void didUpdateWidget(DeviceDesktopShell oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.homeGeneration != widget.homeGeneration) {
      _index = 0;
      _refreshStatus();
    }
  }

  void _startTimer() {
    _timer?.cancel();
    _timer = Timer.periodic(const Duration(minutes: 1), (_) {
      if (ModalRoute.of(context)?.isCurrent ?? true) _refreshStatus();
    });
  }

  Future<void> _refreshStatus() async {
    if (_loadingStatus) return;
    _loadingStatus = true;
    try {
      final status =
          await (widget.platform ?? DevicePlatform.instance).getDeviceStatus();
      if (mounted) {
        setState(() {
          _status = status;
          _now = DateTime.now();
        });
      }
    } catch (_) {
      if (mounted) setState(() => _now = DateTime.now());
    } finally {
      _loadingStatus = false;
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _startTimer();
      _refreshStatus();
    } else {
      _timer?.cancel();
    }
  }

  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final labels = [
      desktopText(context, '书架', 'Bookshelf'),
      desktopText(context, '应用', 'Apps'),
      desktopText(context, '设置', 'Settings')
    ];
    final theme = ThemeData(
      useMaterial3: true,
      brightness: Brightness.light,
      colorScheme: const ColorScheme.light(
          primary: Colors.black,
          onPrimary: Colors.white,
          primaryContainer: Colors.white,
          onPrimaryContainer: Colors.black,
          secondary: Colors.black,
          onSecondary: Colors.white,
          secondaryContainer: Colors.white,
          onSecondaryContainer: Colors.black,
          surface: Colors.white,
          onSurface: Colors.black,
          onSurfaceVariant: Colors.black,
          outline: Colors.black,
          surfaceTint: Colors.transparent),
      scaffoldBackgroundColor: Colors.white,
      splashFactory: NoSplash.splashFactory,
      dividerColor: Colors.black54,
      appBarTheme: const AppBarTheme(
          backgroundColor: Colors.white,
          foregroundColor: Colors.black,
          elevation: 0,
          scrolledUnderElevation: 0),
      cardTheme: const CardThemeData(color: Colors.white, elevation: 0),
      pageTransitionsTheme: const PageTransitionsTheme(
          builders: {TargetPlatform.android: _NoDesktopTransition()}),
    );
    final battery = _status['batteryPercent'];
    final time =
        '${_now.hour.toString().padLeft(2, '0')}:${_now.minute.toString().padLeft(2, '0')}';
    return MediaQuery(
      data: MediaQuery.of(context)
          .copyWith(disableAnimations: true, accessibleNavigation: true),
      child: Theme(
        data: theme,
        child: PopScope<void>(
          canPop: false,
          onPopInvokedWithResult: (didPop, _) {
            if (!didPop && _index != 0) setState(() => _index = 0);
          },
          child: Scaffold(
            body: SafeArea(
                child: Column(children: [
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 20, vertical: 12),
                decoration: const BoxDecoration(
                    border: Border(bottom: BorderSide(color: Colors.black54))),
                child: LayoutBuilder(builder: (context, constraints) {
                  final title = Text('ANX  /  ${labels[_index]}',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(
                          fontWeight: FontWeight.bold, letterSpacing: 1));
                  final status = Wrap(
                    spacing: 12,
                    crossAxisAlignment: WrapCrossAlignment.center,
                    children: [
                      Text('${_now.month}/${_now.day}  $time'),
                      if (_status.containsKey('wifiConnected'))
                        Icon(
                            _status['wifiConnected'] == true
                                ? Icons.wifi
                                : Icons.wifi_off,
                            size: 20),
                      if (battery is int)
                        Row(mainAxisSize: MainAxisSize.min, children: [
                          const Icon(Icons.battery_std, size: 20),
                          Text('$battery%'),
                        ]),
                    ],
                  );
                  if (constraints.maxWidth < 400) {
                    return Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [title, const SizedBox(height: 8), status]);
                  }
                  return Row(children: [Expanded(child: title), status]);
                }),
              ),
              Expanded(
                  child: IndexedStack(index: _index, children: [
                widget.bookshelf ?? const BookshelfPage(desktopLayout: true),
                if (_visited.contains(1))
                  widget.apps ?? DeviceAppsPage(platform: widget.platform)
                else
                  const SizedBox.shrink(),
                if (_visited.contains(2))
                  widget.settings ?? const DeviceDesktopSettingsPage()
                else
                  const SizedBox.shrink(),
              ])),
            ])),
            bottomNavigationBar: DecoratedBox(
              decoration: const BoxDecoration(
                  border: Border(top: BorderSide(color: Colors.black))),
              child: BottomNavigationBar(
                currentIndex: _index,
                backgroundColor: Colors.white,
                selectedItemColor: Colors.black,
                unselectedItemColor: Colors.black54,
                selectedFontSize: 16,
                unselectedFontSize: 16,
                elevation: 0,
                onTap: (value) => setState(() {
                  _visited.add(value);
                  _index = value;
                }),
                items: [
                  BottomNavigationBarItem(
                      icon: const Icon(Icons.menu_book_outlined),
                      activeIcon: const Icon(Icons.menu_book),
                      label: labels[0]),
                  BottomNavigationBarItem(
                      icon: const Icon(Icons.apps_outlined),
                      activeIcon: const Icon(Icons.apps),
                      label: labels[1]),
                  BottomNavigationBarItem(
                      icon: const Icon(Icons.settings_outlined),
                      activeIcon: const Icon(Icons.settings),
                      label: labels[2]),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _NoDesktopTransition extends PageTransitionsBuilder {
  const _NoDesktopTransition();

  @override
  Widget buildTransitions<T>(
          PageRoute<T> route,
          BuildContext context,
          Animation<double> animation,
          Animation<double> secondaryAnimation,
          Widget child) =>
      child;
}
