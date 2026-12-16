import 'package:material_ui/material_ui.dart';

const _types = {
  'MEETING': (
    color: Color(0xff208ac0),
    icon: Icons.groups_outlined,
    label: 'Họp nhóm',
    hint: 'Trao đổi công việc, thảo luận và làm việc nhóm. Một ô nổi bên cạnh màn hình chính.',
  ),
  'PERSONAL': (
    color: Color(0xff16886d),
    icon: Icons.lock_person_outlined,
    label: 'Cá nhân',
    hint: 'Phỏng vấn, trò chuyện cặp đôi, họp riêng. Tối đa 2 người, kể cả chủ phòng.',
  ),
  'SOCIAL': (
    color: Color(0xffdb5384),
    icon: Icons.sports_esports_outlined,
    label: 'Giải trí',
    hint: 'Gặp mặt bạn bè, giao lưu và chơi mini game. Lưới hiển thị tối đa 12 ô.',
  ),
  'CLASSROOM': (
    color: Color(0xff8760d4),
    icon: Icons.school_outlined,
    label: 'Giảng dạy',
    hint: 'Học trực tuyến, đào tạo và hướng dẫn. Ba ô thành viên bên phải.',
  ),
  'WEBINAR': (
    color: Color(0xffd98221),
    icon: Icons.co_present_outlined,
    label: 'Hội thảo',
    hint: 'Thuyết trình, hội nghị và sự kiện trực tuyến. Năm ô thành viên phía trên.',
  ),
};

class RoomTypePicker extends StatelessWidget {
  const RoomTypePicker(
    this.value,
    this.onChanged, {
    this.showHint = true,
    super.key,
  });
  static IconData icon(String code) => _types[code]!.icon;
  static Color color(String code) => _types[code]!.color;
  static String label(String? code) =>
      (_types[code] ?? _types['MEETING']!).label;

  final String value;
  final ValueChanged<String>? onChanged;
  final bool showHint;

  @override
  Widget build(BuildContext context) {
    final choice = _types[value]!;
    final theme = Theme.of(context);
    final primary = theme.colorScheme.primary;
    return Column(
      key: const ValueKey('room-type-picker'),
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          children: [
            Icon(choice.icon, color: choice.color, size: 22),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                choice.label,
                style: theme.textTheme.bodyMedium?.copyWith(
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ],
        ),
        const SizedBox(height: 10),
        Row(
          spacing: 6,
          children: [
            for (final entry in _types.entries)
              Expanded(
                child: SizedBox(
                  height: 44,
                  child: IconButton(
                    key: ValueKey('room-type-${entry.key}'),
                    tooltip: entry.value.label,
                    isSelected: value == entry.key,
                    onPressed: onChanged == null
                        ? null
                        : () => onChanged!(entry.key),
                    icon: Icon(entry.value.icon),
                    style: IconButton.styleFrom(
                      padding: EdgeInsets.zero,
                      foregroundColor: entry.value.color,
                      backgroundColor: value == entry.key
                          ? primary.withValues(alpha: .12)
                          : Colors.transparent,
                      side: BorderSide(
                        color: value == entry.key
                            ? primary
                            : Colors.transparent,
                      ),
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(12),
                      ),
                    ),
                  ),
                ),
              ),
          ],
        ),
        if (showHint) ...[
          const SizedBox(height: 6),
          Text(choice.hint, style: theme.textTheme.bodySmall),
        ],
      ],
    );
  }
}
