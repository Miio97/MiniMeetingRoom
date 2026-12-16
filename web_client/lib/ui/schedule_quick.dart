part of 'meeting_app.dart';

class _QuickSchedule extends StatefulWidget {
  const _QuickSchedule({
    required this.app,
    required this.day,
    required this.saved,
    this.editing,
    this.onCancelEdit,
  });
  final AppController app;
  final DateTime day;
  final VoidCallback saved;
  final JsonMap? editing;
  final VoidCallback? onCancelEdit;
  @override
  State<_QuickSchedule> createState() => _QuickScheduleState();
}

class _QuickScheduleState extends State<_QuickSchedule> {
  final title = TextEditingController();
  final titleFocus = FocusNode();
  bool requirePin = true;
  _RoomType type = _RoomType.meeting;
  DateTime? chosen;
  bool busy = false;
  String? error;

  @override
  void initState() {
    super.initState();
    if (widget.editing != null) _loadEditing(widget.editing!);
  }

  void _loadEditing(JsonMap m) {
    title.text = m['title'] as String? ?? '';
    type = _RoomType.of(widget.app, m);
    requirePin = m['hasPin'] == true;
    chosen = DateTime.tryParse(m['startsAt'] as String? ?? '')?.toUtc();
    error = null;
  }

  void _resetForm() {
    title.clear();
    requirePin = true;
    type = _RoomType.meeting;
    chosen = null;
    error = null;
  }

  @override
  void didUpdateWidget(_QuickSchedule oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.editing != oldWidget.editing) {
      if (widget.editing != null) {
        _loadEditing(widget.editing!);
        titleFocus.requestFocus();
      } else if (oldWidget.editing != null) {
        _resetForm();
      }
      return;
    }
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
    titleFocus.dispose();
    title.dispose();
    super.dispose();
  }

  Future<void> add(DateTime start) async {
    final name = title.text.trim();
    if (busy || name.isEmpty) return;
    setState(() {
      busy = true;
      error = null;
    });
    final app = widget.app;
    final iso = start.toIso8601String().replaceFirst('.000Z', 'Z');
    final target = widget.editing;
    try {
      if (target != null) {
        await app.changeSchedule(
          target['joinCode'] as String,
          title: name,
          start: iso,
          roomType: type.code,
        );
      } else {
        await app.bookSchedule(
          name,
          iso,
          roomType: type.code,
          requirePin: requirePin,
        );
      }
      if (!mounted) return;
      _resetForm();
      widget.saved();
      app.success(
        target != null
            ? 'Đã cập nhật lịch $name · ${_scheduleClock(iso)}'
            : 'Đã đặt lịch $name · ${_scheduleClock(iso)}',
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
    final isEditing = widget.editing != null;
    final ready = title.text.trim().isNotEmpty && !busy;
    final scheme = Theme.of(context).colorScheme;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (isEditing)
          Padding(
            padding: const EdgeInsets.only(bottom: 6),
            child: Row(
              children: [
                Text(
                  'Chỉnh sửa lịch hẹn',
                  style: TextStyle(
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    color: scheme.primary,
                  ),
                ),
                const Spacer(),
                TextButton(
                  key: const ValueKey('quick-cancel-edit'),
                  onPressed: busy
                      ? null
                      : () {
                          _resetForm();
                          widget.onCancelEdit?.call();
                        },
                  style: TextButton.styleFrom(
                    visualDensity: VisualDensity.compact,
                    padding: const EdgeInsets.symmetric(horizontal: 8),
                  ),
                  child: const Text('Bỏ sửa'),
                ),
              ],
            ),
          ),
        IntrinsicHeight(
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Expanded(
                child: TextField(
                  key: const ValueKey('quick-title'),
                  controller: title,
                  focusNode: titleFocus,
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
                message: isEditing
                    ? 'Giữ nguyên thiết lập PIN khi sửa'
                    : 'Máy chủ tự tạo PIN 6 chữ số cho khách',
                child: Opacity(
                  opacity: isEditing ? 0.6 : 1,
                  child: InkWell(
                    key: const ValueKey('quick-require-pin'),
                    borderRadius: BorderRadius.circular(12),
                    onTap: busy || isEditing
                        ? null
                        : () => setState(() {
                            requirePin = !requirePin;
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
                            isEditing && requirePin ? 'Có PIN' : 'PIN',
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
              ),
            ],
          ),
        ),
        const SizedBox(height: 12),
        _TypePicker(
          type,
          busy ? null : (v) => setState(() => type = v),
          showHint: false,
        ),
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
          icon: Icon(isEditing ? Icons.check : Icons.add, size: 17),
          label: Text(
            busy
                ? 'Đang lưu'
                : isEditing
                ? 'Lưu thay đổi'
                : 'Thêm',
          ),
          style: FilledButton.styleFrom(
            shape: const StadiumBorder(),
            minimumSize: const Size(100, 42),
          ),
        ),
      ],
    );
  }
}
