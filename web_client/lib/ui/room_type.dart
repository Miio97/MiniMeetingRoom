part of 'meeting_app.dart';

enum _RoomType {
  social('SOCIAL', 'Giao lưu', Icons.sports_esports_outlined, 0xffca5c92),
  classroom('CLASSROOM', 'Giảng dạy', Icons.school_outlined, 0xff3765a8),
  webinar('WEBINAR', 'Hội thảo', Icons.campaign_outlined, 0xffc57839),
  meeting('MEETING', 'Họp thông thường', Icons.videocam_outlined, 0xff298bca),
  education('EDUCATION', 'Học tập', Icons.school_outlined, 0xff1d3975),
  team('TEAM', 'Làm việc nhóm', Icons.groups_outlined, 0xff36bea2),
  development(
    'DEVELOPMENT',
    'Lập trình',
    Icons.laptop_mac_outlined,
    0xff8055cd,
  ),
  presentation(
    'PRESENTATION',
    'Thuyết trình',
    Icons.bar_chart_rounded,
    0xffed6d7a,
  ),
  idea('IDEA', 'Thảo luận ý tưởng', Icons.lightbulb_outline, 0xffedac35),
  interview('INTERVIEW', 'Phỏng vấn', Icons.work_outline, 0xff98644a),
  entertainment(
    'ENTERTAINMENT',
    'Giải trí',
    Icons.sports_esports_outlined,
    0xffd33b96,
  ),
  schedule('SCHEDULE', 'Lịch hẹn', Icons.calendar_month_outlined, 0xffed722e),
  personal('PERSONAL', 'Phòng cá nhân', Icons.person_outline, 0xff539445);

  const _RoomType(this.code, this.label, this.icon, this.value);
  final String code, label;
  final IconData icon;
  final int value;
  Color get color => Color(value);
  Color get ink =>
      color.computeLuminance() > .18 ? const Color(0xff071622) : Colors.white;

  static _RoomType of(AppController app, JsonMap entry) {
    final type = app.roomTypeOf(entry);
    return values.where((e) => e.code == type).firstOrNull ?? meeting;
  }
}

class _TypePicker extends StatelessWidget {
  const _TypePicker(this.value, this.onChanged);
  final _RoomType value;
  final ValueChanged<_RoomType>? onChanged;

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.start,
    children: [
      Semantics(
        liveRegion: true,
        child: Row(
          children: [
            Icon(value.icon, color: value.color, size: 20),
            const SizedBox(width: 7),
            Flexible(
              child: Text(
                value.label,
                style: const TextStyle(
                  fontSize: 14,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ],
        ),
      ),
      const SizedBox(height: 6),
      LayoutBuilder(
        builder: (ctx, b) {
          final columns = b.maxWidth >= 300 ? 10 : 5;
          final width = math.min(44.0, b.maxWidth / columns);
          return Wrap(
            runSpacing: 4,
            children: [
              for (final type in _RoomType.values)
                Semantics(
                  button: true,
                  selected: type == value,
                  label: type.label,
                  child: Tooltip(
                    message: type.label,
                    excludeFromSemantics: true,
                    waitDuration: const Duration(milliseconds: 150),
                    child: InkWell(
                      key: ValueKey('room-type-${type.code}'),
                      borderRadius: BorderRadius.circular(18),
                      onTap: onChanged == null ? null : () => onChanged!(type),
                      child: SizedBox(
                        width: width,
                        height: columns == 5 ? 40 : 36,
                        child: Center(
                          child: Container(
                            width: math.min(32, width - 1),
                            height: math.min(32, width - 1),
                            padding: const EdgeInsets.all(2),
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              border: Border.all(
                                width: 2,
                                color: type == value
                                    ? type.color
                                    : Colors.transparent,
                              ),
                            ),
                            child: DecoratedBox(
                              decoration: BoxDecoration(
                                color: type.color,
                                shape: BoxShape.circle,
                              ),
                              child: type == value
                                  ? Icon(
                                      Icons.check_rounded,
                                      size: 15,
                                      color: type.ink,
                                    )
                                  : const SizedBox.expand(),
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
            ],
          );
        },
      ),
    ],
  );
}
