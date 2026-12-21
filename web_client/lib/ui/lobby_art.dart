part of 'meeting_app.dart';

class _LobbyLogo extends StatefulWidget {
  const _LobbyLogo({required this.logo, required this.roomsOpen});
  final String logo;
  final bool roomsOpen;

  @override
  State<_LobbyLogo> createState() => _LobbyLogoState();
}

class _LobbyLogoState extends State<_LobbyLogo> with WidgetsBindingObserver {
  final motion = _LogoMotion();
  Timer? timer;
  ScrollPosition? scroll;
  Size viewport = Size.zero;
  ImageStream? stream;
  ImageInfo? mark;
  late final listener = ImageStreamListener(
    (image, _) {
      mark?.dispose();
      mark = image;
      motion.custom = usingCustom;
      motion.refresh();
    },
    onError: (Object error, StackTrace? trace) {
      if (usingCustom) _loadLogo(fallback: true);
    },
  );
  bool usingCustom = false, enabled = false, foreground = true;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    motion.roomsOpen = widget.roomsOpen;
    _loadLogo();
  }

  void _loadLogo({bool fallback = false}) {
    stream?.removeListener(listener);
    usingCustom = widget.logo.isNotEmpty && !fallback;
    final ImageProvider provider;
    if (usingCustom) {
      try {
        provider = MemoryImage(base64Decode(widget.logo));
      } on FormatException {
        _loadLogo(fallback: true);
        return;
      }
    } else {
      provider = AssetImage(
        DateTime.now().month == 12
            ? 'assets/holiday.png'
            : 'assets/minimeeting.png',
      );
    }
    stream = ResizeImage(
      provider,
      width: 360,
      height: 360,
      policy: ResizeImagePolicy.fit,
    ).resolve(ImageConfiguration.empty);
    stream!.addListener(listener);
  }

  @override
  void didUpdateWidget(_LobbyLogo oldWidget) {
    super.didUpdateWidget(oldWidget);
    motion.roomsOpen = widget.roomsOpen;
    if (oldWidget.logo != widget.logo) _loadLogo();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    enabled =
        TickerMode.valuesOf(context).enabled &&
        (ModalRoute.isCurrentOf(context) ?? true);
    scroll?.removeListener(_syncPlayback);
    scroll = Scrollable.maybeOf(context)?.position;
    scroll?.addListener(_syncPlayback);
    viewport = MediaQuery.sizeOf(context);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _syncPlayback();
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    foreground = state == AppLifecycleState.resumed;
    _syncPlayback();
  }

  void _syncPlayback() {
    final box = context.findRenderObject() as RenderBox?;
    final onScreen =
        box != null &&
        box.hasSize &&
        (box.localToGlobal(Offset.zero) & box.size).overlaps(
          Offset.zero & viewport,
        );
    if (!foreground || !enabled || !onScreen) {
      timer?.cancel();
      timer = null;
      return;
    }
    // Only the isolated CustomPaint is invalidated, never the join form.
    if (timer != null) return;
    int last = 0;
    timer = Timer.periodic(const Duration(milliseconds: 33), (tick) {
      motion.advance(math.min(.08, .033 * (tick.tick - last)));
      last = tick.tick;
    });
  }

  @override
  void dispose() {
    timer?.cancel();
    scroll?.removeListener(_syncPlayback);
    WidgetsBinding.instance.removeObserver(this);
    stream?.removeListener(listener);
    mark?.dispose();
    motion.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ExcludeSemantics(
    child: MouseRegion(
      key: const ValueKey('lobby-logo'),
      onHover: (event) {
        final size = context.size!;
        motion.target = Offset(
          2 * event.localPosition.dx / size.width - 1,
          2 * event.localPosition.dy / size.height - 1,
        );
        motion.hovered = true;
      },
      onExit: (_) {
        motion.target = Offset.zero;
        motion.hovered = false;
      },
      child: RepaintBoundary(
        child: CustomPaint(
          painter: _LogoPainter(motion, () => mark?.image),
          size: Size.infinite,
        ),
      ),
    ),
  );
}

