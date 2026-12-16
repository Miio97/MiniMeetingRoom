part of 'meeting_app.dart';

/// A short, occasional motion lets the illustration rest between gusts.
class _IdleMotion extends StatefulWidget {
  const _IdleMotion({required this.builder, this.bamboo = false});
  final bool bamboo;
  final Widget Function(Animation<double> motion) builder;

  @override
  State<_IdleMotion> createState() => _IdleMotionState();
}

class _IdleMotionState extends State<_IdleMotion>
    with SingleTickerProviderStateMixin {
  late final motion = AnimationController(
    vsync: this,
    animationBehavior: AnimationBehavior.preserve,
    duration: Duration(milliseconds: widget.bamboo ? 3000 : 1800),
  );
  Timer? timer;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (TickerMode.valuesOf(context).enabled) {
      if (timer != null) return;
      motion.forward(from: 0);
      timer = Timer.periodic(
        const Duration(seconds: 4),
        (_) => motion.forward(from: 0),
      );
    } else {
      timer?.cancel();
      timer = null;
      motion.reset();
    }
  }

  @override
  void dispose() {
    timer?.cancel();
    motion.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) =>
      IgnorePointer(child: RepaintBoundary(child: widget.builder(motion)));
}

class _Panda extends StatelessWidget {
  const _Panda({
    required this.gaze,
    required this.lookingDown,
    required this.cover,
    required this.failures,
    required this.smiling,
  });
  final ValueNotifier<Offset> gaze;
  final bool lookingDown, smiling;
  final double cover;
  final int failures;

  @override
  Widget build(BuildContext context) {
    final still = MediaQuery.disableAnimationsOf(context);
    return _IdleMotion(
      builder: (motion) => TweenAnimationBuilder<double>(
        duration: still ? Duration.zero : const Duration(milliseconds: 280),
        tween: Tween(end: cover),
        curve: Curves.easeInOut,
        builder: (context, hands, _) => TweenAnimationBuilder<double>(
          key: ValueKey(failures),
          duration: still ? Duration.zero : const Duration(milliseconds: 420),
          tween: Tween(begin: failures == 0 ? 1 : 0, end: 1),
          builder: (context, response, _) => CustomPaint(
            key: const ValueKey('login-panda'),
            painter: _PandaPainter(
              motion,
              gaze,
              lookingDown,
              hands,
              response,
              smiling,
            ),
          ),
        ),
      ),
    );
  }
}

class _PandaPainter extends CustomPainter {
  _PandaPainter(
    this.motion,
    this.gaze,
    this.down,
    this.hands,
    this.response,
    this.smiling,
  ) : super(repaint: Listenable.merge([motion, gaze]));
  final Animation<double> motion;
  final ValueNotifier<Offset> gaze;
  final double hands, response;
  final bool down, smiling;

