import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/service/dictionary/local_dictionary.dart';
import 'package:anx_reader/utils/toast/common.dart';
import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:anx_reader/widgets/settings/settings_section.dart';
import 'package:anx_reader/widgets/settings/settings_tile.dart';
import 'package:anx_reader/widgets/settings/settings_title.dart';
import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';
import 'package:path/path.dart' as path;

class DictionarySettings extends StatelessWidget {
  const DictionarySettings({super.key});

  @override
  Widget build(BuildContext context) {
    return settingsSections(
      sections: const [
        LocalDictionarySection(),
      ],
    );
  }
}

/// Embeddable Apple Inset Grouped section for importing and managing local
/// MDict (`.mdx`) dictionaries inside the unified Translate & Dictionary page.
class LocalDictionarySection extends AbstractSettingsSection {
  const LocalDictionarySection({super.key});

  @override
  Widget build(BuildContext context) {
    return const _LocalDictionarySectionBody();
  }
}

class _LocalDictionarySectionBody extends StatefulWidget {
  const _LocalDictionarySectionBody();

  @override
  State<_LocalDictionarySectionBody> createState() =>
      _LocalDictionarySectionBodyState();
}

class _LocalDictionarySectionBodyState
    extends State<_LocalDictionarySectionBody> {
  bool _importing = false;

  Future<void> _import() async {
    final result = await FilePicker.platform.pickFiles(
      type: FileType.custom,
      allowedExtensions: const ['mdx'],
    );
    final sourcePath = result?.files.single.path;
    if (sourcePath == null) return;
    setState(() => _importing = true);
    try {
      await LocalDictionaryService.importMdx(sourcePath);
      if (!mounted) return;
      setState(() => _importing = false);
      AnxToast.show(L10n.of(context).dictionaryImportSuccess);
    } catch (_) {
      if (!mounted) return;
      setState(() => _importing = false);
      AnxToast.show(L10n.of(context).dictionaryImportFailed);
    }
  }

  @override
  Widget build(BuildContext context) {
    final l10n = L10n.of(context);
    final isEInk = isSettingsEInkMode(context);
    final dictionaries = LocalDictionaryService.dictionaryPaths;

    return SettingsSection(
      title: Text(l10n.settingsDictionary),
      footer: Text(l10n.dictionaryImportHint),
      tiles: [
        SettingsTile.navigation(
          key: const ValueKey('dictionary-import-tile'),
          leading: _importing
              ? (isEInk
                  ? const Icon(Icons.hourglass_empty_outlined)
                  : const SizedBox(
                      width: 20,
                      height: 20,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    ))
              : const Icon(Icons.file_download_outlined),
          title: Text(l10n.dictionaryImport),
          value: _importing ? const Text('…') : null,
          enabled: !_importing,
          onPressed: (_) => _import(),
        ),
        if (dictionaries.isEmpty)
          SettingsTile(
            leading: const Icon(Icons.menu_book_outlined),
            title: Text(l10n.dictionaryEmpty),
            enabled: false,
          ),
        for (final dictionaryPath in dictionaries.reversed)
          SettingsTile(
            leading: const Icon(Icons.menu_book_outlined),
            title: Text(path.basenameWithoutExtension(dictionaryPath)),
            description: Text(
              dictionaryPath,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
            trailing: IconButton(
              icon: const Icon(Icons.delete_outline, size: 20),
              onPressed: () async {
                await LocalDictionaryService.remove(dictionaryPath);
                if (mounted) setState(() {});
              },
            ),
          ),
      ],
    );
  }
}
