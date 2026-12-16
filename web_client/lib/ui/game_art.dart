part of 'meeting_app.dart';

class _GameCanvas extends StatelessWidget {
  final String kind;
  final List<JsonMap> players;
  final int winner;
  final Animation<double>? progress;
  const _GameCanvas({
    required this.kind,
    required this.players,
    required this.winner,
    this.progress,
  });

  @override
  Widget build(BuildContext context) => ClipRRect(
    borderRadius: BorderRadius.circular(20),
    child: ColoredBox(
      color: _tileSurface,
      child: LayoutBuilder(
        builder: (context, box) {
          final art = RepaintBoundary(
            child: CustomPaint(
              size: Size(
                box.maxWidth,
                kind == 'DUCKS'
                    ? math.max(box.maxHeight, players.length * 42.0 + 32)
                    : box.maxHeight,
              ),
              painter: _GameArt(kind, players, winner, progress),
            ),
          );
          return kind == 'DUCKS' ? SingleChildScrollView(child: art) : art;
        },
      ),
    ),
  );
}

class _GameArt extends CustomPainter {
  static const palette = [
    _lime,
    Color(0xff87d6c5),
    Color(0xfff9cd80),
    Color(0xffb6cbef),
  ];
  final String kind;
  final List<JsonMap> players;
  final int winner;
  final Animation<double>? timeline;
  _GameArt(this.kind, this.players, this.winner, this.timeline)
    : super(repaint: timeline);

  @override
  bool shouldRepaint(_GameArt old) =>
      old.kind != kind ||
      old.timeline != timeline ||
      old.winner != winner ||
      old.players != players;

  void label(
    Canvas canvas,
    String name,
    double x,
    double y,
    double width,
    double size, [
    Color color = _ink,
  ]) {
    final text = TextPainter(
      text: TextSpan(
        text: name,
        style: TextStyle(
          color: color,
          fontSize: size,
          fontFamily: 'Noto Sans',
          fontWeight: FontWeight.w700,
        ),
      ),
      maxLines: 1,
      ellipsis: '…',
      textDirection: TextDirection.ltr,
    )..layout(maxWidth: math.max(0, width));
    text.paint(canvas, Offset(x - text.width / 2, y - text.height / 2));
    text.dispose();
  }

