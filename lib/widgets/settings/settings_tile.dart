import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

abstract class AbstractSettingsTile extends StatelessWidget {
  const AbstractSettingsTile({super.key});
}

enum SettingsTileType { simpleTile, switchTile, navigationTile }

class SettingsTile extends AbstractSettingsTile {
  SettingsTile({
    this.leading,
    this.trailing,
    this.value,
    required this.title,
    this.description,
    this.onPressed,
    this.enabled = true,
    this.selected = false,
    super.key,
  }) {
    onToggle = null;
    initialValue = null;
    activeSwitchColor = null;
    tileType = SettingsTileType.simpleTile;
  }

  SettingsTile.navigation({
    this.leading,
    this.trailing,
    this.value,
    required this.title,
    this.description,
    this.onPressed,
    this.enabled = true,
    this.selected = false,
    super.key,
  }) {
    onToggle = null;
    initialValue = null;
    activeSwitchColor = null;
    tileType = SettingsTileType.navigationTile;
  }

  SettingsTile.switchTile({
    required this.initialValue,
    required this.onToggle,
    this.activeSwitchColor,
    this.leading,
    this.trailing,
    required this.title,
    this.description,
    this.onPressed,
    this.enabled = true,
    this.selected = false,
    super.key,
  }) {
    value = null;
    tileType = SettingsTileType.switchTile;
  }

  /// The widget at the beginning of the tile
  final Widget? leading;

  /// The Widget at the end of the tile
  final Widget? trailing;

  /// The widget at the center of the tile
  final Widget title;

  /// The widget at the bottom of the [title]
  final Widget? description;

  /// A function that is called by tap on a tile
  final Function(BuildContext context)? onPressed;

  late final Color? activeSwitchColor;
  late final Widget? value;
  late final Function(bool value)? onToggle;
  late final SettingsTileType tileType;
  late final bool? initialValue;
  late final bool enabled;
  final bool selected;

  @override
  Widget build(BuildContext context) {
    return AndroidSettingsTile(
      description: description,
      onPressed: onPressed,
      onToggle: onToggle,
      tileType: tileType,
      value: value,
      leading: leading,
      title: title,
      enabled: enabled,
      selected: selected,
      activeSwitchColor: activeSwitchColor,
      initialValue: initialValue ?? false,
      trailing: trailing,
    );
  }
}

class AndroidSettingsTile extends StatelessWidget {
  const AndroidSettingsTile({
    required this.tileType,
    required this.leading,
    required this.title,
    required this.description,
    required this.onPressed,
    required this.onToggle,
    required this.value,
    required this.initialValue,
    required this.activeSwitchColor,
    required this.enabled,
    required this.trailing,
    this.selected = false,
    super.key,
  });

  final SettingsTileType tileType;
  final Widget? leading;
  final Widget? title;
  final Widget? description;
  final Function(BuildContext context)? onPressed;
  final Function(bool value)? onToggle;
  final Widget? value;
  final bool initialValue;
  final bool enabled;
  final bool selected;
  final Color? activeSwitchColor;
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final isEInk = isSettingsEInkMode(context);
    final secondaryColor = appleSecondaryLabelColor(context);

    final isInvertedEInkSelected = isEInk && selected;
    final rowBg = selected
        ? (isEInk
            ? Colors.black
            : theme.colorScheme.primary.withValues(alpha: 0.12))
        : Colors.transparent;

    final primaryTextColor = isInvertedEInkSelected
        ? Colors.white
        : enabled
            ? (isEInk
                ? Colors.black
                : theme.textTheme.bodyLarge?.color ??
                    theme.colorScheme.onSurface)
            : theme.disabledColor;

    final mutedTextColor = isInvertedEInkSelected
        ? Colors.white
        : enabled
            ? secondaryColor
            : theme.disabledColor;

    final chevronColor = isInvertedEInkSelected
        ? Colors.white
        : isEInk
            ? (enabled ? Colors.black : theme.disabledColor)
            : (enabled
                ? (theme.brightness == Brightness.dark
                    ? const Color(0xFF636366)
                    : const Color(0xFFC7C7CC))
                : theme.disabledColor);

