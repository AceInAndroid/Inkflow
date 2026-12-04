import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/dao/theme.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/models/read_theme.dart';
import 'package:anx_reader/page/book_player/epub_player.dart';
import 'package:anx_reader/widgets/reading_page/more_settings/more_settings.dart';
import 'package:anx_reader/widgets/reading_page/style_widget.dart';
import 'package:anx_reader/widgets/reading_page/widget_title.dart';
import 'package:anx_reader/widgets/reading_page/widgets/bgimg_selector.dart';
import 'package:flutter/material.dart';

/// WeRead-inspired Theme & Reading Dimmer panel (`LightSettingTable`).
/// Separates lighting & paper themes from typography layout controls.
class ThemeBrightnessWidget extends StatefulWidget {
  const ThemeBrightnessWidget({
    super.key,
    required this.themes,
    required this.epubPlayerKey,
    required this.setCurrentPage,
    this.onBrightnessChanged,
  });

  final List<ReadTheme> themes;
  final GlobalKey<EpubPlayerState> epubPlayerKey;
  final Function setCurrentPage;
  final ValueChanged<double>? onBrightnessChanged;

  @override
  State<ThemeBrightnessWidget> createState() => _ThemeBrightnessWidgetState();
}

class _ThemeBrightnessWidgetState extends State<ThemeBrightnessWidget> {
  late int? _currentThemeId;
  late double _brightness;

  @override
  void initState() {
    super.initState();
    _currentThemeId = Prefs().readTheme.id;
    _brightness = Prefs().readingBrightness;
  }

  void _applyTheme(ReadTheme theme) {
    Prefs().saveReadThemeToPrefs(theme);
    widget.epubPlayerKey.currentState?.changeTheme(theme);
    setState(() {
      _currentThemeId = theme.id;
    });
  }

  void _toggleDayNight() {
    final nextMode = Prefs().themeMode == ThemeMode.dark
        ? ThemeMode.light
        : ThemeMode.dark;
    Prefs().saveThemeModeToPrefs(
      nextMode == ThemeMode.dark ? 'dark' : 'light',
    );
    if (widget.themes.length >= 2) {
      final target = nextMode == ThemeMode.dark
          ? widget.themes[1]
          : widget.themes[0];
      _applyTheme(target);
    } else {
      setState(() {});
    }
  }

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final isEInk = Prefs().eInkMode;
    final theme = Theme.of(context);
    final isDark = theme.brightness == Brightness.dark;

    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 4, 16, 12),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          widgetTitle(l.readingBarTheme, ReadingSettings.theme),
          if (!isEInk) ...[
            Row(
              children: [
                Icon(
                  Icons.brightness_low_outlined,
                  size: 20,
                  color: theme.colorScheme.onSurfaceVariant,
                ),
                Expanded(
                  child: Slider(
                    key: const ValueKey('reading-brightness-slider'),
                    value: _brightness,
                    min: 0.35,
                    max: 1.0,
                    onChanged: (value) {
                      setState(() => _brightness = value);
                      Prefs().readingBrightness = value;
                      widget.onBrightnessChanged?.call(value);
                    },
                  ),
                ),
                Icon(
                  Icons.brightness_high_outlined,
                  size: 20,
                  color: theme.colorScheme.onSurfaceVariant,
                ),
                const SizedBox(width: 8),
                SizedBox(
                  width: 40,
                  child: Text(
                    '${(_brightness * 100).round()}%',
                    textAlign: TextAlign.end,
                    style: theme.textTheme.labelMedium?.copyWith(
                      color: theme.colorScheme.onSurfaceVariant,
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
          ],
          SizedBox(
            height: 52,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              itemCount: widget.themes.length + 1,
              separatorBuilder: (_, __) => const SizedBox(width: 10),
              itemBuilder: (context, index) {
                if (index == widget.themes.length) {
                  return InkWell(
                    borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
                    onTap: () async {
                      final currId = await themeDao.insertTheme(ReadTheme(
                        backgroundColor: 'ff121212',
                        textColor: 'ffcccccc',
                        backgroundImagePath: '',
                      ));
                      widget.setCurrentPage(ThemeChangeWidget(
                        readTheme: ReadTheme(
                          id: currId,
                          backgroundColor: 'ff121212',
                          textColor: 'ffcccccc',
                          backgroundImagePath: '',
                        ),
                        setCurrentPage: widget.setCurrentPage,
                      ));
                    },
                    child: Container(
                      width: 56,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
                        border: Border.all(
                          color: isEInk
                              ? Colors.black
                              : theme.colorScheme.outlineVariant,
                        ),
                      ),
                      child: const Icon(Icons.add, size: 22),
                    ),
                  );
                }

                final item = widget.themes[index];
                final selected = item.id == _currentThemeId;
                final bg = isEInk
                    ? Colors.white
                    : Color(int.parse('0x${item.backgroundColor}'));
                final fg = isEInk
                    ? Colors.black
                    : Color(int.parse('0x${item.textColor}'));

                return InkWell(
                  borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
                  onTap: () => _applyTheme(item),
                  onLongPress: () => widget.setCurrentPage(ThemeChangeWidget(
                    readTheme: item,
                    setCurrentPage: widget.setCurrentPage,
                  )),
                  onSecondaryTap: () => widget.setCurrentPage(ThemeChangeWidget(
                    readTheme: item,
                    setCurrentPage: widget.setCurrentPage,
                  )),
                  child: Container(
                    width: 60,
                    decoration: BoxDecoration(
                      color: bg,
                      borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
                      border: Border.all(
                        color: selected
                            ? (isEInk
                                ? Colors.black
                                : theme.colorScheme.primary)
                            : (isEInk
                                ? Colors.black45
                                : theme.colorScheme.outlineVariant),
                        width: selected ? 2.5 : 1,
                      ),
                    ),
                    child: Center(
                      child: Text(
                        'A',
                        style: TextStyle(
                          color: fg,
                          fontSize: 18,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  ),
                );
              },
            ),
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  style: OutlinedButton.styleFrom(
                    minimumSize: Size(48, isEInk ? 56 : 44),
                    shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
                    ),
                  ),
                  onPressed: _toggleDayNight,
                  icon: Icon(
                    isDark ? Icons.wb_sunny_outlined : Icons.dark_mode_outlined,
                    size: 18,
                  ),
                  label: Text(
                    isDark ? l.readingThemeDayQuick : l.readingThemeNightQuick,
                  ),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: OutlinedButton.icon(
                  style: OutlinedButton.styleFrom(
                    minimumSize: Size(48, isEInk ? 56 : 44),
                    shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(isEInk ? 0 : 12),
                    ),
                  ),
                  onPressed: () {
                    widget.setCurrentPage(const BgimgSelector());
                  },
                  icon: const Icon(Icons.wallpaper_outlined, size: 18),
                  label: Text(l.readingPageStyleBackground),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}
