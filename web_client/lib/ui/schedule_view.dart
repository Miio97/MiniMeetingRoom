part of 'meeting_app.dart';

class _ScheduleDialog extends StatefulWidget {
  final AppController app;
  final String? initialDay, initialCode;
  const _ScheduleDialog({required this.app, this.initialDay, this.initialCode});
  @override
  State<_ScheduleDialog> createState() => _ScheduleDialogState();
}

class _ScheduleDialogState extends State<_ScheduleDialog> {
  final title = TextEditingController();
  final titleFocus = FocusNode();
  String? slot, code, failure, titleError;
  bool protected = true;
  String openingPin = '';
  _RoomType type = _RoomType.meeting;
  Timer? boundary;

  Future<void> _cancel(JsonMap meeting) async {
    final confirmed = await _glass<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Hủy lịch hẹn?'),
        content: Text(meeting['title'] as String),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('Giữ lịch'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('Xác nhận hủy'),
          ),
        ],
      ),
    );
    if (!mounted || confirmed != true) return;
    await _run(() async {
      await app.changeSchedule(meeting['joinCode']);
      if (mounted && code != null) Navigator.pop(context);
    });
  }

  bool busy = false;
  AppController get app => widget.app;
  @override
  void initState() {
    super.initState();
    code = widget.initialCode;
    _run(() => app.loadSchedule(day: widget.initialDay));
  }

  @override
  void dispose() {
    boundary?.cancel();
    titleFocus.dispose();
    title.dispose();
    super.dispose();
  }

  Future<void> _run(Future<void> Function() work) async {
    if (busy) return;
    setState(() {
      busy = true;
      failure = null;
    });
    try {
      await work();
    } catch (e) {
      if (mounted) setState(() => failure = app.describe(e));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> _copyCode(String value) async {
    try {
      await Clipboard.setData(ClipboardData(text: value));
      if (mounted) app.success('Đã sao chép mã phòng.');
    } catch (_) {
      if (mounted) setState(() => failure = 'Không thể sao chép mã phòng.');
    }
  }

  Widget _details(JsonMap m, List<String> slots) {
    final scheme = Theme.of(context).colorScheme;
    final kind = _RoomType.of(app, m);
    final start = DateTime.parse(m['startsAt']);
    final window = app.schedule?['openWindowMinutes'] as int? ?? 10;
    final end = start.add(Duration(minutes: window));
    final day = _vietnamDay(start);
    final date = [
      day.day,
      day.month,
      day.year,
    ].map((v) => v.toString().padLeft(2, '0')).join('/');
    final now = DateTime.now();
    final reserved = m['reserved'] == true;
    final early = reserved && now.isBefore(start);
    final expired = reserved && !now.isBefore(end);
    final value = m['joinCode'] as String;
    final needsPin = m['hasPin'] == true;
    boundary?.cancel();
    if (reserved && !expired) {
      boundary = Timer((early ? start : end).difference(now), () {
        if (mounted) setState(() {});
      });
    }
    final cancel = TextButton(
      style: TextButton.styleFrom(foregroundColor: scheme.error),
      onPressed: busy ? null : () => _cancel(m),
      child: const Text('Hủy lịch'),
    );
    final edit = OutlinedButton(
      onPressed: busy ? null : () => Navigator.pop(context, m),
      child: const Text('Chỉnh sửa'),
    );
    final open = FilledButton(
      onPressed: busy || early || expired
          ? null
          : () => _run(() async {
              if (needsPin && !RegExp(r'^\d{4,6}$').hasMatch(openingPin)) {
                setState(() => failure = 'Nhập PIN phòng gồm 4–6 chữ số.');
                return;
              }
              await app.launchRoom({
                'action': 'schedule', 'code': value, 'pin': needsPin ? openingPin : '',
              });
              if (mounted) Navigator.pop(context);
            }),
      child: Text(m['reserved'] == false ? 'Vào phòng' : 'Mở phòng'),
    );
    final narrow = MediaQuery.sizeOf(context).width < 470;
    return AlertDialog(
      insetPadding: const EdgeInsets.all(12),
      contentPadding: EdgeInsets.all(narrow ? 16 : 24),
      content: SizedBox(
        width: 440,
        child: SingleChildScrollView(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            mainAxisSize: MainAxisSize.min,
            children: [
              Semantics(
                button: true,
                hint: 'Sao chép mã phòng',
                child: InkWell(
                  onTap: () => _copyCode(value),
                  borderRadius: BorderRadius.circular(14),
                  child: Row(
                    children: [
                      Container(
                        width: 48,
                        height: 48,
                        decoration: BoxDecoration(
                          color: kind.color.withValues(alpha: .13),
                          borderRadius: BorderRadius.circular(14),
                        ),
                        child: Icon(kind.icon, color: kind.color),
                      ),
                      const SizedBox(width: 14),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              m['title'],
                              style: const TextStyle(
                                fontSize: 20,
                                fontWeight: FontWeight.bold,
                              ),
                            ),
                            Text(
                              kind.label,
                              style: Theme.of(context).textTheme.bodySmall,
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 20),
              Container(
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(
                  color: scheme.surface.withValues(alpha: .78),
                  borderRadius: BorderRadius.circular(14),
                ),
                child: Wrap(
                  alignment: WrapAlignment.spaceBetween,
                  spacing: 8,
                  runSpacing: 6,
                  children: [
                    Text(
                      '$date  ${clock(m['startsAt'])}',
                      style: const TextStyle(fontWeight: FontWeight.bold),
                    ),
                    Text(
                      early
                          ? 'Chưa đến giờ'
                          : expired
                          ? 'Đã hết hạn'
                          : reserved
                          ? 'Có thể mở phòng'
                          : 'Đã mở',
                      style: TextStyle(
                        color: expired ? scheme.error : scheme.primary,
                      ),
                    ),
                  ],
                ),
              ),
              if (m['hasPin'] == true || early)
                _RoomPinView(
                  app,
                  value,
                  canReset: early,
                  missing: m['hasPin'] == false,
                )
              else if (m['hasPin'] == false)
                const Text('Phòng không có PIN'),
              if (needsPin && !early && !expired) ...[
                const SizedBox(height: 12),
                TextField(
                  key: const ValueKey('schedule-open-pin'),
                  enabled: !busy,
                  obscureText: true,
                  keyboardType: TextInputType.number,
                  maxLength: 6,
                  inputFormatters: [FilteringTextInputFormatter.digitsOnly],
                  decoration: const InputDecoration(
                    labelText: 'Nhập PIN phòng',
                    counterText: '',
                  ),
                  onChanged: (v) => openingPin = v,
                ),
              ],
              if (reserved) ...[
                const SizedBox(height: 12),
                Text(
                  'Có thể mở phòng từ ${clock(m['startsAt'])} đến trước ${clock(end.toIso8601String())} (giờ Việt Nam).',
                  style: Theme.of(context).textTheme.bodySmall,
                ),
              ],
              if (failure != null)
                Text(failure!, style: TextStyle(color: scheme.error)),
              if (busy) const LinearProgressIndicator(),
              const SizedBox(height: 32),
              if (early && narrow)
                Align(alignment: Alignment.centerRight, child: edit),
              Row(
                children: [
                  if (early) cancel,
                  const Spacer(),
                  if (early && !narrow) ...[edit, const SizedBox(width: 10)],
                  open,
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }

  String clock(String iso) =>
      DateTime.parse(iso)
          .toUtc()
          .add(const Duration(hours: 7))
          .toIso8601String()
          .substring(11, 16);
  @override
  Widget build(BuildContext context) {
    final board = app.schedule;
    final slots = (board?['slots'] as List? ?? []).cast<String>();
    final meetings =
        (board?['meetings'] as List? ?? []).whereType<JsonMap>().where((m) {
          final start = DateTime.tryParse(m['startsAt'] as String? ?? '');
          return start != null && _dayKey(_vietnamDay(start)) == board?['date'];
        }).toList()..sort((a, b) => a['startsAt'].compareTo(b['startsAt']));
    if (code != null) {
      final meeting = meetings.where((m) => m['joinCode'] == code).firstOrNull;
      if (meeting == null) {
        return AlertDialog(
          content: busy
              ? const LinearProgressIndicator()
              : Text(failure ?? 'Cuộc họp không còn trong lịch.'),
        );
      }
      return _details(meeting, slots);
    }
    final start = slots.contains(slot) ? slot : slots.firstOrNull;
    final scheme = Theme.of(context).colorScheme;
    return AlertDialog(
      insetPadding: const EdgeInsets.all(_Layout.gutter),
      title: Row(
        children: [
          const Expanded(
            child: Text(
              'Lịch hẹn',
              style: TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
            ),
          ),
          const SizedBox(width: 8),
          ActionChip(
            shape: const StadiumBorder(),
            avatar: const Icon(Icons.calendar_month, size: 16),
            label: Text(() {
              final raw = board?['date'] as String?;
              if (raw == null || raw.length < 10) return 'Chọn ngày';
              return '${raw.substring(8, 10)}/${raw.substring(5, 7)}/${raw.substring(0, 4)}';
            }()),
            onPressed: busy || board == null
                ? null
                : () async {
                    final first = DateTime.parse(
                      board['earliestDate'] as String,
                    );
                    final day = await showDatePicker(
                      context: context,
                      initialDate: DateTime.parse(board['date'] as String),
                      firstDate: first,
                      lastDate:
                          DateTime.parse(board['date'] as String)
                              .isAfter(first.add(const Duration(days: 365)))
                          ? DateTime.parse(board['date'] as String)
                          : first.add(const Duration(days: 365)),
                    );
                    if (day != null && mounted) {
                      await _run(() async {
                        await app.loadSchedule(
                          day: day.toIso8601String().substring(0, 10),
                        );
                        slot = null;
                        code = null;
                      });
                    }
                  },
          ),
          IconButton(
            tooltip: 'Làm mới lịch',
            icon: const Icon(Icons.refresh),
            onPressed: busy
                ? null
                : () => _run(
                    () => app.loadSchedule(
                      day: board?['date'] as String?,
                      refresh: true,
                    ),
                  ),
          ),
        ],
      ),
      content: SizedBox(
        width: 440,
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              if (busy) const LinearProgressIndicator(),
              if (failure != null)
                Padding(
                  padding: const EdgeInsets.only(bottom: 8),
                  child: Text(failure!, style: TextStyle(color: scheme.error)),
                ),
              if (!busy && failure == null && board != null && meetings.isEmpty)
                Container(
                  margin: const EdgeInsets.only(bottom: 12),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 8,
                  ),
                  decoration: BoxDecoration(
                    color: scheme.surface.withValues(alpha: 0.6),
                    borderRadius: BorderRadius.circular(10),
                    border: Border.all(
                      color: Colors.white.withValues(alpha: 0.7),
                    ),
                  ),
                  child: const Text(
                    'Chưa có lịch hẹn trong ngày này. Chọn khung giờ để đặt lịch.',
                    style: TextStyle(fontSize: 12.5),
                  ),
                ),
              IntrinsicHeight(
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Expanded(
                      child: TextField(
                        controller: title,
                        maxLength: 100,
                        focusNode: titleFocus,
                        onChanged: (_) {
                          if (titleError != null) {
                            setState(() => titleError = null);
                          }
                        },
                        decoration: const InputDecoration(
                          hintText: 'Tên cuộc họp',
                          counterText: '',
                          isDense: true,
                        ),
                      ),
                    ),
                    const SizedBox(width: 6),
                    SizedBox(
                      width: 96,
                      child: Tooltip(
                        message: 'Giờ Việt Nam (GMT+7)',
                        child: InputDecorator(
                          decoration: const InputDecoration(
                            isDense: true,
                            contentPadding: EdgeInsets.symmetric(
                              horizontal: 10,
                              vertical: 10,
                            ),
                          ),
                          child: DropdownButtonHideUnderline(
                            child: DropdownButton<String>(
                              isDense: true,
                              isExpanded: true,
                              value: start,
                              hint: Text(
                                slots.isEmpty ? 'Hết giờ' : 'Chọn giờ',
                                style: const TextStyle(fontSize: 13),
                              ),
                              items: [
                                for (final s in slots)
                                  DropdownMenuItem(
                                    value: s,
                                    child: Text(
                                      clock(s),
                                      style: const TextStyle(fontSize: 13.5),
                                    ),
                                  ),
                              ],
                              onChanged: busy
                                  ? null
                                  : (s) => setState(() => slot = s),
                            ),
                          ),
                        ),
                      ),
                    ),
                    const SizedBox(width: 6),
                    Tooltip(
                      message: 'Yêu cầu PIN',
                        child: InkWell(
                          borderRadius: BorderRadius.circular(12),
                          onTap: busy
                              ? null
                              : () => setState(() {
                                  protected = !protected;
                                }),
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 12),
                            decoration: BoxDecoration(
                              color: protected
                                  ? (Theme.of(context).brightness ==
                                            Brightness.dark
                                        ? scheme.primary.withValues(alpha: 0.24)
                                        : const Color(0xffe8f5ee))
                                  : (Theme.of(context).brightness ==
                                            Brightness.dark
                                        ? const Color(0xff15271f)
                                        : const Color(0xfffafbf8)),
                              borderRadius: BorderRadius.circular(12),
                              border: Border.all(
                                color: protected
                                    ? scheme.primary
                                    : scheme.outline,
                                width: protected ? 1.5 : 1,
                              ),
                            ),
                            child: Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Icon(
                                  protected
                                      ? Icons.lock
                                      : Icons.lock_open_outlined,
                                  size: 15,
                                  color: protected
                                      ? scheme.primary
                                      : scheme.onSurface,
                                ),
                                const SizedBox(width: 4),
                                Text(
                                  'PIN',
                                  style: TextStyle(
                                    fontSize: 13,
                                    fontWeight: FontWeight.w600,
                                    color: protected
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
              if (titleError != null) ...[
                const SizedBox(height: 6),
                Text(
                  titleError!,
                  style: TextStyle(color: scheme.error, fontSize: 12.5),
                ),
              ],
              if (protected)
                const Text(
                  'Máy chủ tự tạo PIN 6 chữ số. Xem mã trong chi tiết lịch hẹn.',
                ),
              const SizedBox(height: 12),
              _TypePicker(type, busy ? null : (v) => setState(() => type = v)),
              const SizedBox(height: 12),
              Row(
                children: [
                  OutlinedButton(
                    style: OutlinedButton.styleFrom(
                      minimumSize: const Size(0, 42),
                      padding: const EdgeInsets.symmetric(horizontal: 16),
                      shape: const StadiumBorder(),
                    ),
                    onPressed: busy ? null : () => Navigator.pop(context),
                    child: const Text('Đóng'),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: FilledButton(
                      style: FilledButton.styleFrom(
                        minimumSize: const Size(0, 42),
                        shape: const StadiumBorder(),
                      ),
                      onPressed: busy || start == null
                          ? null
                          : () => _run(() async {
                              if (title.text.trim().isEmpty) {
                                setState(
                                  () => titleError = 'Nhập tên cuộc họp.',
                                );
                                titleFocus.requestFocus();
                                return;
                              }
                              await app.bookSchedule(
                                title.text.trim(),
                                start,
                                roomType: type.code,
                                requirePin: protected,
                              );
                              protected = true;
                              title.clear();
                            }),
                      child: const Text('Đặt lịch'),
                    ),
                  ),
                ],
              ),
              for (final m in meetings)
                ListTile(
                  leading: Tooltip(
                    message: _RoomType.of(app, m).label,
                    child: Icon(
                      _RoomType.of(app, m).icon,
                      color: _RoomType.of(app, m).color,
                    ),
                  ),
                  title: Text(m['title'] as String),
                  subtitle: Text(clock(m['startsAt'])),
                  trailing:
                      m['reserved'] == true &&
                          DateTime.parse(m['startsAt']).isAfter(DateTime.now())
                      ? PopupMenuButton<String>(
                          tooltip: 'Quản lý lịch hẹn',
                          enabled: !busy,
                          onSelected: (value) {
                            if (value == 'cancel') {
                              _cancel(m);
                              return;
                            }
                            Navigator.pop(context, m);
                          },
                          itemBuilder: (_) => const [
                            PopupMenuItem(
                              value: 'edit',
                              child: Text('Chỉnh sửa'),
                            ),
                            PopupMenuItem(
                              value: 'cancel',
                              child: Text('Hủy lịch hẹn'),
                            ),
                          ],
                        )
                      : null,
                  onTap: busy
                      ? null
                      : () => setState(() {
                          code = m['joinCode'] as String;
                        }),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _RoomPinView extends StatefulWidget {
  final bool canReset, missing;
  _RoomPinView(
    this.app,
    this.code, {
    this.canReset = false,
    this.missing = false,
  }) : super(key: ValueKey('room-pin-$code'));
  final AppController app;
  final String code;

  @override
  State<_RoomPinView> createState() => _RoomPinViewState();
}

class _RoomPinViewState extends State<_RoomPinView> {
  Timer? timeout;
  String? result;
  bool loading = false;
  bool needsReset = false;
  bool created = false;

  Future<void> reset() async {
    final confirmed = await _glass<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Tạo PIN mới'),
        content: const Text(
          'Tạo PIN 6 chữ số cho lịch này? Hãy gửi mã mới cho khách. Mã phòng và giờ hẹn vẫn giữ nguyên.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('Hủy'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('Tạo PIN'),
          ),
        ],
      ),
    );
    if (mounted && confirmed == true) await reveal(replace: true);
  }

  @override
  void dispose() {
    timeout?.cancel();
    super.dispose();
  }

  void hide() {
    timeout?.cancel();
    setState(() => result = null);
  }

  Future<void> reveal({bool replace = false}) async {
    timeout?.cancel();
    setState(() {
      loading = true;
      needsReset = false;
    });
    String text;
    try {
      if (replace) {
        await widget.app.resetSchedulePin(widget.code);
        created = true;
      }
      if (!mounted) return;
      final pin = await widget.app.viewRoomPin(widget.code);
      text = pin.isEmpty ? 'Phòng không có PIN' : 'PIN: $pin  ·  Ẩn';
    } catch (error) {
      if (!mounted) return;
      needsReset =
          widget.canReset &&
          error is MeetingException &&
          error.code == 'PIN_UNAVAILABLE';
      text = widget.app.describe(error);
    }
    if (!mounted) return;
    setState(() {
      loading = false;
      result = text;
    });
    if (!needsReset) timeout = Timer(const Duration(seconds: 15), hide);
  }

  @override
  Widget build(BuildContext context) =>
      (needsReset || (widget.missing && !created && result == null)) &&
          widget.canReset
      ? TextButton.icon(
          onPressed: loading ? null : reset,
          icon: const Icon(Icons.lock_reset, size: 18),
          label: Text(
            needsReset
                ? 'PIN cũ không thể xem lại · Đặt lại PIN'
                : 'Chưa có PIN · Tạo PIN',
          ),
        )
      : TextButton.icon(
          onPressed: loading
              ? null
              : result == null
              ? reveal
              : hide,
          icon: Icon(
            result == null
                ? Icons.visibility_outlined
                : Icons.visibility_off_outlined,
            size: 18,
          ),
          label: Text(loading ? 'Đang tải…' : result ?? 'Xem PIN'),
        );
}
