part of 'meeting_app.dart';

class _ScheduleDialog extends StatefulWidget {
  final AppController app;
  final String? initialDay, initialCode;
  const _ScheduleDialog({required this.app, this.initialDay, this.initialCode});
  @override
  State<_ScheduleDialog> createState() => _ScheduleDialogState();
}

class _ScheduleDialogState extends State<_ScheduleDialog> {
  final title = TextEditingController(), pin = TextEditingController();
  final titleFocus = FocusNode(), pinFocus = FocusNode();
  String? slot, code, failure, titleError, pinError;
  final bookingPin = TextEditingController();
  bool protected = false;
  _RoomType type = _RoomType.meeting;
  String? editing;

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
      code = null;
      pin.clear();
    });
  }

  bool busy = false;
  AppController get app => widget.app;
  @override
  void initState() {
    super.initState();
    code = widget.initialCode;
    _run(() async {
      await app.loadSchedule(day: widget.initialDay);
      if (!mounted || code == null) return;
      final current = (app.schedule?['meetings'] as List? ?? [])
          .whereType<JsonMap>()
          .where((e) => e['joinCode'] == code)
          .firstOrNull;
      if (current != null) {
        type = _RoomType.of(app, current);
      }
    });
  }

  @override
  void dispose() {
    titleFocus.dispose();
    pinFocus.dispose();
    title.dispose();
    pin.dispose();
    bookingPin.dispose();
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
    final needsPin =
        meetings.where((m) => m['joinCode'] == code).firstOrNull?['hasPin'] !=
        false;
    final start = slots.contains(slot)
        ? slot
        : editing == null
        ? slots.firstOrNull
        : null;
    final scheme = Theme.of(context).colorScheme;
    return AlertDialog(
      insetPadding: const EdgeInsets.all(_Layout.gutter),
      title: Row(
        children: [
          Expanded(
            child: Text(
              editing == null ? 'Lịch hẹn' : 'Chỉnh sửa lịch hẹn',
              style: const TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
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
                          DateTime.parse(board['date'] as String).isAfter(
                            first.add(const Duration(days: 365)),
                          )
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
                  child: Text(
                    failure!,
                    style: TextStyle(color: scheme.error),
                  ),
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
                    if (editing == null) ...[
                      const SizedBox(width: 6),
                      Tooltip(
                        message: 'Yêu cầu PIN',
                        child: InkWell(
                          borderRadius: BorderRadius.circular(12),
                          onTap: busy
                              ? null
                              : () => setState(() {
                                  protected = !protected;
                                  if (!protected) bookingPin.clear();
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
              if (editing == null && protected) ...[
                const SizedBox(height: 8),
                TextField(
                  controller: bookingPin,
                  obscureText: true,
                  maxLength: 6,
                  keyboardType: TextInputType.number,
                  inputFormatters: [FilteringTextInputFormatter.digitsOnly],
                  decoration: const InputDecoration(
                    labelText: 'PIN 4–6 chữ số',
                    isDense: true,
                  ),
                ),
              ],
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
                              if (editing == null &&
                                  protected &&
                                  !RegExp(
                                    r'^[0-9]{4,6}$',
                                  ).hasMatch(bookingPin.text)) {
                                setState(
                                  () => failure = 'PIN phải gồm 4–6 chữ số.',
                                );
                                return;
                              }
                              if (editing != null) {
                                await app.changeSchedule(
                                  editing!,
                                  title: title.text.trim(),
                                  start: start,
                                  roomType: type.code,
                                );
                                editing = null;
                              } else {
                                await app.bookSchedule(
                                  title.text.trim(),
                                  start,
                                  roomType: type.code,
                                  pin: protected ? bookingPin.text : '',
                                );
                                bookingPin.clear();
                                protected = false;
                              }
                              title.clear();
                            }),
                      child: Text(editing == null ? 'Đặt lịch' : 'Lưu thay đổi'),
                    ),
                  ),
                ],
              ),
              if (editing != null)
                TextButton(
                  onPressed: busy
                      ? null
                      : () => setState(() {
                          editing = null;
                          title.clear();
                          slot = null;
                        }),
                  child: const Text('Dừng chỉnh sửa'),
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
                      editing == null &&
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
                            setState(() {
                              editing = m['joinCode'];
                              type = _RoomType.of(app, m);
                              code = null;
                              pin.clear();
                              title.text = m['title'];
                              slot = slots
                                  .where(
                                    (s) => DateTime.parse(s).isAtSameMomentAs(
                                      DateTime.parse(m['startsAt']),
                                    ),
                                  )
                                  .firstOrNull;
                              titleFocus.requestFocus();
                            });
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
                  selected: code == m['joinCode'],
                  onTap: busy
                      ? null
                      : () => setState(() {
                          code = m['joinCode'] as String;
                          pin.clear();
                          pinError = null;
                        }),
                ),
              if (code != null && editing == null) ...[
                if (needsPin)
                  TextField(
                    controller: pin,
                    obscureText: true,
                    maxLength: 6,
                    focusNode: pinFocus,
                    keyboardType: TextInputType.number,
                    onChanged: (_) {
                      if (pinError != null) setState(() => pinError = null);
                    },
                    decoration: InputDecoration(
                      errorText: pinError,
                      labelText: 'PIN mở phòng',
                    ),
                  ),
                FilledButton(
                  onPressed: busy || failure != null
                      ? null
                      : () => _run(() async {
                          if (needsPin && pin.text.trim().isEmpty) {
                            setState(() => pinError = 'Nhập PIN đã đặt.');
                            pinFocus.requestFocus();
                            return;
                          }
                          await app.openSchedule(code!, pin.text.trim());
                          if (context.mounted) Navigator.pop(context);
                        }),
                  child: const Text('Mở phòng'),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }
}
