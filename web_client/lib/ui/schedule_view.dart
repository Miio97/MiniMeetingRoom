part of 'meeting_app.dart';

class _ScheduleDialog extends StatefulWidget {
  final AppController app;
  const _ScheduleDialog({required this.app});
  @override
  State<_ScheduleDialog> createState() => _ScheduleDialogState();
}

class _ScheduleDialogState extends State<_ScheduleDialog> {
  final title = TextEditingController(), pin = TextEditingController();
  String? slot, code, failure;
  int minutes = 60;
  bool busy = false;
  AppController get app => widget.app;
  @override
  void initState() {
    super.initState();
    _run(() => app.loadSchedule());
  }

  @override
  void dispose() {
    title.dispose();
    pin.dispose();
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
    final meetings = (board?['meetings'] as List? ?? []).cast<JsonMap>();
    final start = slots.contains(slot) ? slot : slots.firstOrNull;
    return AlertDialog(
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
                      onPressed: busy
                          ? null
                          : () async {
                              final first = DateTime.parse(
                                board!['earliestDate'] as String,
                              );
                              final day = await showDatePicker(
                                context: context,
                                initialDate: DateTime.parse(
                                  board['date'] as String,
                                ),
                                firstDate: first,
                                lastDate: first.add(const Duration(days: 365)),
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
                decoration: const InputDecoration(labelText: 'Tên cuộc họp'),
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
                          throw const MeetingException(
                            'TITLE_REQUIRED',
                            'Nhập tên cuộc họp.',
                          );
                        }
                        await app.bookSchedule(
                          title.text.trim(),
                          start,
                          DateTime.parse(start)
                              .add(Duration(minutes: minutes))
                              .toUtc()
                              .toIso8601String(),
                        );
                        title.clear();
                      }),
                child: const Text('Đặt lịch'),
              ),
              for (final m in meetings)
                ListTile(
                  title: Text(m['title'] as String),
                  subtitle: Text(
                    '${clock(m['startsAt'])} – ${clock(m['endsAt'])}',
                  ),
                  selected: code == m['joinCode'],
                  onTap: busy
                      ? null
                      : () => setState(() => code = m['joinCode'] as String),
                ),
              if (code != null) ...[
                TextField(
                  controller: pin,
                  obscureText: true,
                  maxLength: 6,
                  decoration: const InputDecoration(
                    labelText: 'PIN trong email',
                  ),
                ),
                FilledButton(
                  onPressed: busy
                      ? null
                      : () => _run(() async {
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