  @override
  void paint(Canvas canvas, Size size) {
    canvas.scale(size.width / 144, size.height / 118);
    final breath = math.pow(math.sin(math.pi * motion.value), 2).toDouble();
    final blink = (1 - (motion.value - .41).abs() * 17).clamp(0.0, 1.0);
    final direction = down ? const Offset(0, 1) : gaze.value;
    canvas.translate(72 + 5 * math.sin(4 * math.pi * response), 0);
    const ink = Color(0xff202c2b);
    const pad = Color(0xff475453);
    final brush = Paint();
    void oval(double x, double y, double rx, double ry, Color color) {
      canvas.drawOval(
        Rect.fromCenter(center: Offset(x, y), width: rx * 2, height: ry * 2),
        brush..color = color,
      );
    }

    final line = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeWidth = 2.2
      ..color = ink;
    canvas.save();
    canvas.translate(direction.dx * 2, -breath * 2.4 + direction.dy * 1.6);
    for (final side in [-1.0, 1.0]) {
      oval(side * 40, 28, 19, 19, ink);
      oval(side * 40, 29, 11, 11, pad);
    }
    final head = Path()
      ..moveTo(0, 10)
      ..cubicTo(35, 10, 56, 34, 56, 70)
      ..cubicTo(56, 100, 32, 110, 0, 110)
      ..cubicTo(-32, 110, -56, 100, -56, 70)
      ..cubicTo(-56, 34, -35, 10, 0, 10)
      ..close();
    canvas.drawShadow(head, const Color(0x600c3721), 5, false);
    canvas.drawPath(
      head,
      Paint()
        ..shader = const LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Colors.white, Color(0xfffcfcfa), Color(0xffe2ebe6)],
          stops: [0, .65, 1],
        ).createShader(head.getBounds()),
    );
    canvas.drawPath(
      head,
      Paint()
        ..style = PaintingStyle.stroke
        ..color = const Color(0xffdbe5df)
        ..strokeWidth = 1.6,
    );
    for (final side in [-1.0, 1.0]) {
      canvas.save();
      canvas.translate(side * 23, 58);
      canvas.rotate(-side * .56);
      oval(0, 0, 13.5, 17, ink);
      canvas.restore();
      oval(side * 40, 75, 7, 3.6, const Color(0xffffb9aa));
      canvas.drawPath(
        Path()
          ..moveTo(side * 13, 36)
          ..quadraticBezierTo(side * 18, 31, side * 24, 34),
        line,
      );
      canvas.save();
      canvas.translate(side * 21, 56);
      canvas.scale(1.0, 1 - .94 * blink);
      oval(0, 0, 8.6, 9.2, Colors.white);
      final pupil = direction * 2.7;
      oval(pupil.dx, pupil.dy, 6, 6.4, const Color(0xff13201d));
      oval(pupil.dx - 2, pupil.dy - 2.4, 2.2, 2.2, Colors.white);
      oval(pupil.dx + 2.6, pupil.dy + 1.8, .9, .9, Colors.white);
      canvas.restore();
    }
    oval(0, 72, 7.4, 4.9, ink);
    oval(-1, 70, 2.8, 1.2, const Color(0xff85938f));
    canvas.drawPath(
      Path()
        ..moveTo(-7, 81)
        ..quadraticBezierTo(0, smiling ? 94 : 88, 7, 81),
      line,
    );
    canvas.restore();
    for (final side in [-1.0, 1.0]) {
      canvas.save();
      canvas.translate(side * (40 - 17 * hands), 99 - 43 * hands);
      canvas.rotate(side * (.19 + hands * .28));
      oval(0, 0, 16.8, 19, ink);
      oval(0, 3, 9, 7.5, pad);
      for (final x in [-8.0, 0.0, 8.0]) {
        oval(x, x == 0 ? -10 : -7, 3.2, 3.7, pad);
      }
      canvas.restore();
    }
  }

  @override
  bool shouldRepaint(_PandaPainter old) =>
      old.hands != hands ||
      old.down != down ||
      old.response != response ||
      old.smiling != smiling ||
      old.gaze != gaze ||
      old.motion != motion;
}

class _BambooForest extends StatelessWidget {
  const _BambooForest({required this.dark});
  final bool dark;
  @override
  Widget build(BuildContext context) => ColoredBox(
    color: dark ? const Color(0xff101f1a) : Colors.white,
    child: _IdleMotion(
      bamboo: true,
      builder: (motion) => CustomPaint(
        key: const ValueKey('login-bamboo'),
        painter: _ForestPainter(dark, motion),
      ),
    ),
  );
}

class _ForestPainter extends CustomPainter {
  _ForestPainter(this.dark, this.motion) : super(repaint: motion);
  final bool dark;
  final Animation<double> motion;

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width, h = size.height;
    final compact = w < _Layout.split;
    final scale = math.min(w / (compact ? 950 : 1420), h / 820);
    final wind = .085 * math.sin(2 * math.pi * motion.value);
    final mint = dark ? const Color(0xff1b382c) : const Color(0xffedf9ec);
    final mid = dark ? const Color(0xff27543d) : const Color(0xffb9eab2);
    final deep = dark ? const Color(0xff143f30) : const Color(0xff15803d);
    final ink = dark ? const Color(0xff367555) : const Color(0xff14532d);
    final light = dark ? const Color(0xff5a9564) : const Color(0xff63bb62);
    canvas.clipRect(Offset.zero & size);

    // Local coordinates run from the corner into the page.
    void corner(double x, double y, double sx, double sy) {
      canvas.save();
      canvas.translate(x, y);
      canvas.scale(sx * scale, sy * scale);
      final bank = Path()
        ..moveTo(-4, -4)
        ..lineTo(470, -4)
        ..cubicTo(315, 19, 349, 78, 217, 85)
        ..cubicTo(54, 94, 126, 268, -4, 344)
        ..close();
      for (final layer in [(1.0, mint), (.81, mid), (.62, deep)]) {
        canvas.save();
        canvas.scale(layer.$1);
        canvas.drawPath(bank, Paint()..color = layer.$2);
        canvas.restore();
      }
      canvas.restore();
    }

    // Pull the grove out toward the edge as the form approaches it.
    final margin = w / 2 - math.min(w, 1120) / 4 - 192;
    final inset = compact ? 0.0 : math.min(0.0, margin - 200 * scale);
    final top = compact ? math.min(1.0, math.max(.48, (h - 480) / 340)) : 1.0;
    corner(w, 0, compact ? -.8 : -1.15, top);
    corner(inset, h, compact ? .65 : .93, -.94);
    corner(w, h, compact ? -.36 : -.76, -.61);

