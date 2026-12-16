part of 'meeting_app.dart';

/// Coordinates use the actual video frame, not the surrounding letterbox.
class _ScreenInkPainter extends CustomPainter {
  const _ScreenInkPainter(this.ink);
  final List<JsonMap> ink;

  @override
  void paint(Canvas canvas, Size size) {
    canvas.save();
    canvas.clipRect(Offset.zero & size);
    for (final s in ink) {
      final raw = s['pts'];
      if (raw is! List || s['eraser'] == true) continue;
      final points = <Offset>[
        for (var i = 0; i + 1 < raw.length; i += 2)
          if (raw[i] is num && raw[i + 1] is num)
            Offset(
              (raw[i] as num) * size.width,
              (raw[i + 1] as num) * size.height,
            ),
      ];
      if (points.isEmpty) continue;
      final color = (s['color'] as String?)?.replaceFirst('#', '') ?? '';
      final width = math.max(
        1.0,
        (s['width'] as num? ?? 4) * size.width / 1920,
      );
      final paint = Paint()
        ..color = Color(
          int.tryParse(color, radix: 16) == null
              ? 0xffff5d5d
              : 0xff000000 | int.parse(color, radix: 16),
        )
        ..strokeWidth = width
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round
        ..style = s['fill'] == true ? PaintingStyle.fill : PaintingStyle.stroke;
      final a = points.first, b = points.last;
      switch (s['kind']) {
        case 'TEXT':
          final tp = TextPainter(
            textDirection: TextDirection.ltr,
            text: TextSpan(
              text: s['text'] as String? ?? '',
              style: TextStyle(
                color: paint.color,
                fontSize: math.max(10.0, width),
                height: 1.25,
              ),
            ),
          )..layout(maxWidth: math.max(1.0, size.width - a.dx));
          tp.paint(
            canvas,
            a -
                Offset(
                  0,
                  tp.computeDistanceToActualBaseline(TextBaseline.alphabetic),
                ),
          );
          tp.dispose();
        case 'RECT':
          if (points.length > 1) canvas.drawRect(Rect.fromPoints(a, b), paint);
        case 'ELLIPSE':
          if (points.length > 1) canvas.drawOval(Rect.fromPoints(a, b), paint);
        case 'LINE' || 'ARROW':
          if (points.length > 1) {
            canvas.drawLine(a, b, paint);
            if (s['kind'] == 'ARROW' && a != b) {
              final angle = math.atan2(b.dy - a.dy, b.dx - a.dx);
              final length = math.max(10.0, width * 3);
              for (final tip in [angle - math.pi / 6, angle + math.pi / 6]) {
                canvas.drawLine(
                  b,
                  b - Offset(math.cos(tip), math.sin(tip)) * length,
                  paint,
                );
              }
            }
          }
        case 'PEN' || null:
          if (points.length == 1) {
            canvas.drawCircle(a, width / 2, paint..style = PaintingStyle.fill);
          } else {
            final path = Path()..moveTo(a.dx, a.dy);
            for (final p in points.skip(1)) {
              path.lineTo(p.dx, p.dy);
            }
            canvas.drawPath(path, paint);
          }
      }
    }
    canvas.restore();
  }

  @override
  bool shouldRepaint(_ScreenInkPainter old) => !identical(ink, old.ink);
}