class _LogoMotion extends ChangeNotifier {
  double time = 0, phase = 0, hover = 0;
  Offset tilt = Offset.zero, target = Offset.zero;
  bool hovered = false, roomsOpen = false, custom = false;

  void refresh() => notifyListeners();

  void advance(double dt) {
    time += dt;
    phase += dt * (roomsOpen ? .52 : .32);
    final ease = 1 - math.exp(-9 * dt);
    tilt += (target - tilt) * ease;
    hover += ((hovered ? 1 : 0) - hover) * ease;
    notifyListeners();
  }
}

/// Project the rounded glass body and raised logo along a shared depth axis.
/// The coordinate system and lighting match the desktop LobbyArt renderer.
class _LogoPainter extends CustomPainter {
  _LogoPainter(this.motion, this.image) : super(repaint: motion);
  final _LogoMotion motion;
  final ui.Image? Function() image;
  static const lime = Color(0xffe4ff92), mint = Color(0xff87ffdf);
  static const degree = math.pi / 180;
  static const edge = LinearGradient(
    begin: Alignment.topLeft,
    end: Alignment.bottomRight,
    colors: [Color(0xffa2f6d6), Color(0xff228d72), Color(0xff095947)],
  );
  static const face = LinearGradient(
    begin: Alignment(-.72, -1),
    end: Alignment(.6, 1),
    colors: [Color(0xfff6ffdc), Color(0xffdaf6a6), Color(0xff7cdcb1)],
  );
  static const rim = LinearGradient(
    begin: Alignment.topLeft,
    end: Alignment(.5, 1),
    colors: [Colors.white, Color(0x89eaffc8), Color(0xffccffef)],
  );
  static final relief = Paint()
    ..colorFilter = const ColorFilter.mode(Color(0xff073d35), BlendMode.srcIn);
  static final texture = Paint()..filterQuality = FilterQuality.medium;

