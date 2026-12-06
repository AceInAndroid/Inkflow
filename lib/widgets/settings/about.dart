import 'dart:async';

import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/main.dart';
import 'package:anx_reader/page/settings_page/developer/developer_options_page.dart';
import 'package:anx_reader/utils/env_var.dart';
import 'package:anx_reader/utils/toast/common.dart';
import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:anx_reader/widgets/settings/link_icon.dart';
import 'package:anx_reader/utils/check_update.dart';
import 'package:anx_reader/widgets/settings/settings_section.dart';
import 'package:anx_reader/widgets/settings/settings_tile.dart';
import 'package:anx_reader/widgets/settings/settings_title.dart';
import 'package:anx_reader/widgets/settings/show_donate_dialog.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:iconsx_plus/iconsx_plus.dart';
import 'package:pubspec_parse/pubspec_parse.dart';
import 'package:url_launcher/url_launcher.dart';

class About extends StatefulWidget {
  const About({
    super.key,
    this.leadingColor = false,
  });
  final bool leadingColor;

  @override
  State<About> createState() => _AboutState();
}

class _AboutState extends State<About> {
  String version = '';

  @override
  void initState() {
    super.initState();
    initData();
  }

  Future<void> initData() async {}

  @override
  Widget build(BuildContext context) {
    return ListTile(
      title: Text(L10n.of(context).appAbout),
      leading: Icon(Icons.info_outline,
          color: widget.leadingColor
              ? Theme.of(context).colorScheme.primary
              : null),
      onTap: () => openAboutDialog(),
    );
  }
}

const int _developerUnlockTapThreshold = 7;
int _developerUnlockTapCount = 0;
Timer? _developerUnlockResetTimer;

void _handleDeveloperUnlockTap(BuildContext context) {
  _developerUnlockTapCount++;
  _developerUnlockResetTimer?.cancel();
  _developerUnlockResetTimer =
      Timer(const Duration(seconds: 2), () => _developerUnlockTapCount = 0);

  final alreadyEnabled = Prefs().developerOptionsEnabled;
  if (_developerUnlockTapCount < _developerUnlockTapThreshold) {
    return;
  }

  _developerUnlockTapCount = 0;
  if (!alreadyEnabled) {
    Prefs().developerOptionsEnabled = true;
    AnxToast.show(L10n.of(context).developerOptionsUnlocked);
  }

  final navigator = Navigator.of(context, rootNavigator: true);
  if (ModalRoute.of(context) is DialogRoute && navigator.canPop()) {
    navigator.pop();
  }
  Future.microtask(_openDeveloperOptionsPage);
}

/// Apple Inset Grouped About detail page (replaces the cramped AlertDialog in
/// the unified Settings architecture while keeping 7-tap developer unlock).
class AboutSettingsPage extends StatefulWidget {
  const AboutSettingsPage({super.key});

  @override
  State<AboutSettingsPage> createState() => _AboutSettingsPageState();
}

class _AboutSettingsPageState extends State<AboutSettingsPage> {
  String _version = '';

  @override
  void initState() {
    super.initState();
    _loadVersion();
  }

  Future<void> _loadVersion() async {
    try {
      final pubspecContent = await rootBundle.loadString('pubspec.yaml');
      final pubspec = Pubspec.parse(pubspecContent);
      if (mounted) {
        setState(() => _version = pubspec.version.toString());
      }
    } catch (_) {}
  }

