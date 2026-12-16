part of 'meeting_app.dart';

class _QuickSchedule extends StatefulWidget {
  const _QuickSchedule({
    required this.app,
    required this.day,
    required this.saved,
  });
  final AppController app;
  final DateTime day;
  final VoidCallback saved;
  @override
  State<_QuickSchedule> createState() => _QuickScheduleState();
}

class _QuickScheduleState extends State<_QuickSchedule> {
  final title = TextEditingController();
  final pin = TextEditingController();
  bool requirePin = false;
  _RoomType type = _RoomType.meeting;
  DateTime? chosen;
  bool busy = false;
  String? error;

  @override
  void didUpdateWidget(_QuickSchedule oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.day != oldWidget.day) {
      final previous = chosen;
      if (previous != null) {
        chosen = previous.add(widget.day.difference(oldWidget.day));
      }
      error = null;
    }
  }

  @override
  void dispose() {
    pin.dispose();
    title.dispose();
    super.dispose();
  }

  Future<void> add(DateTime start) async {
    final name = title.text.trim();
    if (busy || name.isEmpty) return;
    if (requirePin && !RegExp(r'^[0-9]{4,6}$').hasMatch(pin.text)) {
      setState(() => error = 'PIN phải gồm 4–6 chữ số.');
      return;
    }
    setState(() {
      busy = true;
      error = null;
    });
    final app = widget.app;
    try {
      await app.bookSchedule(
        name,
        start.toIso8601String().replaceFirst('.000Z', 'Z'),
        roomType: type.code,
        pin: requirePin ? pin.text : '',
      );
      if (!mounted) return;
      title.clear();
      pin.clear();
      requirePin = false;
      widget.saved();
      app.success(
        'Đã đặt lịch $name · ${_scheduleClock(start.toIso8601String())}',
      );
    } catch (e) {
      if (mounted) setState(() => error = app.describe(e));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    // The selected day is UTC midnight on the Vietnamese civil calendar.
    final midnight = widget.day.subtract(const Duration(hours: 7));
    final earliest = DateTime.now().toUtc().add(const Duration(minutes: 15));
    final slots = List.generate(
      96,
      (i) => midnight.add(Duration(minutes: 15 * i)),
    ).where((s) => !s.isBefore(earliest)).toList();
    if (slots.isEmpty) return const Text('Ngày này đã hết khung giờ đặt lịch.');
    final time = slots.contains(chosen)
        ? chosen!
        : slots.firstWhere(
            (v) => v.difference(midnight).inHours >= 9,
            orElse: () => slots.first,
          );
    final ready = title.text.trim().isNotEmpty && !busy;
    final scheme = Theme.of(context).colorScheme;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        IntrinsicHeight(
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Expanded(
                child: TextField(
                  key: const ValueKey('quick-title'),
                  controller: title,
                  maxLength: 100,
                  enabled: !busy,
                  textInputAction: TextInputAction.done,
                  onChanged: (_) => setState(() => error = null),
                  onSubmitted: (_) => add(time),
                  decoration: const InputDecoration(
                    hintText: 'Tên cuộc họp',
                    isDense: true,
                    counterText: '',
                    contentPadding: EdgeInsets.symmetric(
                      horizontal: 11,
                      vertical: 12,
                    ),
                  ),
                ),
              ),
              const SizedBox(width: 6),
              SizedBox(
                width: 92,
                child: InputDecorator(
                  decoration: const InputDecoration(
                    isDense: true,
                    contentPadding: EdgeInsets.symmetric(
                      horizontal: 9,
                      vertical: 10,
                    ),
                  ),
                  child: DropdownButtonHideUnderline(
                    child: DropdownButton<DateTime>(
                      isDense: true,
                      isExpanded: true,
                      menuMaxHeight: 280,
                      icon: const Icon(Icons.schedule, size: 16),
                      value: time,
                      items: [
                        for (final t in slots)
                          DropdownMenuItem(
                            value: t,
                            child: Text(
                              _scheduleClock(t.toIso8601String()),
                              style: const TextStyle(fontSize: 13.5),
                            ),
                          ),
                      ],
                      onChanged: busy
                          ? null
                          : (v) => setState(() {
                              chosen = v;
                              error = null;
                            }),
                    ),
                  ),
                ),
              ),
              const SizedBox(width: 6),
              Tooltip(
                message: 'Yêu cầu PIN',
                child: InkWell(
                  key: const ValueKey('quick-require-pin'),
                  borderRadius: BorderRadius.circular(12),
                  onTap: busy
                      ? null
                      : () => setState(() {
                          requirePin = !requirePin;
                          if (!requirePin) pin.clear();
                          error = null;
                        }),
                  child: Container(
                    padding: const EdgeInsets.symmetric(horizontal: 10),
                    decoration: BoxDecoration(
                      color: requirePin
                          ? scheme.primary.withValues(alpha: 0.12)
                          : (Theme.of(context).brightness == Brightness.dark
                                ? const Color(0xff15271f)
                                : const Color(0xfffafbf8)),
                      borderRadius: BorderRadius.circular(12),
                      border: Border.all(
                        color: requirePin ? scheme.primary : scheme.outline,
                        width: requirePin ? 1.5 : 1,
                      ),
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          requirePin ? Icons.lock : Icons.lock_open_outlined,
                          size: 15,
                          color: requirePin ? scheme.primary : scheme.onSurface,
                        ),
                        const SizedBox(width: 4),
                        Text(
                          'PIN',
                          style: TextStyle(
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                            color: requirePin
                                ? scheme.primary
                                : scheme.onSurface,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
        if (requirePin) ...[
          const SizedBox(height: 8),
          TextField(
            key: const ValueKey('quick-pin'),
            controller: pin,
            enabled: !busy,
            obscureText: true,
            keyboardType: TextInputType.number,
            inputFormatters: [FilteringTextInputFormatter.digitsOnly],
            maxLength: 6,
            onChanged: (_) => setState(() => error = null),
            onSubmitted: (_) => add(time),
            decoration: const InputDecoration(
              labelText: 'PIN 4–6 chữ số',
              counterText: '',
              isDense: true,
              contentPadding: EdgeInsets.symmetric(
                horizontal: 11,
                vertical: 11,
              ),
            ),
          ),
        ],
        const SizedBox(height: 12),
        _TypePicker(type, busy ? null : (v) => setState(() => type = v)),
        if (error != null) ...[
          const SizedBox(height: 6),
          Text(
            error!,
            style: TextStyle(color: Theme.of(context).colorScheme.error),
          ),
        ],
        const SizedBox(height: 8),
        FilledButton.icon(
          key: const ValueKey('quick-add'),
          onPressed: ready ? () => add(time) : null,
          icon: const Icon(Icons.add, size: 17),
          label: Text(busy ? 'Đang lưu' : 'Thêm'),
          style: FilledButton.styleFrom(
            shape: const StadiumBorder(),
            minimumSize: const Size(100, 42),
          ),
        ),
      ],
    );
  }
}