  @override
  void paint(Canvas canvas, Size size) {
    final mark = image();
    if (size.isEmpty || mark == null) return;
    final scale = math.min(size.width / 352, size.height / 216);
    final time = motion.time;
    final bob = math.sin(time * math.pi / 2);
    final intro = math.pow(1 - math.min(1.0, time / .8), 3).toDouble();
    canvas.save();
    canvas.clipRect(Offset.zero & size);
    canvas.translate(size.width / 2, size.height / 2);
    canvas.scale(scale);
    canvas.save();
    canvas.scale(1, .76);
    _glow(canvas, Offset.zero, 139, lime, .23 + motion.hover * .13);
    canvas.restore();
    canvas.save();
    canvas.translate(0, 92);
    canvas.scale(1 + .06 * bob, .15);
    _glow(canvas, Offset.zero, 74, const Color(0xff03251d), .58);
    canvas.restore();
    _rings(canvas, false);
    canvas.save();
    canvas.translate(0, -4 + 4.5 * bob);
    canvas.scale(1 - .33 * intro + .035 * motion.hover);
    canvas.rotate((-5 + 2 * math.sin(time * .83) - 14 * intro) * degree);
    final yaw =
        -.29 +
        .104 * math.sin(time * 1.15) +
        .26 * motion.tilt.dx -
        .54 * intro;
    final pitch = .26 + .055 * math.cos(time) - .26 * motion.tilt.dy;
    final axes = Matrix4.identity()
      ..setEntry(0, 0, math.cos(yaw))
      ..setEntry(0, 1, math.sin(yaw) * math.sin(pitch))
      ..setEntry(1, 1, math.cos(pitch));
    canvas.transform(axes.storage);
    final dx = math.tan(yaw) / math.cos(pitch), dy = -math.tan(pitch);
    canvas.translate(-22 * dx, -22 * dy);
    const bounds = Rect.fromLTRB(-73, -73, 73, 73);
    final body = RRect.fromRectAndRadius(bounds, const Radius.circular(38));
    final surface = Paint()..shader = edge.createShader(bounds);
    for (int z = -22; z < 0; z += 2) {
      canvas.drawRRect(body, surface);
      canvas.translate(2 * dx, 2 * dy);
    }
    canvas.drawRRect(body, surface..shader = face.createShader(bounds));
    canvas.drawRRect(
      body.deflate(1),
      surface
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2
        ..shader = rim.createShader(bounds),
    );
    canvas.drawRRect(
      body.deflate(5),
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = .8
        ..color = const Color(0x88ffffff),
    );
    final src = Rect.fromLTWH(
      0,
      0,
      mark.width.toDouble(),
      mark.height.toDouble(),
    );
    final span =
        (motion.custom ? 114 : 146) / math.max(mark.width, mark.height);
    final dst = Rect.fromCenter(
      center: Offset.zero,
      width: mark.width * span,
      height: mark.height * span,
    );
    for (int i = 0; i < 6; i++) {
      canvas.drawImageRect(mark, src, dst, relief);
      canvas.translate(dx, dy);
    }
    canvas.drawImageRect(mark, src, dst, texture);
    canvas.translate(-6 * dx, -6 * dy);
    final shine = -24 + 81 * math.sin(time * .94) + 29 * motion.tilt.dx;
    canvas.drawRRect(
      body.deflate(2),
      Paint()
        ..shader = ui.Gradient.linear(
          Offset(shine - 43, -14),
          Offset(shine + 43, 14),
          const [Color(0x00ffffff), Color(0x36ffffff), Color(0x00ffffff)],
          const [0, .5, 1],
        ),
    );
    canvas.restore();
    _rings(canvas, true);
    canvas.restore();
  }

  void _rings(Canvas canvas, bool front) {
    for (int i = 0; i < 2; i++) {
      final rx = i == 0 ? 165.0 : 141.0, ry = i == 0 ? 76.0 : 80.0;
      final color = i == 0 ? lime : mint;
      canvas.save();
      canvas.rotate(
        ((i == 0 ? -17 : 19) +
                4 * math.sin(motion.time * .48 + i) +
                motion.tilt.dx * 4) *
            degree,
      );
      canvas.drawArc(
        Rect.fromLTRB(-rx, -ry, rx, ry),
        front ? 0 : math.pi,
        math.pi,
        false,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = front ? 1.05 : .8
          ..color = color.withValues(alpha: front ? .68 : .38),
      );
      for (int j = 0; j < 4; j++) {
        final a =
            (i == 0 ? motion.phase : -motion.phase + .68) + j * math.pi / 2;
        if ((math.sin(a) >= 0) != front) continue;
        final p = Offset(rx * math.cos(a), ry * math.sin(a));
        final r =
            (j.isEven ? 3.6 : 2.4) *
            (1 + .24 * math.sin(a)) *
            (motion.roomsOpen ? 1.18 : 1);
        _glow(canvas, p, r * 4, color, motion.roomsOpen ? .9 : .6);
        canvas.drawCircle(p, r, Paint()..color = color);
        canvas.drawCircle(
          p - Offset(r * .15, r * .15),
          r / 2,
          Paint()..color = Colors.white,
        );
      }
      canvas.restore();
    }
  }

  void _glow(
    Canvas canvas,
    Offset center,
    double radius,
    Color color,
    double opacity,
  ) {
    canvas.drawCircle(
      center,
      radius,
      Paint()
        ..shader = ui.Gradient.radial(center, radius, [
          color.withValues(alpha: opacity),
          color.withValues(alpha: 0),
        ]),
    );
  }

  @override
  bool shouldRepaint(_LogoPainter oldDelegate) => motion != oldDelegate.motion;
}