  @override
  Widget build(BuildContext context) {
    final l10n = L10n.of(context);
    final theme = Theme.of(context);
    final isEInk = isSettingsEInkMode(context);
    final versionDisplay = _version.isEmpty
        ? '…'
        : '$_version${kDebugMode ? ' (debug)' : ''}';

    return AnimatedBuilder(
      animation: Prefs(),
      builder: (context, _) {
        return settingsSections(
          sections: [
            CustomSettingsSection(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(16, 20, 16, 8),
                child: Column(
                  children: [
                    Container(
                      width: 68,
                      height: 68,
                      decoration: BoxDecoration(
                        color: isEInk
                            ? Colors.white
                            : theme.colorScheme.primary,
                        borderRadius: BorderRadius.circular(isEInk ? 0 : 16),
                        border: isEInk
                            ? Border.all(color: Colors.black, width: 1.5)
                            : null,
                      ),
                      alignment: Alignment.center,
                      child: Text(
                        'Anx',
                        style: TextStyle(
                          fontSize: 24,
                          fontWeight: FontWeight.w800,
                          color: isEInk ? Colors.black : Colors.white,
                          letterSpacing: -0.5,
                        ),
                      ),
                    ),
                    const SizedBox(height: 12),
                    Text(
                      'Anx Reader',
                      style: theme.textTheme.titleLarge?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      versionDisplay,
                      style: TextStyle(
                        fontSize: 13.5,
                        color: appleSecondaryLabelColor(context),
                      ),
                    ),
                  ],
                ),
              ),
            ),
            SettingsSection(
              title: Text(l10n.settingsAboutSupport),
              tiles: [
                SettingsTile(
                  key: const ValueKey('about-version-tile'),
                  leading: const Icon(Icons.tag_outlined),
                  title: Text(l10n.appVersion),
                  value: Text(versionDisplay),
                  onPressed: (ctx) {
                    if (_version.isNotEmpty) {
                      Clipboard.setData(ClipboardData(text: _version));
                      AnxToast.show(l10n.notesPageCopied);
                    }
                    _handleDeveloperUnlockTap(ctx);
                  },
                ),
                if (EnvVar.enableCheckUpdate)
                  SettingsTile.navigation(
                    leading: const Icon(Icons.system_update_outlined),
                    title: Text(l10n.aboutCheckForUpdates),
                    onPressed: (_) => checkUpdate(true),
                  ),
                if (EnvVar.enableDonation)
                  SettingsTile.navigation(
                    leading: const Icon(Icons.favorite_outline),
                    title: Text(l10n.appDonate),
                    onPressed: (ctx) => showDonateDialog(ctx),
                  ),
                if (Prefs().developerOptionsEnabled)
                  SettingsTile.navigation(
                    leading: const Icon(Icons.developer_mode_outlined),
                    title: Text(l10n.developerOptions),
                    description: Text(l10n.developerOptionsAboutTip),
                    onPressed: (_) => _openDeveloperOptionsPage(),
                  ),
              ],
            ),
            SettingsSection(
              title: Text(l10n.settingsAboutLegalAndDocs),
              tiles: [
                SettingsTile.navigation(
                  leading: const Icon(Icons.help_outline),
                  title: Text(l10n.aboutHelp),
                  onPressed: (_) => launchUrl(
                    Uri.parse('https://anx.anxcye.com/docs'),
                    mode: LaunchMode.externalApplication,
                  ),
                ),
                SettingsTile.navigation(
                  leading: const Icon(Icons.description_outlined),
                  title: Text(l10n.appLicense),
                  onPressed: (ctx) => showLicensePage(
                    context: ctx,
                    applicationName: 'Anx',
                    applicationVersion: _version,
                  ),
                ),
                SettingsTile.navigation(
                  leading: const Icon(Icons.people_outline),
                  title: Text(l10n.appAuthor),
                  onPressed: (_) => launchUrl(
                    Uri.parse(
                        'https://github.com/Anxcye/anx-reader/graphs/contributors'),
                    mode: LaunchMode.externalApplication,
                  ),
                ),
                SettingsTile.navigation(
                  leading: const Icon(Icons.privacy_tip_outlined),
                  title: Text(l10n.aboutPrivacyPolicy),
                  onPressed: (_) => launchUrl(
                    Uri.parse('https://anx.anxcye.com/privacy'),
                    mode: LaunchMode.externalApplication,
                  ),
                ),
                SettingsTile.navigation(
                  leading: const Icon(Icons.gavel_outlined),
                  title: Text(l10n.aboutTermsOfUse),
                  onPressed: (_) => launchUrl(
                    Uri.parse('https://anx.anxcye.com/terms'),
                    mode: LaunchMode.externalApplication,
                  ),
                ),
                if (EnvVar.showBeian)
                  SettingsTile.navigation(
                    leading: const Icon(Icons.verified_user_outlined),
                    title: const Text('闽ICP备2025091402号-1A'),
                    onPressed: (_) => launchUrl(
                      Uri.parse('https://beian.miit.gov.cn/'),
                      mode: LaunchMode.externalApplication,
                    ),
                  ),
              ],
            ),
            SettingsSection(
              title: Text(l10n.settingsAboutCommunity),
              tiles: [
                CustomSettingsTile(
                  child: Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 12,
                      vertical: 8,
                    ),
                    child: SingleChildScrollView(
                      scrollDirection: Axis.horizontal,
                      child: Row(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          linkIcon(
                            icon: Icon(
                              IonIcons.earth,
                              color: isEInk
                                  ? Colors.black
                                  : theme.colorScheme.secondary,
                            ),
                            url: 'https://anx.anxcye.com',
                            mode: LaunchMode.externalApplication,
                          ),
                          linkIcon(
                            icon: Icon(
                              IonIcons.logo_github,
                              color: isEInk
                                  ? Colors.black
                                  : theme.colorScheme.secondary,
                            ),
                            url: 'https://github.com/Anxcye/anx-reader',
                            mode: LaunchMode.externalApplication,
                          ),
                          if (EnvVar.showTelegramLink)
                            linkIcon(
                              icon: Icon(
                                Icons.telegram,
                                color: isEInk
                                    ? Colors.black
                                    : theme.colorScheme.secondary,
                              ),
                              url: 'https://t.me/AnxReader',
                              mode: LaunchMode.externalApplication,
                            ),
                          linkIcon(
                            icon: Image.asset(
                              'assets/images/xiaohongshu.png',
                              color: isEInk
                                  ? Colors.black
                                  : theme.colorScheme.secondary,
                            ),
                            url:
                                'https://www.xiaohongshu.com/user/profile/5d403f3e00000000100151ff',
                            mode: LaunchMode.externalApplication,
                          ),
                          linkIcon(
                            icon: Padding(
                              padding: const EdgeInsets.all(4.0),
                              child: Image.asset(
                                'assets/images/qq.png',
                                color: isEInk
                                    ? Colors.black
                                    : theme.colorScheme.secondary,
                              ),
                            ),
                            url:
                                'http://qm.qq.com/cgi-bin/qm/qr?_wv=1027&k=8BYItJOMz4RCQJoHAAei7FV-nGB0iT8O&authKey=MD6a7gI%2FENiMr32rQRTLx2BpzTaa1wO9Qfmhx9ETcaLS%2FdcOFeptvVH9FWfvUpL2&noverify=0&group_code=1042905699',
                            mode: LaunchMode.externalApplication,
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ],
        );
      },
    );
  }
}

void _openDeveloperOptionsPage() {
  final BuildContext? navContext = navigatorKey.currentContext;
  if (navContext == null) return;
  Navigator.of(navContext).push(
    CupertinoPageRoute(
      fullscreenDialog: false,
      builder: (context) => const DeveloperOptionsPage(),
    ),
  );
}

Future<void> openAboutDialog() async {
  final pubspecContent = await rootBundle.loadString('pubspec.yaml');
  final pubspec = Pubspec.parse(pubspecContent);
  final version = pubspec.version.toString();

  showDialog(
    context: navigatorKey.currentContext!,
    builder: (BuildContext context) {
      return AlertDialog(
          content: ConstrainedBox(
        constraints: const BoxConstraints(
          maxWidth: 500,
          minWidth: 300,
        ),
        child: SingleChildScrollView(
          child: SizedBox(
            width: MediaQuery.of(context).size.width * 0.8,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(0, 0, 0, 5),
                  child: Center(
                    child: Text(
                      'Anx',
                      style: TextStyle(
                        fontSize: 50,
                        fontWeight: FontWeight.bold,
                        color: Theme.of(context).colorScheme.primary,
                      ),
                    ),
                  ),
                ),
                const Divider(),
                ListTile(
                  title: Text(L10n.of(context).appVersion),
                  subtitle: Text(version + (kDebugMode ? ' (debug)' : '')),
                  onTap: () {
                    Clipboard.setData(ClipboardData(text: version));
                    AnxToast.show(L10n.of(context).notesPageCopied);
                    _handleDeveloperUnlockTap(context);
                  },
                ),
                if (EnvVar.enableCheckUpdate)
                  ListTile(
                      title: Text(L10n.of(context).aboutCheckForUpdates),
                      onTap: () => checkUpdate(true)),
                if (EnvVar.enableDonation)
                  ListTile(
                    title: Text(L10n.of(context).appDonate),
                    onTap: () {
                      showDonateDialog(context);
                    },
                  ),
                if (Prefs().developerOptionsEnabled)
                  ListTile(
                    leading: const Icon(Icons.developer_mode_outlined),
                    title: Text(L10n.of(context).developerOptions),
                    subtitle: Text(L10n.of(context).developerOptionsAboutTip),
                    trailing: const Icon(Icons.chevron_right),
                    onTap: () {
                      Navigator.of(context).pop();
                      Future.microtask(_openDeveloperOptionsPage);
                    },
                  ),
                ListTile(
                  title: Text(L10n.of(context).appLicense),
                  onTap: () {
                    showLicensePage(
                      context: context,
                      applicationName: 'Anx',
                      applicationVersion: version,
                    );
                  },
                ),
                ListTile(
                  title: Text(L10n.of(context).appAuthor),
                  onTap: () {
                    launchUrl(
                      Uri.parse(
                          'https://github.com/Anxcye/anx-reader/graphs/contributors'),
                      mode: LaunchMode.externalApplication,
                    );
                  },
                ),
                ListTile(
                  title: Text(L10n.of(context).aboutPrivacyPolicy),
                  onTap: () async {
                    launchUrl(
                      Uri.parse('https://anx.anxcye.com/privacy'),
                      mode: LaunchMode.externalApplication,
                    );
                  },
                ),
                ListTile(
                  title: Text(L10n.of(context).aboutTermsOfUse),
                  onTap: () async {
                    launchUrl(
                      Uri.parse('https://anx.anxcye.com/terms'),
                      mode: LaunchMode.externalApplication,
                    );
                  },
                ),
                ListTile(
                  title: Text(L10n.of(context).aboutHelp),
                  onTap: () async {
                    launchUrl(
                      Uri.parse('https://anx.anxcye.com/docs'),
                      mode: LaunchMode.externalApplication,
                    );
                  },
                ),
                const Divider(),
                if (EnvVar.showBeian) ...[
                  GestureDetector(
                    onTap: () {
                      launchUrl(Uri.parse('https://beian.miit.gov.cn/'),
                          mode: LaunchMode.externalApplication);
                    },
                    child: const Text('闽ICP备2025091402号-1A'),
                  ),
                  const Divider(),
                ],
                SingleChildScrollView(
                  scrollDirection: Axis.horizontal,
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      linkIcon(
                          icon: Icon(
                            IonIcons.earth,
                            color: Theme.of(context).colorScheme.secondary,
                          ),
                          url: 'https://anx.anxcye.com',
                          mode: LaunchMode.externalApplication),
                      linkIcon(
                          icon: Icon(
                            IonIcons.logo_github,
                            color: Theme.of(context).colorScheme.secondary,
                          ),
                          url: 'https://github.com/Anxcye/anx-reader',
                          mode: LaunchMode.externalApplication),
                      if (EnvVar.showTelegramLink)
                        linkIcon(
                            icon: Icon(
                              Icons.telegram,
                              color: Theme.of(context).colorScheme.secondary,
                            ),
                            url: 'https://t.me/AnxReader',
                            mode: LaunchMode.externalApplication),
                      linkIcon(
                          icon: Image.asset(
                            'assets/images/xiaohongshu.png',
                            color: Theme.of(context).colorScheme.secondary,
                          ),
                          url:
                              'https://www.xiaohongshu.com/user/profile/5d403f3e00000000100151ff',
                          mode: LaunchMode.externalApplication),
                      linkIcon(
                          icon: Padding(
                            padding: const EdgeInsets.all(4.0),
                            child: Image.asset(
                              'assets/images/qq.png',
                              color: Theme.of(context).colorScheme.secondary,
                            ),
                          ),
                          // qq group url is so crazy
                          url:
                              'http://qm.qq.com/cgi-bin/qm/qr?_wv=1027&k=8BYItJOMz4RCQJoHAAei7FV-nGB0iT8O&authKey=MD6a7gI%2FENiMr32rQRTLx2BpzTaa1wO9Qfmhx9ETcaLS%2FdcOFeptvVH9FWfvUpL2&noverify=0&group_code=1042905699',
                          mode: LaunchMode.externalApplication),
                    ],
                  ),
                ),
              ],
            ),
          ),
        ),
      ));
    },
  );
}
