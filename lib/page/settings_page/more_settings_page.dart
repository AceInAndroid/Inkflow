import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/page/home_page/settings_page.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

/// Backward-compatible wrapper preserved in case any route opens MoreSettings.
class MoreSettings extends StatelessWidget {
  const MoreSettings({super.key});

  @override
  Widget build(BuildContext context) {
    return ListTile(
      leading: const Icon(Icons.settings_outlined),
      title: Text(L10n.of(context).settingsMoreSettings),
      trailing: const Icon(CupertinoIcons.chevron_forward, size: 17),
      onTap: () {
        Navigator.push(
          context,
          CupertinoPageRoute(
            fullscreenDialog: false,
            builder: (context) => const SubMoreSettings(),
          ),
        );
      },
    );
  }
}

/// Backward-compatible route delegating to the unified Apple [SettingsPage].
class SubMoreSettings extends StatelessWidget {
  const SubMoreSettings({super.key});

  @override
  Widget build(BuildContext context) {
    return const SettingsPage(showBackButton: true);
  }
}
