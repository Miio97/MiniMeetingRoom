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
  int minutes = 60;
  final bookingPin = TextEditingController();
  bool protected = false;
  String roomType = 'MEETING';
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
    final start = slots.contains(slot) ? slot : slots.firstOrNull;
    return AlertDialog(
      insetPadding: const EdgeInsets.all(_Layout.gutter),
      title: const Text('Lịch hẹn'),
      content: SizedBox(
        width: 440,
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Row(
                children: [
                  Expanded(
                    child: TextButton.icon(
                      icon: const Icon(Icons.calendar_month),
                      label: Text(board?['date'] as String? ?? 'Chọn ngày'),
                      onPressed: busy || board == null
                          ? null
                          : () async {
                              final first = DateTime.parse(
                                board['earliestDate'] as String,
                              );
                              final day = await showDatePicker(
                                context: context,
                                initialDate: DateTime.parse(
                                  board['date'] as String,
                                ),
                                firstDate: first,
                                lastDate:
                                    DateTime.parse(board['date'] as String)
                                        .isAfter(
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
              if (busy) const LinearProgressIndicator(),
              if (failure != null) Text(failure!),
              TextField(
                controller: title,
                maxLength: 100,
                focusNode: titleFocus,
                onChanged: (_) {
                  if (titleError != null) setState(() => titleError = null);
                },
                decoration: InputDecoration(
                  labelText: 'Tên cuộc họp',
                  errorText: titleError,
                ),
              ),
              RoomTypePicker(
                roomType,
                busy ? null : (v) => setState(() => roomType = v),
              ),
              CheckboxListTile(
                title: const Text('Yêu cầu PIN'),
                value: protected,
                onChanged: busy
                    ? null
                    : (v) => setState(() => protected = v == true),
              ),
              if (protected)
                TextField(
                  controller: bookingPin,
                  obscureText: true,
                  maxLength: 6,
                  keyboardType: TextInputType.number,
                  decoration: const InputDecoration(
                    labelText: 'PIN 4–6 chữ số',
                  ),
                ),
              DropdownButton<String>(
                isExpanded: true,
                value: start,
                hint: const Text('Hết khung giờ trống'),
                items: [
                  for (final s in slots)
                    DropdownMenuItem(
                      value: s,
                      child: Text('${clock(s)} (giờ Việt Nam)'),
                    ),
                ],
                onChanged: busy ? null : (s) => setState(() => slot = s),
              ),
              DropdownButton<int>(
                value: minutes,
                items: [
                  for (final m in [15, 30, 60, 90, 120])
                    DropdownMenuItem(value: m, child: Text('$m phút')),
                ],
                onChanged: busy ? null : (v) => setState(() => minutes = v!),
              ),
              FilledButton(
                onPressed: busy || start == null
                    ? null
                    : () => _run(() async {
                        if (title.text.trim().isEmpty) {
                          setState(() => titleError = 'Nhập tên cuộc họp.');
                          titleFocus.requestFocus();
                          return;
                        }
                        if (protected &&
                            !RegExp(r'^[0-9]{4,6}$')
                                .hasMatch(bookingPin.text)) {
                          setState(() => failure = 'PIN phải gồm 4–6 chữ số.');
                          return;
                        }
                        await app.bookSchedule(
                          title.text.trim(),
                          start,
                          DateTime.parse(start)
                              .add(Duration(minutes: minutes))
                              .toUtc()
                              .toIso8601String(),
                          protected ? bookingPin.text : '',
                          roomType,
                        );
                        bookingPin.clear();
                        protected = false;
                        title.clear();
                      }),
                child: const Text('Đặt lịch'),
              ),
              if (!busy && failure == null && board != null && meetings.isEmpty)
                const Text(
                  'Chưa có lịch hẹn trong ngày này. Chọn khung giờ để đặt lịch.',
                ),
              for (final m in meetings)
                ListTile(
                  title: Text(m['title'] as String),
                  subtitle: Text(
                    '${clock(m['startsAt'])} – ${clock(m['endsAt'])}'
                    ' · ${RoomTypePicker.label(m['roomType'] as String?)}',
                  ),
                  selected: code == m['joinCode'],
                  onTap: busy
                      ? null
                      : () => setState(() {
                          code = m['joinCode'] as String;
                          pin.clear();
                          pinError = null;
                        }),
                ),
              if (code != null) ...[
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
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Đóng'),
        ),
      ],
    );
  }
}
