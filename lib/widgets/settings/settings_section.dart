import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:anx_reader/widgets/settings/settings_tile.dart';
import 'package:flutter/material.dart';

abstract class AbstractSettingsSection extends StatelessWidget {
  const AbstractSettingsSection({super.key});
}

/// Apple Inset Grouped settings section card with muted header, rounded white
/// (or dark elevated) card, crisp inset hairline dividers between tiles, and
/// automatic E-INK monochrome sharp-border fallback.
class SettingsSection extends AbstractSettingsSection {
  const SettingsSection({
    super.key,
    required this.tiles,
    this.margin,
    this.title,
    this.footer,
  });

  final List<AbstractSettingsTile> tiles;
  final EdgeInsetsDirectional? margin;
  final Widget? title;
  final Widget? footer;

  @override
  Widget build(BuildContext context) {
    return buildSectionBody(context);
  }

  Widget buildSectionBody(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    final isDark = Theme.of(context).brightness == Brightness.dark;
    final cardColor = appleGroupedCardColor(context);
    final dividerColor = appleGroupedDividerColor(context);
    final tileList = buildTileList(context, dividerColor, isEInk);

    final card = Container(
      margin: margin ?? const EdgeInsetsDirectional.symmetric(horizontal: 16),
      decoration: BoxDecoration(
        color: cardColor,
        borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
        border: isEInk
            ? Border.all(color: Colors.black, width: 1.2)
            : isDark
                ? Border.all(
                    color: const Color(0xFF38383A).withValues(alpha: 0.6),
                    width: 0.5,
                  )
                : null,
      ),
      clipBehavior: Clip.antiAlias,
      child: tileList,
    );

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (title != null)
          AppleSettingsGroupHeader(child: title!)
        else
          const SizedBox(height: 16),
        card,
        if (footer != null) AppleSettingsGroupFooter(child: footer!),
      ],
    );
  }

  Widget buildTileList(
    BuildContext context,
    Color dividerColor,
    bool isEInk,
  ) {
    if (tiles.isEmpty) return const SizedBox.shrink();
    final children = <Widget>[];
    for (var i = 0; i < tiles.length; i++) {
      final tile = tiles[i];
      children.add(tile);
      if (i < tiles.length - 1) {
        final next = tiles[i + 1];
        final hasLeadingIcon =
            tile is SettingsTile && tile.leading != null &&
                next is SettingsTile && next.leading != null;
        final indent = isEInk
            ? 0.0
            : hasLeadingIcon
                ? 60.0
                : 16.0;
        children.add(
          Divider(
            height: isEInk ? 1 : 0.5,
            thickness: isEInk ? 1 : 0.5,
            indent: indent,
            endIndent: 0,
            color: dividerColor,
          ),
        );
      }
    }
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: children,
    );
  }
}

class CustomSettingsSection extends AbstractSettingsSection {
  const CustomSettingsSection({
    required this.child,
    super.key,
  });

  final Widget child;

  @override
  Widget build(BuildContext context) {
    return child;
  }
}
