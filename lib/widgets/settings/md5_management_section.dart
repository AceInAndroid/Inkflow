import 'package:anx_reader/dao/book.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/md5_statistics.dart';
import 'package:anx_reader/service/md5_service.dart';
import 'package:anx_reader/utils/toast/common.dart';
import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:anx_reader/widgets/settings/settings_section.dart';
import 'package:anx_reader/widgets/settings/settings_tile.dart';
import 'package:flutter/material.dart';

/// Reusable Apple Inset Grouped section for book MD5 integrity & dedup stats.
/// Moved from Advanced into Storage & Files so all local file tooling lives together.
class Md5ManagementSection extends AbstractSettingsSection {
  const Md5ManagementSection({super.key});

  @override
  Widget build(BuildContext context) {
    return const _Md5ManagementSectionBody();
  }
}

class _Md5ManagementSectionBody extends StatefulWidget {
  const _Md5ManagementSectionBody();

  @override
  State<_Md5ManagementSectionBody> createState() =>
      _Md5ManagementSectionBodyState();
}

class _Md5ManagementSectionBodyState extends State<_Md5ManagementSectionBody> {
  MD5Statistics? _md5Stats;
  bool _isCalculating = false;
  double _progress = 0.0;
  String _currentFile = '';

  @override
  void initState() {
    super.initState();
    _loadMd5Statistics();
  }

  Future<void> _loadMd5Statistics() async {
    final stats = await MD5Service.getMd5Statistics();
    if (!mounted) return;
    setState(() {
      _md5Stats = stats;
    });
  }

  @override
  Widget build(BuildContext context) {
    final l10n = L10n.of(context);
    final isEInk = isSettingsEInkMode(context);
    final secondaryColor = appleSecondaryLabelColor(context);

    return SettingsSection(
      key: const ValueKey('storage-md5-section'),
      title: Text(l10n.md5Management),
      tiles: [
        if (_md5Stats != null)
          SettingsTile(
            leading: const Icon(Icons.fingerprint),
            title: Text(l10n.md5Statistics),
            description: Padding(
              padding: const EdgeInsets.only(top: 4),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    l10n.md5TotalBooks(_md5Stats!.totalBooks),
                    style: TextStyle(fontSize: 12.5, color: secondaryColor),
                  ),
                  Text(
                    l10n.md5BooksWithMd5(_md5Stats!.booksWithMd5),
                    style: TextStyle(fontSize: 12.5, color: secondaryColor),
                  ),
                  Text(
                    l10n.md5BooksWithoutMd5(_md5Stats!.booksWithoutMd5),
                    style: TextStyle(fontSize: 12.5, color: secondaryColor),
                  ),
                  Text(
                    l10n.md5LocalFiles(_md5Stats!.localFilesCount),
                    style: TextStyle(fontSize: 12.5, color: secondaryColor),
                  ),
                  Text(
                    l10n.md5LocalFilesWithoutMd5(
                        _md5Stats!.localFilesWithoutMd5),
                    style: TextStyle(fontSize: 12.5, color: secondaryColor),
                  ),
                ],
              ),
            ),
          ),
        if (_isCalculating)
          SettingsTile(
            leading: const Icon(Icons.calculate),
            title: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(l10n.md5Calculating),
                const SizedBox(height: 8),
                if (isEInk)
                  Container(
                    height: 8,
                    width: double.infinity,
                    decoration: BoxDecoration(
                      color: Colors.white,
                      border: Border.all(color: Colors.black, width: 1),
                    ),
                    alignment: Alignment.centerLeft,
                    child: FractionallySizedBox(
                      widthFactor: _progress.clamp(0.0, 1.0),
                      heightFactor: 1,
                      child: const ColoredBox(color: Colors.black),
                    ),
                  )
                else
                  LinearProgressIndicator(value: _progress),
                const SizedBox(height: 4),
                Text(
                  '${(_progress * 100).toStringAsFixed(1)}% - $_currentFile',
                  style: Theme.of(context).textTheme.bodySmall,
                ),
              ],
            ),
          )
        else
          SettingsTile.navigation(
            key: const ValueKey('storage-md5-calculate-tile'),
            title: Text(l10n.md5CalculateMissing),
            leading: const Icon(Icons.calculate),
            onPressed: _calculateMd5,
          ),
      ],
    );
  }

  Future<void> _calculateMd5(BuildContext context) async {
    if (_isCalculating) return;
    final l10n = L10n.of(context);

    if (_md5Stats?.localFilesWithoutMd5 == 0) {
      AnxToast.show(l10n.md5NoCalculationNeeded);
      return;
    }

    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(l10n.md5CalculateConfirmTitle),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(l10n.md5CalculateConfirmContent),
            const SizedBox(height: 8),
            if (_md5Stats != null &&
                _md5Stats!.localFilesWithoutMd5 < _md5Stats!.booksWithoutMd5)
              Container(
                padding: const EdgeInsets.all(8),
                decoration: BoxDecoration(
                  color: Theme.of(context).colorScheme.primary.withAlpha(30),
                  borderRadius: BorderRadius.circular(4),
                ),
                child: Row(
                  children: [
                    Icon(Icons.info_outline,
                        color: Theme.of(context).colorScheme.primary, size: 16),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        l10n.md5MissingFilesTip,
                        style: const TextStyle(fontSize: 12),
                      ),
                    ),
                  ],
                ),
              ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(false),
            child: Text(l10n.commonCancel),
          ),
          ElevatedButton(
            onPressed: () => Navigator.of(context).pop(true),
            child: Text(l10n.commonConfirm),
          ),
        ],
      ),
    );

    if (confirmed != true) return;

    setState(() {
      _isCalculating = true;
      _progress = 0.0;
      _currentFile = '';
    });

    try {
      final booksToCalculate = await bookDao.getBooksWithoutMd5();

      final result = await MD5Service.batchCalculateMd5(
        booksToCalculate,
        onProgress: (current, total, currentFile) {
          if (!mounted) return;
          setState(() {
            _progress = current / total;
            _currentFile = currentFile;
          });
        },
      );

      await _loadMd5Statistics();
      if (!mounted) return;

      setState(() {
        _isCalculating = false;
        _progress = 0.0;
        _currentFile = '';
      });

      if (context.mounted) {
        showDialog(
          context: context,
          builder: (context) => AlertDialog(
            title: Text(l10n.md5CalculationComplete),
            content: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(l10n.md5CalculationResultCalculated(result.calculated)),
                Text(l10n.md5CalculationResultSkipped(result.skipped)),
                Text(l10n.md5CalculationResultFailed(result.failed)),
                if (result.missingFiles.isNotEmpty) ...[
                  const SizedBox(height: 8),
                  Text(
                    l10n.md5MissingFiles,
                    style: const TextStyle(fontWeight: FontWeight.bold),
                  ),
                  ...result.missingFiles
                      .take(5)
                      .map((file) => Text('• $file')),
                  if (result.missingFiles.length > 5)
                    Text(l10n.md5AndMore(result.missingFiles.length - 5)),
                ],
              ],
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.of(context).pop(),
                child: Text(l10n.commonOk),
              ),
            ],
          ),
        );
      }
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _isCalculating = false;
        _progress = 0.0;
        _currentFile = '';
      });

      if (context.mounted) {
        AnxToast.show(l10n.md5CalculationError(e.toString()));
      }
    }
  }
}
