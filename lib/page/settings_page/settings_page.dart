import 'package:anx_reader/widgets/settings/apple_settings_widgets.dart';
import 'package:anx_reader/widgets/settings/settings_title.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

class SettingsPageBuilder extends StatelessWidget {
  const SettingsPageBuilder({
    super.key,
    required this.isMobile,
    required this.id,
    required this.selectedIndex,
    required this.setDetail,
    required this.icon,
    required this.title,
    required this.sections,
    required this.subTitles,
  });

  final bool isMobile;
  final int id;
  final int selectedIndex;
  final void Function(Widget detail, int id) setDetail;
  final Icon icon;
  final String title;
  final Widget sections;
  final List<String> subTitles;

  @override
  Widget build(BuildContext context) {
    return settingsTitle(
      icon: icon,
      title: title,
      isMobile: isMobile,
      id: id,
      selectedIndex: selectedIndex,
      setDetail: setDetail,
      subPage: SettingsPageBody(
        title: title,
        isMobile: isMobile,
        sections: sections,
      ),
      subtitle: subTitles,
    );
  }
}

class SettingsPageBody extends StatefulWidget {
  const SettingsPageBody({
    super.key,
    required this.title,
    required this.isMobile,
    required this.sections,
  });

  final String title;
  final bool isMobile;
  final Widget sections;

  @override
  State<SettingsPageBody> createState() => _SettingsPageBodyState();
}

class _SettingsPageBodyState extends State<SettingsPageBody> {
  @override
  Widget build(BuildContext context) {
    final isEInk = isSettingsEInkMode(context);
    final bgColor = appleGroupedBackgroundColor(context);
    final onSurface = isEInk
        ? Colors.black
        : Theme.of(context).colorScheme.onSurface;

    if (!widget.isMobile) {
      return Scaffold(
        backgroundColor: bgColor,
        appBar: AppBar(
          automaticallyImplyLeading: false,
          backgroundColor: bgColor,
          surfaceTintColor: Colors.transparent,
          elevation: 0,
          title: Text(
            widget.title,
            style: TextStyle(
              fontWeight: FontWeight.w600,
              color: onSurface,
            ),
          ),
          bottom: PreferredSize(
            preferredSize: Size.fromHeight(isEInk ? 1.2 : 0.5),
            child: Divider(
              height: isEInk ? 1.2 : 0.5,
              thickness: isEInk ? 1.2 : 0.5,
              color: appleGroupedDividerColor(context),
            ),
          ),
        ),
        body: widget.sections,
      );
    }

    return Scaffold(
      backgroundColor: bgColor,
      body: NestedScrollView(
        headerSliverBuilder: (BuildContext context, bool innerBoxIsScrolled) {
          return <Widget>[
            CupertinoSliverNavigationBar(
              largeTitle: Text(
                widget.title,
                style: TextStyle(color: onSurface),
              ),
              backgroundColor: bgColor,
              border: isEInk
                  ? const Border(
                      bottom: BorderSide(color: Colors.black, width: 1.2),
                    )
                  : Border(
                      bottom: BorderSide(
                        color: innerBoxIsScrolled
                            ? appleGroupedDividerColor(context)
                            : Colors.transparent,
                        width: 0.5,
                      ),
                    ),
            ),
          ];
        },
        body: MediaQuery.removePadding(
          removeTop: true,
          context: context,
          child: widget.sections,
        ),
      ),
    );
  }
}
