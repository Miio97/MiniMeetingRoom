part of 'meeting_app.dart';

Future<bool> _confirmAudio(BuildContext context, String title) async =>
    await showDialog<bool>(
      context: context,
      builder: (d) => AlertDialog(
        title: Text(title),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(d, false),
            child: const Text('Hủy'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(d, true),
            child: const Text('Đồng ý'),
          ),
        ],
      ),
    ) ??
    false;

void _listenBack(BuildContext context, AppController app, {int? from}) =>
    app.perform(
      () => app.catchUp.listen(
        () => _confirmAudio(context, 'Tắt micro để nghe bù?'),
        from: from,
      ),
    );

Widget _catchUpButton(
  BuildContext parent,
  AppController app,
) => OutlinedButton.icon(
  icon: const Icon(Icons.headphones),
  label: const Text('Nghe bù'),
  onPressed: () => showDialog<void>(
    context: parent,
    builder: (dialog) => ListenableBuilder(
      listenable: app,
      builder: (context, child) {
        final c = app.catchUp;
        return AlertDialog(
          title: const Text('Nghe bù'),
          content: SizedBox(
            width: 410,
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    title: const Text('Cho phép cả phòng nghe bù'),
                    value: c.allowed,
                    onChanged: app.host && !app.busy && !app.recovering
                        ? (v) => app.perform(() => c.grant(v))
                        : null,
                  ),
                  const Text(
                    'Giữ tối đa 10 phút âm thanh của người khác và âm thanh chia sẻ trong RAM trên máy này. Phần cũ sẽ bị ghi đè. Rời phòng hoặc thu hồi quyền sẽ xóa dữ liệu.',
                  ),
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    title: const Text('Tự lưu khi chuyển sang tab khác'),
                    value: c.automatic,
                    onChanged: c.setAuto,
                  ),
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    title: const Text('Ưu tiên phòng này khi quá tải'),
                    value: c.priority,
                    onChanged: c.allowed ? c.prioritize : null,
                  ),
                  if (c.suspended)
                    const Text(
                      'Bấm vào trang để trình duyệt cho phép xử lý âm thanh.',
                    ),
                  if (c.gap) const Text('Có khoảng âm thanh bị gián đoạn.'),
                  Wrap(
                    spacing: 8,
                    runSpacing: 6,
                    children: [
                      FilledButton(
                        onPressed: c.allowed ? c.toggle : null,
                        child: Text(
                          c.manual ? 'Dừng lưu tạm' : 'Bắt đầu lưu tạm',
                        ),
                      ),
                      OutlinedButton(
                        onPressed: c.available && !app.busy
                            ? () {
                                Navigator.pop(dialog);
                                _listenBack(parent, app, from: c.first);
                              }
                            : null,
                        child: const Text('Nghe từ đầu'),
                      ),
                      TextButton(
                        onPressed: c.available || c.capturing
                            ? () => c.clear()
                            : null,
                        child: const Text('Xóa ngay'),
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(dialog),
              child: const Text('Xong'),
            ),
          ],
        );
      },
    ),
  ),
);

String _catchTime(int millis) {
  final s = math.max(0, millis ~/ 1000);
  return "${s ~/ 60}:${(s % 60).toString().padLeft(2, '0')}";
}

class _CatchUpBar extends StatefulWidget {
  const _CatchUpBar(this.app);
  final AppController app;
  @override
  State<_CatchUpBar> createState() => _CatchUpBarState();
}

class _CatchUpBarState extends State<_CatchUpBar> {
  double? dragging;

  @override
  Widget build(BuildContext context) {
    final app = widget.app, c = app.catchUp;
    if (!c.showBar) {
      return const SizedBox.shrink();
    }
    final span = math.max(1, c.end - c.first).toDouble();
    final lag = _catchTime(c.lag);
    return Material(
      color: _elevated(context),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (c.listening && c.available)
            Slider(
              max: span,
              value: ((dragging ?? c.cursor.toDouble()) - c.first).clamp(
                0.0,
                span,
              ),
              onChanged: (v) => setState(() => dragging = v + c.first),
              onChangeEnd: (v) {
                dragging = null;
                c.seek(c.first + v.round());
              },
            ),
          SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: Row(
              children: [
                const SizedBox(width: 10),
                if (c.lag >= 570000) const Text('Chỉ giữ 10 phút · '),
                if (c.gap || c.suspended)
                  Tooltip(
                    message: c.suspended
                        ? 'Bấm vào trang để bật âm thanh'
                        : 'Có đoạn bị gián đoạn',
                    child: const Icon(Icons.warning_amber),
                  ),
                Text(
                  c.listening
                      ? 'Chậm $lag'
                      : c.returning
                      ? 'Đã bỏ lỡ $lag'
                      : 'Lưu tạm $lag',
                ),
                if (!c.listening)
                  TextButton(
                    onPressed: c.available && !app.busy
                        ? () => _listenBack(context, app)
                        : null,
                    child: const Text('Nghe bù'),
                  ),
                if (c.listening) ...[
                  IconButton(
                    tooltip: 'Lùi 10 giây',
                    icon: const Icon(Icons.replay_10),
                    onPressed: () => c.seek(c.cursor - 10000),
                  ),
                  IconButton(
                    tooltip: c.paused ? 'Tiếp tục' : 'Tạm dừng',
                    icon: Icon(c.paused ? Icons.play_arrow : Icons.pause),
                    onPressed: c.pause,
                  ),
                  IconButton(
                    tooltip: 'Tiến 10 giây',
                    icon: const Icon(Icons.forward_10),
                    onPressed: () => c.seek(c.cursor + 10000),
                  ),
                  DropdownButton<double>(
                    value: c.speed,
                    items: [
                      for (final s in const <double>[1, 1.25, 1.5, 2, 2.5, 3])
                        DropdownMenuItem(value: s, child: Text('$s×')),
                    ],
                    onChanged: (v) {
                      if (v != null) {
                        c.speed = v;
                        if (!c.paused) c.seek(c.cursor);
                        setState(() {});
                      }
                    },
                  ),
                  IconButton(
                    tooltip: 'Rút ngắn khoảng lặng',
                    isSelected: c.trim,
                    icon: const Icon(Icons.fast_forward),
                    onPressed: () {
                      c.trim = !c.trim;
                      if (!c.paused) c.seek(c.cursor);
                      setState(() {});
                    },
                  ),
                  SizedBox(
                    width: 105,
                    child: Slider(
                      value: c.volume,
                      onChanged: (v) => setState(() => c.volume = v),
                    ),
                  ),
                ],
                if (c.available && c.marks.isNotEmpty)
                  PopupMenuButton<int>(
                    tooltip: 'Mốc đã lưu',
                    onSelected: (v) =>
                        _listenBack(context, app, from: v - 10000),
                    itemBuilder: (_) => [
                      for (final m in c.marks.reversed)
                        PopupMenuItem(
                          value: m.time,
                          child: Text(
                            '${m.label} · -${_catchTime(c.end - m.time)}',
                          ),
                        ),
                    ],
                    child: Text('  Mốc (${c.marks.length})  '),
                  ),
                if (c.listening || c.returning)
                  TextButton(
                    onPressed: c.live,
                    child: const Text('Về trực tiếp'),
                  )
                else
                  TextButton(
                    onPressed: c.toggle,
                    child: const Text('Dừng lưu'),
                  ),
                const SizedBox(width: 10),
              ],
            ),
          ),
        ],
      ),
    );
  }
}
