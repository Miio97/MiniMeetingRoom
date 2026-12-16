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
  final bool full;
  final DateTime? initial;
  final JsonMap? initialEditing;
  final ValueChanged<DateTime>? openCalendar;
  final ValueChanged<JsonMap>? openEdit;
  const _WeekSchedule({
    this.full = false,
    this.initial,
    this.initialEditing,
    this.openCalendar,
    this.openEdit,
    required this.app,
    required this.online,
    required this.layout,
  });
  @override
  State<_WeekSchedule> createState() => _WeekScheduleState();
}

class _WeekScheduleState extends State<_WeekSchedule> {
  late DateTime selected = widget.initial ?? _vietnamDay(DateTime.now());
  late DateTime week = selected.subtract(Duration(days: selected.weekday - 1));
  late JsonMap? editing = widget.initialEditing;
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
      if (mounted && current == request) {
        widget.app.schedule = value;
        final listMeetings = (value['meetings'] as List).whereType<JsonMap>();
        setState(() {
          board = value;
          if (editing != null &&
              !listMeetings.any((m) => m['joinCode'] == editing!['joinCode'])) {
            editing = null;
          }
        });
      }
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
    final target = await _glass<JsonMap>(
      context: context,
      barrierDismissible: true,
      builder: (_) => _ScheduleDialog(
        app: widget.app,
        initialDay: _dayKey(selected),
        initialCode: code,
      ),
    );
    if (!mounted) return;
    if (target != null) {
      if (widget.full) {
        final start = DateTime.tryParse(target['startsAt'] as String? ?? '');
        setState(() {
          list = false;
          editing = target;
          if (start != null) {
            selected = _vietnamDay(start);
            week = selected.subtract(Duration(days: selected.weekday - 1));
          }
        });
      } else {
        widget.openEdit?.call(target);
        return;
      }
    }
    if (widget.online) await _reload();
  }

  bool list = false;
  void pick(DateTime d) => setState(() {
    selected = d;
    week = d.subtract(Duration(days: d.weekday - 1));
  });
  Widget month(bool canBook) {
    final first = DateTime.utc(selected.year, selected.month);
    final start = first.subtract(Duration(days: first.weekday - 1));
    final all = (board!['meetings'] as List).whereType<JsonMap>().toList()
      ..sort((a, b) => a['startsAt'].compareTo(b['startsAt']));
    DateTime date(JsonMap m) => _vietnamDay(DateTime.parse(m['startsAt']));
    final upcoming = all
        .where((m) => DateTime.parse(m['startsAt']).isAfter(DateTime.now()))
        .toList();
    final inMonth = all
        .where(
          (e) => date(e).month == first.month && date(e).year == first.year,
        )
        .toList();
    final byDay = <DateTime, List<JsonMap>>{};
    for (final event in all) {
      (byDay[date(event)] ??= []).add(event);
    }
    final dark = Theme.of(context).brightness == Brightness.dark;
    final base = Theme.of(context).colorScheme.surface;
    final tile = dark ? _elevated(context) : const Color(0xfff1f5f2);
    final muted = _muted(context);
    final accent = Theme.of(context).colorScheme.primary;
    void details(JsonMap event) {
      pick(date(event));
      _details(code: event['joinCode']);
    }

    Widget surface(Widget child, {double padding = 20}) => Container(
      padding: EdgeInsets.all(padding),
      decoration: BoxDecoration(
        color: base,
        borderRadius: BorderRadius.circular(23),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: dark ? 0.13 : 0.045),
            offset: const Offset(0, 7),
            blurRadius: 22,
          ),
        ],
      ),
      child: child,
    );

    return LayoutBuilder(
      builder: (context, b) {
        final wide = b.maxWidth >= 950;
        final compact = b.maxWidth < 650;
        final scaled = MediaQuery.textScalerOf(context).scale(12) > 14;
        final fit = wide && !scaled && !list;
        final short = fit && b.maxHeight < 620;
        final sideWidth = (b.maxWidth * .285).clamp(342.0, 400.0);
        final gap = short ? 12.0 : 18.0;
        final days = DateTime.utc(
          first.year,
          first.month + 1,
        ).difference(start).inDays;
        final weeks = (days + 6) ~/ 7;
        final compactAgenda = fit && b.maxHeight < 700;
        const dayRowHeight = 48.0;

        Widget agendaItem(JsonMap m, {required bool book}) {
          final time = _scheduleClock(m['startsAt']);
          final inline = fit && (book || compactAgenda);
          final title = Text(
            m['title'],
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(fontSize: 14, fontWeight: FontWeight.w700),
          );
          final type = _RoomType.of(widget.app, m);
          return Padding(
            padding: EdgeInsets.only(
              top: inline
                  ? 6
                  : fit
                  ? 7
                  : 10,
            ),
            child: Material(
              color: tile,
              borderRadius: BorderRadius.circular(14),
              child: InkWell(
                onTap: () => details(m),
                borderRadius: BorderRadius.circular(14),
                child: Padding(
                  padding: EdgeInsets.symmetric(
                    vertical: fit ? 7 : 12,
                    horizontal: 11,
                  ),
                  child: Row(
                    children: [
                      Container(
                        height: inline
                            ? dayRowHeight - 20
                            : fit
                            ? 36
                            : 46,
                        width: 4,
                        decoration: BoxDecoration(
                          color: type.color,
                          borderRadius: BorderRadius.circular(6),
                        ),
                      ),
                      const SizedBox(width: 12),
                      if (inline) ...[
                        Text(
                          book
                              ? time
                              : "${date(m).day}/${date(m).month} · $time",
                          style: TextStyle(
                            fontSize: 12,
                            fontWeight: FontWeight.w600,
                            color: muted,
                          ),
                        ),
                        const SizedBox(width: 10),
                        Expanded(child: title),
                      ] else
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              title,
                              const SizedBox(height: 4),
                              Text(
                                "${date(m).day}/${date(m).month} · $time",
                                style: TextStyle(fontSize: 12, color: muted),
                              ),
                            ],
                          ),
                        ),
                      const SizedBox(width: 6),
                      Tooltip(
                        message: type.label,
                        child: Icon(type.icon, color: type.color, size: 20),
                      ),
                    ],
                  ),
                ),
              ),
            ),
          );
        }

        Widget agenda(
          String name,
          List<JsonMap> items, {
          bool book = false,
          double? maxItemsHeight,
        }) {
          final fill = fit && !book;
          final content = items.isEmpty
              ? Center(
                  child: Padding(
                    padding: EdgeInsets.symmetric(vertical: fit ? 10 : 20),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        if (fill && !short) ...[
                          CircleAvatar(
                            radius: 24,
                            backgroundColor: tile,
                            child: Icon(
                              Icons.event_available_outlined,
                              color: accent,
                            ),
                          ),
                          const SizedBox(height: 12),
                        ],
                        Text(
                          book
                              ? 'Chưa có lịch hẹn trong ngày này.'
                              : 'Chưa có cuộc họp sắp tới.',
                          textAlign: TextAlign.center,
                          style: TextStyle(color: muted, fontSize: 13),
                        ),
                      ],
                    ),
                  ),
                )
              : Column(
                  children: [
                    for (final item in items) agendaItem(item, book: book),
                  ],
                );
          final agendaList = SingleChildScrollView(
            primary: false,
            key: ValueKey(
              book
                  ? 'calendar-selected-${_dayKey(selected)}'
                  : 'calendar-upcoming',
            ),
            child: content,
          );
          return surface(
            Column(
              mainAxisSize: fill ? MainAxisSize.max : MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(
                  children: [
                    Expanded(
                      child: Text(
                        name,
                        style: TextStyle(
                          fontSize: fit ? 17 : 19,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                    if (fit && book && items.length > 1)
                      Text(
                        '${items.length} cuộc họp',
                        style: TextStyle(fontSize: 12, color: muted),
                      ),
                    if (!book &&
                        !list &&
                        (upcoming.length > 5 || (fit && upcoming.length > 1)))
                      TextButton(
                        style: TextButton.styleFrom(
                          minimumSize: const Size(0, 32),
                          tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                          padding: const EdgeInsets.symmetric(horizontal: 6),
                        ),
                        onPressed: () => setState(() => list = true),
                        child: const Text('Xem tất cả'),
                      ),
                  ],
                ),
                if (fill)
                  Expanded(
                    child: items.isEmpty
                        ? FittedBox(fit: BoxFit.scaleDown, child: content)
                        : agendaList,
                  )
                else if (maxItemsHeight != null)
                  ConstrainedBox(
                    constraints: BoxConstraints(maxHeight: maxItemsHeight),
                    child: agendaList,
                  )
                else
                  content,
                if (book && canBook) ...[
                  if (items.isNotEmpty) Divider(height: fit ? 18 : 28),
                  _QuickSchedule(
                    app: widget.app,
                    day: selected,
                    editing: editing,
                    onCancelEdit: () => setState(() => editing = null),
                    saved: () {
                      if (!mounted) return;
                      setState(() {
                        editing = null;
                        board = widget.app.schedule;
                      });
                    },
                  ),
                ],
              ],
            ),
            padding: fit ? (short ? 12 : 18) : 20,
          );
        }

        // Divide the space below the weekday labels among the actual weeks.
        Widget dayGrid(double? available) {
          final spacing = compact
              ? 4.0
              : short
              ? 5.0
              : 7.0;
          final extent = available == null
              ? (compact || scaled ? 55.0 : 99.0)
              : (available - (weeks - 1) * spacing) / weeks;
          final dots = compact || scaled || extent < 52;
          final dense = extent < 60;
          final limit = extent >= 82 ? 2 : 1;
          return GridView.builder(
            key: const ValueKey('month-grid'),
            primary: false,
            shrinkWrap: available == null,
            physics: const NeverScrollableScrollPhysics(),
            itemCount: weeks * 7,
            gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
              crossAxisCount: 7,
              mainAxisExtent: extent,
              mainAxisSpacing: spacing,
              crossAxisSpacing: spacing,
            ),
            itemBuilder: (context, i) {
              final d = start.add(Duration(days: i));
              final events = byDay[d] ?? const <JsonMap>[];
              final current = d.month == first.month;
              final active = d == selected;
              final radius = BorderRadius.circular(compact || short ? 10 : 14);
              return Semantics(
                selected: active,
                button: true,
                label: '${_dayKey(d)} · ${events.length} cuộc họp',
                child: Material(
                  color: active
                      ? base
                      : current
                      ? tile
                      : Color.lerp(base, tile, .43),
                  shape: RoundedRectangleBorder(
                    borderRadius: radius,
                    side: active
                        ? BorderSide(color: accent, width: 2)
                        : BorderSide.none,
                  ),
                  child: InkWell(
                    key: ValueKey('month-day-${_dayKey(d)}'),
                    borderRadius: radius,
                    onTap: () => pick(d),
                    child: Padding(
                      padding: EdgeInsets.all(
                        compact
                            ? 2
                            : dense
                            ? 3
                            : 5,
                      ),
                      child: Column(
                        crossAxisAlignment: compact
                            ? CrossAxisAlignment.center
                            : CrossAxisAlignment.start,
                        children: [
                          Row(
                            mainAxisAlignment: compact
                                ? MainAxisAlignment.center
                                : MainAxisAlignment.spaceBetween,
                            children: [
                              Container(
                                width: dense ? 22 : 26,
                                height: dense ? 22 : 26,
                                alignment: Alignment.center,
                                decoration: BoxDecoration(
                                  shape: BoxShape.circle,
                                  gradient: d == today
                                      ? const LinearGradient(
                                          colors: [_ink, _accent],
                                        )
                                      : null,
                                ),
                                child: FittedBox(
                                  fit: BoxFit.scaleDown,
                                  child: Text(
                                    '${d.day}',
                                    style: TextStyle(
                                      fontSize: 13,
                                      fontWeight: FontWeight.w600,
                                      color: d == today
                                          ? Colors.white
                                          : current
                                          ? null
                                          : muted.withValues(alpha: .72),
                                    ),
                                  ),
                                ),
                              ),
                              if (!dots && events.length > limit)
                                Flexible(
                                  child: Text(
                                    '+${events.length - limit}',
                                    style: TextStyle(
                                      color: muted,
                                      fontSize: 11,
                                      fontWeight: FontWeight.w600,
                                    ),
                                  ),
                                ),
                            ],
                          ),
                          if (dots && events.isNotEmpty)
                            FittedBox(
                              fit: BoxFit.scaleDown,
                              child: Row(
                                children: [
                                  for (final m in events.take(3))
                                    Padding(
                                      padding: const EdgeInsets.all(1.5),
                                      child: Icon(
                                        Icons.circle,
                                        size: 7,
                                        color: _RoomType.of(
                                          widget.app,
                                          m,
                                        ).color,
                                      ),
                                    ),
                                ],
                              ),
                            )
                          else ...[
                            for (final m in events.take(limit))
                              _eventTag(m, () => details(m)),
                          ],
                        ],
                      ),
                    ),
                  ),
                ),
              );
            },
          );
        }

        final grid = surface(
          Column(
            children: [
              Row(
                children: [
                  Expanded(
                    child: Text(
                      'Tháng ${first.month}, ${first.year}',
                      style: TextStyle(
                        fontSize: compact
                            ? 18
                            : fit
                            ? 20
                            : 22,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                  ),
                  for (final i in [-1, 1])
                    Padding(
                      padding: const EdgeInsets.only(left: 6),
                      child: IconButton(
                        style: IconButton.styleFrom(
                          backgroundColor: tile,
                          minimumSize: const Size(38, 38),
                        ),
                        tooltip: i < 0 ? 'Tháng trước' : 'Tháng sau',
                        onPressed: () =>
                            pick(DateTime.utc(first.year, first.month + i)),
                        icon: Icon(
                          i < 0 ? Icons.chevron_left : Icons.chevron_right,
                          size: 20,
                        ),
                      ),
                    ),
                ],
              ),
              SizedBox(height: fit ? 6 : 15),
              Row(
                children: [
                  for (final day in ['T2', 'T3', 'T4', 'T5', 'T6', 'T7', 'CN'])
                    Expanded(
                      child: Center(
                        child: Text(
                          day,
                          style: TextStyle(
                            color: muted,
                            fontWeight: FontWeight.bold,
                            fontSize: 12,
                          ),
                        ),
                      ),
                    ),
                ],
              ),
              const SizedBox(height: 9),
              if (fit)
                Expanded(
                  child: LayoutBuilder(
                    builder: (context, bounds) => dayGrid(bounds.maxHeight),
                  ),
                )
              else
                dayGrid(null),
            ],
          ),
          padding: compact
              ? 9
              : short
              ? 14
              : 18,
        );
        Widget side(double? height) {
          // Keep at least one upcoming row visible, even on short laptops.
          final maxDayHeight = height == null
              ? null
              : height - gap - (short ? 112 : 140);
          // Reserve the date heading and booking fields before counting complete rows.
          final formHeight = short ? 250.0 : 266.0;
          final visibleRows = maxDayHeight == null
              ? 0
              : ((maxDayHeight - formHeight) / dayRowHeight).floor().clamp(
                  1,
                  3,
                );
          final selectedDay = agenda(
            '${_weekdayName(selected)}, ${selected.day}/${selected.month}/${selected.year}',
            byDay[selected] ?? [],
            book: true,
            maxItemsHeight: maxDayHeight == null
                ? null
                : canBook
                ? visibleRows * dayRowHeight
                : maxDayHeight * .55,
          );
          final next = agenda('Sắp diễn ra', upcoming.take(5).toList());
          return Column(
            key: const ValueKey('calendar-side'),
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              if (maxDayHeight == null)
                selectedDay
              else
                ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: maxDayHeight),
                  child: SingleChildScrollView(
                    primary: false,
                    child: selectedDay,
                  ),
                ),
              SizedBox(height: gap),
              if (fit) Expanded(child: next) else next,
            ],
          );
        }

        Widget columns(double? height) => Row(
          crossAxisAlignment: fit
              ? CrossAxisAlignment.stretch
              : CrossAxisAlignment.start,
          children: [
            Expanded(child: grid),
            SizedBox(width: gap),
            SizedBox(width: sideWidth, child: side(height)),
          ],
        );
        return SingleChildScrollView(
          key: const ValueKey('calendar-page'),
          child: SizedBox(
            height: fit ? b.maxHeight.clamp(500.0, 900.0) : null,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Wrap(
                  alignment: WrapAlignment.spaceBetween,
                  runSpacing: 14,
                  spacing: 12,
                  crossAxisAlignment: WrapCrossAlignment.center,
                  children: [
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          'Lịch họp',
                          style: TextStyle(
                            fontSize: short ? 25 : 28,
                            fontWeight: FontWeight.w800,
                            letterSpacing: -1.1,
                          ),
                        ),
                        const SizedBox(height: 2),
                        Text(
                          '${inMonth.length} cuộc họp trong tháng ${first.month} · Giờ Việt Nam',
                          style: TextStyle(color: muted, fontSize: 13),
                        ),
                      ],
                    ),
                    Wrap(
                      spacing: 8,
                      runSpacing: 8,
                      crossAxisAlignment: WrapCrossAlignment.center,
                      children: [
                        IconButton(
                          tooltip: list ? 'Tháng' : 'Danh sách',
                          onPressed: () => setState(() => list = !list),
                          style: IconButton.styleFrom(
                            foregroundColor: accent,
                            backgroundColor: base,
                            minimumSize: const Size.square(44),
                            side: BorderSide(color: _line(context)),
                            shape: RoundedRectangleBorder(
                              borderRadius: BorderRadius.circular(14),
                            ),
                          ),
                          icon: Icon(
                            list
                                ? Icons.calendar_month_rounded
                                : Icons.view_agenda_outlined,
                            size: 21,
                          ),
                        ),
                        FilledButton.icon(
                          style: FilledButton.styleFrom(
                            backgroundColor: accent,
                            foregroundColor: Theme.of(context)
                                .colorScheme
                                .onPrimary,
                            minimumSize: const Size(112, 44),
                            shape: const StadiumBorder(),
                          ),
                          onPressed: () {
                            pick(today);
                            setState(() => list = false);
                          },
                          icon: const Icon(Icons.today_rounded, size: 18),
                          label: const Text('Hôm nay'),
                        ),
                      ],
                    ),
                  ],
                ),
                SizedBox(height: gap),
                if (list)
                  agenda('Sắp diễn ra', upcoming)
                else if (fit)
                  Expanded(
                    child: LayoutBuilder(
                      builder: (context, bounds) => columns(bounds.maxHeight),
                    ),
                  )
                else if (wide)
                  columns(null)
                else ...[
                  grid,
                  const SizedBox(height: 16),
                  side(null),
                ],
              ],
            ),
          ),
        );
      },
    );
  }

  Widget _eventTag(JsonMap meeting, VoidCallback open) {
    final type = _RoomType.of(widget.app, meeting);
    return Tooltip(
      message:
          "${type.label} · ${_scheduleClock(meeting['startsAt'])} · ${meeting['title']}",
      child: InkWell(
        onTap: open,
        child: Container(
          width: double.infinity,
          height: 19,
          alignment: Alignment.centerLeft,
          padding: const EdgeInsets.symmetric(horizontal: 6),
          margin: const EdgeInsets.only(top: 3),
          decoration: BoxDecoration(
            color: type.color,
            borderRadius: BorderRadius.circular(6),
          ),
          child: Text(
            meeting['title'],
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(
              color: type.ink,
              fontSize: 11,
              fontWeight: FontWeight.w700,
            ),
          ),
        ),
      ),
    );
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
    if (widget.full && known) return widget.layout(month(canBook), null);
    final calendar = Material(
      key: const ValueKey('lobby-week-schedule'),
      color: Theme.of(context).colorScheme.surface,
      borderRadius: BorderRadius.circular(20),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          mainAxisSize: MainAxisSize.min,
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
                        fontSize: 44,
                        height: 1.15,
                        fontWeight: FontWeight.w800,
                        color: Theme.of(context).colorScheme.primary,
                      ),
                    ),
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Tooltip(
                    message: 'Mở lịch tháng',
                    child: InkWell(
                      onTap: widget.openCalendar == null
                          ? null
                          : () => widget.openCalendar!(selected),
                      borderRadius: BorderRadius.circular(10),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(
                            children: [
                              Flexible(
                                child: Text(
                                  '${_weekdayName(selected)},',
                                  style: const TextStyle(
                                    fontWeight: FontWeight.bold,
                                    fontSize: 17,
                                  ),
                                ),
                              ),
                              if (widget.openCalendar != null)
                                const Padding(
                                  padding: EdgeInsets.only(left: 4),
                                  child: Icon(Icons.north_east, size: 14),
                                ),
                            ],
                          ),
                          Text(
                            'Tháng ${selected.month}, ${selected.year}',
                            style: TextStyle(color: _muted(context)),
                          ),
                        ],
                      ),
                    ),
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
            const SizedBox(height: 8),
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
                                    minHeight: 36,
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
              SizedBox(
                height: 28,
                child: Align(
                  alignment: Alignment.centerRight,
                  child: TextButton(
                    onPressed: () => setState(() {
                      selected = today;
                      week = today.subtract(Duration(days: today.weekday - 1));
                    }),
                    style: TextButton.styleFrom(padding: EdgeInsets.zero),
                    child: const Text('Hôm nay'),
                  ),
                ),
              )
            else
              Divider(height: 16, color: _line(context)),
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
              Flexible(
                child: ConstrainedBox(
                  constraints: const BoxConstraints(maxHeight: 64 * 2 + 8),
                  child: _SmoothViewSwitcher(
                    child: SingleChildScrollView(
                      key: ValueKey('lobby-agenda-${_dayKey(selected)}'),
                      primary: false,
                      child: Column(
                        children: [
                          for (final (index, meeting) in entries.indexed)
                            _FadeSlideIn(
                              delay: Duration(milliseconds: index * 45),
                              child: Padding(
                                padding: EdgeInsets.only(
                                  bottom: index == entries.length - 1 ? 0 : 8,
                                ),
                                child: Material(
                              color:
                                  Theme.of(context).brightness ==
                                      Brightness.dark
                                  ? _elevated(context)
                                  : const Color(0xfff6f6f6),
                              borderRadius: BorderRadius.circular(16),
                              child: InkWell(
                                key: ValueKey(
                                  'schedule-meeting-${meeting['joinCode']}',
                                ),
                                borderRadius: BorderRadius.circular(16),
                                onTap: () => _details(
                                  code: meeting['joinCode'] as String,
                                ),
                                child: Padding(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 14,
                                    vertical: 8,
                                  ),
                                  child: Row(
                                    children: [
                                      Tooltip(
                                        message:
                                            '${_scheduleClock(meeting['startsAt'])} · Giờ Việt Nam',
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
                                        height: 48,
                                        margin: const EdgeInsets.symmetric(
                                          horizontal: 14,
                                        ),
                                        decoration: BoxDecoration(
                                          color: _RoomType.of(
                                            widget.app,
                                            meeting,
                                          ).color,
                                          borderRadius: BorderRadius.circular(
                                            4,
                                          ),
                                        ),
                                      ),
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment:
                                              CrossAxisAlignment.start,
                                          children: [
                                            Text(
                                              meeting['title'] as String? ?? '',
                                              maxLines: 1,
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
                                                  _RoomType.of(
                                                    widget.app,
                                                    meeting,
                                                  ).icon,
                                                  size: 16,
                                                  color: _muted(context),
                                                ),
                                                const SizedBox(width: 5),
                                                Flexible(
                                                  child: Text(
                                                    _RoomType.of(
                                                      widget.app,
                                                      meeting,
                                                    ).label,
                                                    maxLines: 1,
                                                    overflow:
                                                        TextOverflow.ellipsis,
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
    return widget.layout(
      widget.full ? SingleChildScrollView(child: calendar) : calendar,
      canBook ? () => _details() : null,
    );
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