    void spray(double x, double y, double angle, double length, Color color) {
      canvas.save();
      canvas.translate(x, y);
      canvas.rotate(angle + wind);
      canvas.scale(length / 100);
      final paint = Paint()..color = color;
      canvas.drawPath(
        Path()
          ..moveTo(0, 0)
          ..quadraticBezierTo(55, -12, 104, 6)
          ..quadraticBezierTo(52, -9, 0, 3)
          ..close(),
        paint,
      );
      for (final leaf in [
        (18.0, -.93, 55.0),
        (31.0, .69, 60.0),
        (47.0, -.58, 58.0),
        (61.0, .58, 66.0),
        (79.0, -.29, 56.0),
        (91.0, .2, 59.0),
      ]) {
        canvas.save();
        canvas.translate(leaf.$1, leaf.$1 > 75 ? 0 : -3);
        canvas.rotate(leaf.$2 + wind);
        final l = leaf.$3;
        canvas.drawPath(
          Path()
            ..moveTo(0, 0)
            ..quadraticBezierTo(l * .45, -14, l, 6)
            ..quadraticBezierTo(l * .46, 7, 0, 0)
            ..close(),
          paint,
        );
        canvas.restore();
      }
      canvas.restore();
    }

    void grove(double x, double y, double sx, double sy) {
      canvas.save();
      canvas.translate(x, y);
      canvas.scale(sx * scale, sy * scale);
      for (final stem in [
        (128.0, -.07, 13.0, light),
        (25.0, .18, 22.0, ink),
        (91.0, .21, 15.0, deep),
      ]) {
        canvas.save();
        canvas.translate(stem.$1, 10);
        canvas.rotate(stem.$2);
        final width = stem.$3;
        final paint = Paint()..color = stem.$4;
        for (var i = 0; i < 4; i++) {
          final top = -90.0 * (i + 1);
          canvas.drawRRect(
            RRect.fromRectAndRadius(
              Rect.fromLTWH(0, top, width, 89),
              const Radius.circular(4),
            ),
            paint,
          );
          canvas.drawRect(
            Rect.fromLTWH(width * .65, top + 3, width * .15, 82),
            Paint()..color = const Color(0x30edffbd),
          );
          canvas.drawRRect(
            RRect.fromRectAndRadius(
              Rect.fromLTWH(-1.5, top, width + 3, 4),
              const Radius.circular(2),
            ),
            paint,
          );
        }
        canvas.restore();
      }
      spray(55, -257, -.58, 100, ink);
      spray(58, -251, .24, 77, deep);
      spray(133, -165, -.49, 94, ink);
      spray(129, -163, .43, 100, light);
      spray(100, -78, .06, 135, ink);
      spray(41, -87, -1.16, 71, light);
      canvas.restore();
    }

    // Fade each grove completely before the tips of the stalks.
    void edge(double x, double y, double sx, double sy) {
      final origin = Offset(x, y);
      final end = Offset(x, y - 342 * sy * scale);
      final bounds = Rect.fromPoints(
        origin,
        Offset(x + 340 * sx * scale, y - 380 * sy * scale),
      );
      canvas.saveLayer(bounds, Paint());
      grove(x, y, sx, sy);
      canvas.drawRect(
        bounds,
        Paint()
          ..blendMode = BlendMode.dstIn
          ..shader = ui.Gradient.linear(
            origin,
            end,
            [Colors.white, Colors.white, Colors.transparent],
            [0, .61, 1],
          ),
      );
      canvas.restore();
    }

    edge(inset, h, compact ? .49 : .92, compact ? .59 : 1);
    edge(w, 0, -(compact ? .67 : 1.18), -top);
    canvas.save();
    canvas.translate(w, h);
    canvas.scale(-scale, scale);
    spray(0, -13, -.83, compact ? 65 : 122, ink);
    spray(0, -7, -.19, compact ? 85 : 145, light);
    canvas.restore();

    // Keep scrolling text legible where the phone layout shares the corners.
    if (compact && h < 800) {
      final surface = dark ? const Color(0xff101f1a) : Colors.white;
      final veil = surface.withValues(alpha: .92);
      final clear = surface.withValues(alpha: 0);
      canvas.drawRect(
        Offset.zero & size,
        Paint()
          ..shader = ui.Gradient.linear(
            const Offset(0, 48),
            Offset(0, math.max(80, h)),
            [clear, veil, veil, clear],
            [0, .12, .91, 1],
          ),
      );
    }
  }

  @override
  bool shouldRepaint(_ForestPainter old) =>
      old.dark != dark || old.motion != motion;
}