  @override
  void paint(Canvas canvas, Size size) {
    if (size.shortestSide < 40) return;
    final progress = timeline?.value.clamp(0.0, 1.0) ?? 0.0;
    final n = players.length;
    final w = size.width, h = size.height;
    final brush = Paint();
    final target = math.max(0, winner);
    final ease = 1 - math.pow(1 - progress, 3);
    if (kind == 'DUCKS') {
      final lane = (h - 32) / n;
      final names = math.min(145.0, w * .27);
      final finish = w - 32;
      for (var i = 0; i < n; i++) {
        final y = 16 + lane * (i + .5);
        canvas.drawRect(
          Rect.fromLTWH(0, y - lane / 2, w, lane),
          brush
            ..color = i.isEven
                ? const Color(0xff175968)
                : const Color(0xff196473),
        );
        label(
          canvas,
          '#${i + 1}  ${players[i]['name']}',
          names / 2,
          y,
          names - 10,
          13,
          Colors.white,
        );
        for (var j = 0; j < 5; j++) {
          final x =
              names + (w - names) * ((j * .2 + i * .13 - progress * 1.6) % 1);
          canvas.drawRRect(
            RRect.fromRectAndRadius(
              Rect.fromLTWH(x, y + 11, 16, 2),
              const Radius.circular(1),
            ),
            brush..color = const Color(0x4074d3e4),
          );
        }
        final phase = i * 2.4 + target;
        final t = progress;
        final distance =
            t * (1 - (i == winner ? 0 : .09 + (i % 5) * .027) * t * t) +
            .061 * math.sin(phase + 12 * t) * math.sin(math.pi * t);
        final x = names + 22 + (finish - names - 40) * distance;
        canvas.save();
        canvas.translate(x, y + 2 * math.sin(phase + 26 * t));
        canvas.drawOval(
          Rect.fromCenter(center: const Offset(-4, 5), width: 28, height: 17),
          brush..color = const Color(0xffffd472),
        );
        canvas.drawCircle(const Offset(6, -4), 9, brush);
        canvas.drawOval(
          Rect.fromCenter(center: const Offset(16, -3), width: 8, height: 5),
          brush..color = const Color(0xffff8d48),
        );
        canvas.drawCircle(const Offset(9, -6), 1.8, brush..color = _ink);
        canvas.drawOval(
          Rect.fromCenter(center: const Offset(-6, 5), width: 15, height: 9),
          brush..color = palette[i % 4],
        );
        canvas.restore();
      }
      for (var i = 0; i < (h - 32) / 8; i++) {
        canvas.drawRect(
          Rect.fromLTWH(finish + 3 + (i % 2) * 7, 16 + i * 8, 7, 8),
          brush..color = Colors.white,
        );
      }
      return;
    }
    canvas.translate(w / 2, h / 2);
    if (kind == 'ROULETTE') {
      final step = math.min(w * .57, 186.0);
      final position = (math.max(12 ~/ n, 1) * n + target) * ease;
      final side = (w / step / 2).ceil() + 1;
      for (var j = position.floor() - side; j <= position.floor() + side; j++) {
        final i = j % n;
        final x = (j - position) * step;
        final center = j == position.round();
        final rect = Rect.fromCenter(
          center: Offset(x, 0),
          width: step - 10,
          height: center ? 122 : 96,
        );
        canvas.drawRRect(
          RRect.fromRectAndRadius(rect, const Radius.circular(16)),
          brush..color = center ? _lime : const Color(0xff386256),
        );
        final color = center ? _ink : Colors.white;
        label(canvas, '#${i + 1}', x, -15, step - 20, 13, color);
        label(canvas, players[i]['name'], x, 12, step - 24, 17, color);
      }
      pointer(canvas, -78);
      return;
    }
    final r = size.shortestSide * .407;
    final step = math.pi * 2 / n;
    canvas.drawCircle(
      Offset.zero,
      r + 9,
      brush..color = const Color(0xff416359),
    );
    canvas.save();
    final rotation = -math.pi / 2 + (10 * math.pi - target * step) * ease;
    canvas.rotate(rotation);
    for (var i = 0; i < n; i++) {
      canvas.drawArc(
        Rect.fromCircle(center: Offset.zero, radius: r),
        -step / 2,
        step,
        true,
        brush..color = palette[i % 4],
      );
      canvas.drawLine(
        Offset.zero,
        Offset(r * math.cos(-step / 2), r * math.sin(-step / 2)),
        brush..color = _tileSurface,
      );
      canvas.save();
      canvas.translate(.64 * r, 0);
      if (n <= 6) {
        canvas.rotate(-rotation - i * step);
      } else if (math.cos(rotation + i * step) < 0) {
        canvas.rotate(math.pi);
      }
      label(
        canvas,
        n > 18 ? '#${i + 1}' : players[i]['name'],
        0,
        0,
        r * .63,
        math.min(17.0, math.max(9.0, 3 * r / n)),
      );
      canvas.restore();
      canvas.rotate(step);
    }
    canvas.restore();
    canvas.drawCircle(Offset.zero, r * .19, brush..color = _tileSurface);
    canvas.drawCircle(Offset.zero, r * .09, brush..color = _lime);
    pointer(canvas, -r - 16);
  }

  void pointer(Canvas canvas, double y) => canvas.drawPath(
    Path()
      ..moveTo(-13, y)
      ..lineTo(13, y)
      ..lineTo(0, y + 23)
      ..close(),
    Paint()..color = Colors.white,
  );
}