    final cantShowAnimation = tileType == SettingsTileType.switchTile
        ? onToggle == null && onPressed == null
        : onPressed == null;

    Widget buildSwitch() {
      if (isEInk) {
        return Switch(
          value: initialValue,
          onChanged: enabled ? onToggle : null,
        );
      }
      return CupertinoSwitch(
        value: initialValue,
        onChanged: enabled ? onToggle : null,
        activeTrackColor: activeSwitchColor ?? const Color(0xFF34C759),
      );
    }

    return IgnorePointer(
      ignoring: !enabled,
      child: Material(
        color: rowBg,
        child: InkWell(
          onTap: cantShowAnimation
              ? null
              : () {
                  if (tileType == SettingsTileType.switchTile) {
                    onToggle?.call(!initialValue);
                  } else {
                    onPressed?.call(context);
                  }
                },
          child: ConstrainedBox(
            constraints: BoxConstraints(minHeight: isEInk ? 54 : 48),
            child: Padding(
              padding: const EdgeInsetsDirectional.only(
                start: 16,
                end: 14,
                top: 10,
                bottom: 10,
              ),
              child: Row(
                children: [
                  if (leading != null) ...[
                    SizedBox(
                      width: 30,
                      child: Center(
                        child: IconTheme(
                          data: IconTheme.of(context).copyWith(
                            size: 21,
                            color: isInvertedEInkSelected
                                ? Colors.white
                                : enabled
                                    ? (isEInk
                                        ? Colors.black
                                        : theme.iconTheme.color)
                                    : theme.disabledColor,
                          ),
                          child: leading!,
                        ),
                      ),
                    ),
                    const SizedBox(width: 14),
                  ],
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        DefaultTextStyle(
                          style: TextStyle(
                            color: primaryTextColor,
                            fontSize: 16,
                            fontWeight: selected && isEInk
                                ? FontWeight.w600
                                : FontWeight.w400,
                            height: 1.25,
                          ),
                          child: title ?? const SizedBox.shrink(),
                        ),
                        if (description != null)
                          Padding(
                            padding: const EdgeInsets.only(top: 3),
                            child: DefaultTextStyle(
                              style: TextStyle(
                                color: mutedTextColor,
                                fontSize: 12.5,
                                height: 1.35,
                              ),
                              child: description!,
                            ),
                          ),
                      ],
                    ),
                  ),
                  if (value != null && tileType != SettingsTileType.switchTile)
                    Padding(
                      padding: const EdgeInsetsDirectional.only(start: 10),
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 165),
                        child: DefaultTextStyle(
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          textAlign: TextAlign.end,
                          style: TextStyle(
                            color: mutedTextColor,
                            fontSize: 14.5,
                            fontWeight: FontWeight.w400,
                          ),
                          child: value!,
                        ),
                      ),
                    ),
                  if (tileType == SettingsTileType.switchTile) ...[
                    if (trailing != null)
                      Padding(
                        padding: const EdgeInsetsDirectional.only(start: 8),
                        child: trailing!,
                      ),
                    Padding(
                      padding: const EdgeInsetsDirectional.only(start: 8),
                      child: buildSwitch(),
                    ),
                  ] else if (tileType == SettingsTileType.navigationTile) ...[
                    Padding(
                      padding: const EdgeInsetsDirectional.only(start: 6),
                      child: trailing ??
                          Icon(
                            CupertinoIcons.chevron_forward,
                            size: 17,
                            color: chevronColor,
                          ),
                    ),
                  ] else if (trailing != null) ...[
                    Padding(
                      padding: const EdgeInsetsDirectional.only(start: 10),
                      child: trailing!,
                    ),
                  ],
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class CustomSettingsTile extends AbstractSettingsTile {
  const CustomSettingsTile({
    required this.child,
    super.key,
  });

  final Widget child;

  @override
  Widget build(BuildContext context) {
    return child;
  }
}
