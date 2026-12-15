part of 'meeting_app.dart';

DateTime _vietnamDay(DateTime instant) {
  final day = instant.toUtc().add(const Duration(hours: 7));
  return DateTime.utc(day.year, day.month, day.day);
}

String _dayKey(DateTime day) => day.toIso8601String().substring(0, 10);
String _scheduleClock(String value) {
  final time = DateTime.parse(value).toUtc().add(const Duration(hours: 7));
  return '${time.hour.toString().padLeft(2, '0')}:${time.minute.toString().padLeft(2, '0')}';
}

class _WeekSchedule extends StatefulWidget {
  final AppController app;
  final bool online;
  final Widget Function(Widget, VoidCallback?) layout;
  const _WeekSchedule({
    required this.app,
    required this.online,
    required this.layout,
  });
  @override
  State<_WeekSchedule> createState() => _WeekScheduleState();
}

class _WeekScheduleState extends State<_WeekSchedule> {
  late DateTime selected = _vietnamDay(DateTime.now());
  late DateTime week = selected.subtract(Duration(days: selected.weekday - 1));
  JsonMap? board;
  bool loading = false;
  String? failure;
  int request = 0;
  DateTime get today => _vietnamDay(DateTime.now());
  @override
  void initState() {
    super.initState();
    if (widget.online) _reload();
  }

  @override
  void didUpdateWidget(_WeekSchedule old) {
    super.didUpdateWidget(old);
    if (old.online != widget.online) {
      request++;
      loading = false;
      if (widget.online) _reload();
    }
  }

  Future<void> _reload() async {
    if (!widget.online) return;
    final current = ++request;
    setState(() {
      loading = true;
      failure = null;
    });
    try {
      final value = await widget.app.readSchedule();
      if (value['meetings'] is! List || value['earliestDate'] is! String) {
        throw const MeetingException('INVALID_SCHEDULE');
      }
      if (mounted && current == request) setState(() => board = value);
    } catch (e) {
      if (mounted && current == request) {
        setState(() => failure = widget.app.describe(e));
      }
    } finally {
      if (mounted && current == request) setState(() => loading = false);
    }
  }

  List<JsonMap> meetings(DateTime day) =>
      (board?['meetings'] as List? ?? []).whereType<JsonMap>().where((m) {
        final start = DateTime.tryParse(m['startsAt'] as String? ?? '');
        return start != null && _vietnamDay(start) == day;
      }).toList()..sort((a, b) => a['startsAt'].compareTo(b['startsAt']));

  Future<void> _details({String? code}) async {
    await showDialog<void>(
      context: context,
      builder: (_) => _ScheduleDialog(
        app: widget.app,
        initialDay: _dayKey(selected),
        initialCode: code,
      ),
    );
    if (mounted && widget.online) await _reload();
  }

  void _moveWeek(int amount) {
    setState(() {
      selected = selected.add(Duration(days: amount * 7));
      week = selected.subtract(Duration(days: selected.weekday - 1));
    });
  }

