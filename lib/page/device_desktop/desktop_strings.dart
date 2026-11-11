import 'package:flutter/widgets.dart';

String desktopText(BuildContext context, String chinese, String english) =>
    Localizations.localeOf(context).languageCode == 'zh' ? chinese : english;
