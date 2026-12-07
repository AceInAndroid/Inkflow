import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:flutter/material.dart';

/// WeRead-inspired floating return pill (`QueryBackTouch`) displayed after
/// jumping via TOC, search, notes, footnotes, or AI references.
class QueryBackCapsule extends StatelessWidget {
  const QueryBackCapsule({
    super.key,
    required this.onReturn,
    this.onForward,
    this.onDismiss,
    this.label,
  });

  final VoidCallback onReturn;
  final VoidCallback? onForward;
  final VoidCallback? onDismiss;
  final String? label;

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final isEInk = Prefs().eInkMode;
    final theme = Theme.of(context);
    final bg = isEInk
        ? Colors.white
        : theme.colorScheme.inverseSurface.withValues(alpha: 0.92);
    final fg = isEInk ? Colors.black : theme.colorScheme.onInverseSurface;

    return Material(
      color: bg,
      elevation: isEInk ? 0 : 4,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(isEInk ? 0 : 999),
        side: BorderSide(
          color: isEInk
              ? Colors.black
              : theme.colorScheme.outlineVariant.withValues(alpha: 0.25),
          width: isEInk ? 1.5 : 1,
        ),
      ),
      clipBehavior: Clip.antiAlias,
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          InkWell(
            key: const ValueKey('query-back-return'),
            onTap: onReturn,
            child: Padding(
              padding: EdgeInsets.symmetric(
                horizontal: 14,
                vertical: isEInk ? 12 : 8,
              ),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(Icons.arrow_back_rounded, size: 16, color: fg),
                  const SizedBox(width: 6),
                  ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 160),
                    child: Text(
                      label?.isNotEmpty == true
                          ? label!
                          : l.readingQueryBackReturn,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: fg,
                        fontSize: 13,
                        fontWeight: FontWeight.w500,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
          if (onForward != null) ...[
            Container(
              width: 1,
              height: 18,
              color: isEInk ? Colors.black : fg.withValues(alpha: 0.2),
            ),
            InkWell(
              key: const ValueKey('query-back-forward'),
              onTap: onForward,
              child: Padding(
                padding: EdgeInsets.symmetric(
                  horizontal: 10,
                  vertical: isEInk ? 12 : 8,
                ),
                child: Icon(Icons.arrow_forward_rounded, size: 16, color: fg),
              ),
            ),
          ],
          if (onDismiss != null) ...[
            Container(
              width: 1,
              height: 18,
              color: isEInk ? Colors.black : fg.withValues(alpha: 0.2),
            ),
            InkWell(
              key: const ValueKey('query-back-dismiss'),
              onTap: onDismiss,
              child: Padding(
                padding: EdgeInsets.symmetric(
                  horizontal: 10,
                  vertical: isEInk ? 12 : 8,
                ),
                child: Icon(Icons.close, size: 15, color: fg),
              ),
            ),
          ],
        ],
      ),
    );
  }
}