  @override
  Widget build(BuildContext context) {
    final known = widget.online && board != null && !loading && failure == null;
    final entries = meetings(selected);
    final canBook =
        known &&
        _dayKey(selected).compareTo(board!['earliestDate'] as String) >= 0;
    final calendar = Material(
      key: const ValueKey('lobby-week-schedule'),
      color: Theme.of(context).colorScheme.surface,
      borderRadius: BorderRadius.circular(20),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                Tooltip(
                  message: 'Làm mới lịch',
                  child: InkWell(
                    onTap: widget.online && !loading ? _reload : null,
                    borderRadius: BorderRadius.circular(10),
                    child: Text(
                      '${selected.day}',
                      style: TextStyle(
                        fontSize: 60,
                        height: 1.15,
                        fontWeight: FontWeight.w800,
                        color: Theme.of(context).colorScheme.primary,
                      ),
                    ),
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        '${_weekdayName(selected)},',
                        style: const TextStyle(
                          fontWeight: FontWeight.bold,
                          fontSize: 17,
                        ),
                      ),
                      Text(
                        'Tháng ${selected.month}, ${selected.year}',
                        style: TextStyle(color: _muted(context)),
                      ),
                    ],
                  ),
                ),
                IconButton(
                  tooltip: 'Tuần trước',
                  onPressed:
                      week.isAfter(
                        today.subtract(Duration(days: today.weekday - 1)),
                      )
                      ? () => _moveWeek(-1)
                      : null,
                  icon: const Icon(Icons.chevron_left),
                ),
                IconButton(
                  tooltip: 'Tuần sau',
                  onPressed: () => _moveWeek(1),
                  icon: const Icon(Icons.chevron_right),
                ),
              ],
            ),
            const SizedBox(height: 20),
            Row(
              children: [
                for (var i = 0; i < 7; i++)
                  Expanded(
                    child: Builder(
                      builder: (context) {
                        final day = week.add(Duration(days: i));
                        final active = selected == day;
                        final hasMeetings = known && meetings(day).isNotEmpty;
                        return Semantics(
                          selected: active,
                          label: hasMeetings ? 'Có lịch hẹn' : null,
                          child: InkWell(
                            key: ValueKey('schedule-day-${_dayKey(day)}'),
                            borderRadius: BorderRadius.circular(12),
                            onTap: () => setState(() => selected = day),
                            child: Column(
                              children: [
                                Text(
                                  const [
                                    'T2',
                                    'T3',
                                    'T4',
                                    'T5',
                                    'T6',
                                    'T7',
                                    'CN',
                                  ][i],
                                  style: const TextStyle(
                                    fontSize: 13,
                                    fontWeight: FontWeight.bold,
                                  ),
                                ),
                                const SizedBox(height: 6),
                                Container(
                                  alignment: Alignment.center,
                                  margin: const EdgeInsets.symmetric(
                                    horizontal: 2,
                                  ),
                                  constraints: const BoxConstraints(
                                    minHeight: 40,
                                    maxWidth: 46,
                                  ),
                                  decoration: BoxDecoration(
                                    color: active ? _ink : null,
                                    borderRadius: BorderRadius.circular(12),
                                    border: active
                                        ? Border.all(color: _accent)
                                        : null,
                                  ),
                                  child: Text(
                                    '${day.day}',
                                    style: TextStyle(
                                      fontSize: 15,
                                      fontWeight: FontWeight.bold,
                                      color: active ? Colors.white : null,
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        );
                      },
                    ),
                  ),
              ],
            ),
            if (selected != today)
              Align(
                alignment: Alignment.centerRight,
                child: TextButton(
                  onPressed: () => setState(() {
                    selected = today;
                    week = today.subtract(Duration(days: today.weekday - 1));
                  }),
                  child: const Text('Hôm nay'),
                ),
              ),
            Divider(height: 36, color: _line(context)),
            if (!widget.online)
              const Text('Kết nối lại máy chủ để xem lịch hẹn.')
            else if (loading)
              Semantics(
                liveRegion: true,
                child: const Text('Đang tải lịch hẹn…'),
              )
            else if (failure != null)
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text('Không tải được lịch hẹn.'),
                  TextButton.icon(
                    onPressed: _reload,
                    icon: const Icon(Icons.refresh),
                    label: const Text('Thử lại lịch hẹn'),
                  ),
                ],
              )
            else if (known && entries.isEmpty)
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 12),
                child: Text(
                  'Không có lịch sắp tới trong ngày này.',
                  style: TextStyle(color: _muted(context)),
                ),
              )
            else if (known)
              for (final (index, meeting) in entries.indexed)
                Padding(
                  padding: const EdgeInsets.only(bottom: 14),
                  child: Material(
                    color: Theme.of(context).brightness == Brightness.dark
                        ? _elevated(context)
                        : const Color(0xfff6f6f6),
                    borderRadius: BorderRadius.circular(16),
                    child: InkWell(
                      key: ValueKey('schedule-meeting-${meeting['joinCode']}'),
                      borderRadius: BorderRadius.circular(16),
                      onTap: () =>
                          _details(code: meeting['joinCode'] as String),
                      child: Padding(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 14,
                          vertical: 11,
                        ),
                        child: Row(
                          children: [
                            Tooltip(
                              message:
                                  '${_scheduleClock(meeting['startsAt'])} – ${_scheduleClock(meeting['endsAt'])} · Giờ Việt Nam',
                              child: Text(
                                _scheduleClock(meeting['startsAt']),
                                style: const TextStyle(
                                  fontWeight: FontWeight.w600,
                                  fontSize: 15,
                                ),
                              ),
                            ),
                            Container(
                              width: 5,
                              height: 46,
                              margin: const EdgeInsets.symmetric(
                                horizontal: 14,
                              ),
                              decoration: BoxDecoration(
                                color: index.isEven
                                    ? const Color(0xff8659ff)
                                    : const Color(0xffffa31a),
                                borderRadius: BorderRadius.circular(4),
                              ),
                            ),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    meeting['title'] as String? ?? '',
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    style: const TextStyle(
                                      fontWeight: FontWeight.bold,
                                      fontSize: 16,
                                    ),
                                  ),
                                  const SizedBox(height: 4),
                                  Row(
                                    children: [
                                      Icon(
                                        Icons.videocam_outlined,
                                        size: 16,
                                        color: _muted(context),
                                      ),
                                      const SizedBox(width: 5),
                                      Flexible(
                                        child: Text(
                                          'Minimeeting',
                                          overflow: TextOverflow.ellipsis,
                                          style: TextStyle(
                                            color: _muted(context),
                                            fontSize: 13,
                                          ),
                                        ),
                                      ),
                                    ],
                                  ),
                                ],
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
    );
    return widget.layout(calendar, canBook ? () => _details() : null);
  }
}

String _weekdayName(DateTime day) => const [
  'Thứ Hai',
  'Thứ Ba',
  'Thứ Tư',
  'Thứ Năm',
  'Thứ Sáu',
  'Thứ Bảy',
  'Chủ nhật',
][day.weekday - 1];
