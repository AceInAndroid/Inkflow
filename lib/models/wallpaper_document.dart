enum WallpaperTemplate { badge, calligraphy, poster, photo }

/// Installation-local artwork. It deliberately has no book or sync identity.
class WallpaperDocument {
  const WallpaperDocument({
    required this.id,
    this.template = WallpaperTemplate.calligraphy,
    this.title = '宁静致远',
    this.subtitle = '',
    this.name = '',
    this.company = '',
    this.role = '',
    this.footer = '',
    this.signature = '',
    this.seal = '书',
    this.vertical = true,
    this.landscape = false,
    this.fontSize = 150,
    this.spacing = 16,
    this.contrast = 1,
    this.dither = false,
    this.border = true,
    this.imagePath,
    this.fontPath,
    this.imageScale = 1,
    this.imageOffsetX = 0,
    this.imageOffsetY = 0,
  });

  final String id;
  final WallpaperTemplate template;
  final String title, subtitle, name, company, role, footer, signature, seal;
  final bool vertical, landscape, dither, border;
  final double fontSize, spacing, contrast;
  final String? imagePath, fontPath;
  final double imageScale, imageOffsetX, imageOffsetY;
  int get width => landscape ? 1920 : 1440;
  int get height => landscape ? 1440 : 1920;

  WallpaperDocument copyWith({
    String? id,
    WallpaperTemplate? template,
    String? title,
    String? subtitle,
    String? name,
    String? company,
    String? role,
    String? footer,
    String? signature,
    String? seal,
    bool? vertical,
    bool? landscape,
    bool? dither,
    bool? border,
    double? fontSize,
    double? spacing,
    double? contrast,
    String? imagePath,
    String? fontPath,
    bool clearImage = false,
    bool clearFont = false,
    double? imageScale,
    double? imageOffsetX,
    double? imageOffsetY,
  }) =>
      WallpaperDocument(
        id: id ?? this.id,
        template: template ?? this.template,
        title: title ?? this.title,
        subtitle: subtitle ?? this.subtitle,
        name: name ?? this.name,
        company: company ?? this.company,
        role: role ?? this.role,
        footer: footer ?? this.footer,
        signature: signature ?? this.signature,
        seal: seal ?? this.seal,
        vertical: vertical ?? this.vertical,
        landscape: landscape ?? this.landscape,
        dither: dither ?? this.dither,
        border: border ?? this.border,
        fontSize: fontSize ?? this.fontSize,
        spacing: spacing ?? this.spacing,
        contrast: contrast ?? this.contrast,
        imagePath: clearImage ? null : imagePath ?? this.imagePath,
        fontPath: clearFont ? null : fontPath ?? this.fontPath,
        imageScale: imageScale ?? this.imageScale,
        imageOffsetX: imageOffsetX ?? this.imageOffsetX,
        imageOffsetY: imageOffsetY ?? this.imageOffsetY,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'template': template.name,
        'title': title,
        'subtitle': subtitle,
        'name': name,
        'company': company,
        'role': role,
        'footer': footer,
        'signature': signature,
        'seal': seal,
        'vertical': vertical,
        'landscape': landscape,
        'fontSize': fontSize,
        'spacing': spacing,
        'contrast': contrast,
        'dither': dither,
        'border': border,
        'imagePath': imagePath,
        'fontPath': fontPath,
        'imageScale': imageScale,
        'imageOffsetX': imageOffsetX,
        'imageOffsetY': imageOffsetY,
      };

  factory WallpaperDocument.fromJson(Map<String, dynamic> json) {
    String text(String key, [String fallback = '']) =>
        json[key] is String ? json[key] as String : fallback;
    double number(String key, double fallback, double min, double max) {
      final value = json[key];
      if (value is! num || !value.isFinite) return fallback;
      return value.toDouble().clamp(min, max);
    }

    return WallpaperDocument(
      id: text('id'),
      template: WallpaperTemplate.values.firstWhere(
        (value) => value.name == json['template'],
        orElse: () => WallpaperTemplate.calligraphy,
      ),
      title: text('title', '宁静致远'),
      subtitle: text('subtitle'),
      name: text('name'),
      company: text('company'),
      role: text('role'),
      footer: text('footer'),
      signature: text('signature'),
      seal: text('seal'),
      vertical: json['vertical'] != false,
      landscape: json['landscape'] == true,
      fontSize: number('fontSize', 150, 36, 260),
      spacing: number('spacing', 16, 0, 60),
      contrast: number('contrast', 1, .5, 2),
      dither: json['dither'] == true,
      border: json['border'] != false,
      imagePath: json['imagePath'] as String?,
      fontPath: json['fontPath'] as String?,
      imageScale: number('imageScale', 1, 1, 3),
      imageOffsetX: number('imageOffsetX', 0, -1, 1),
      imageOffsetY: number('imageOffsetY', 0, -1, 1),
    );
  }
}

class WallpaperArtwork {
  const WallpaperArtwork(
      {required this.path, required this.createdAt, required this.document});
  final String path;
  final DateTime createdAt;
  final WallpaperDocument document;
  Map<String, dynamic> toJson() => {
        'path': path,
        'createdAt': createdAt.toIso8601String(),
        'document': document.toJson(),
      };
  factory WallpaperArtwork.fromJson(Map<String, dynamic> json) =>
      WallpaperArtwork(
        path: json['path'] as String,
        createdAt: DateTime.parse(json['createdAt'] as String),
        document: WallpaperDocument.fromJson(
            Map<String, dynamic>.from(json['document'] as Map)),
      );
}
