import 'package:material_ui/material_ui.dart';

const _types = {
  'MEETING': (
    Icons.groups_outlined,
    'Họp nhóm',
    'Trao đổi công việc, thảo luận và làm việc nhóm.',
    'Một ô nổi bên cạnh màn hình chính.',
  ),
  'PERSONAL': (
    Icons.people_outline,
    'Cá nhân',
    'Phỏng vấn, trò chuyện cặp đôi, họp riêng.',
    'Tối đa 2 người, kể cả chủ phòng.',
  ),
  'SOCIAL': (
    Icons.sports_esports_outlined,
    'Giải trí',
    'Gặp mặt bạn bè, giao lưu và chơi mini game.',
    'Lưới hiển thị tối đa 12 ô.',
  ),
  'CLASSROOM': (
    Icons.school_outlined,
    'Giảng dạy',
    'Học trực tuyến, đào tạo và hướng dẫn.',
    'Ba ô thành viên bên phải.',
  ),
  'WEBINAR': (
    Icons.campaign_outlined,
    'Hội thảo',
    'Thuyết trình, hội nghị và sự kiện trực tuyến.',
    'Năm ô thành viên phía trên.',
  ),
};

class RoomTypePicker extends StatelessWidget {
  const RoomTypePicker(this.value, this.onChanged, {super.key});
  static String label(String? code) =>
      (_types[code] ?? _types['MEETING']!).$2;

  final String value;
  final ValueChanged<String>? onChanged;

  @override
  Widget build(BuildContext context) {
    final choice = _types[value]!;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        DropdownButtonFormField<String>(
          initialValue: value,
          isExpanded: true,
          decoration: const InputDecoration(labelText: 'Loại phòng'),
          items: [
            for (final entry in _types.entries)
              DropdownMenuItem(
                value: entry.key,
                child: Row(
                  children: [
                    Icon(entry.value.$1, size: 20),
                    const SizedBox(width: 10),
                    Text(entry.value.$2),
                  ],
                ),
              ),
          ],
          onChanged: onChanged == null ? null : (v) => onChanged!(v!),
        ),
        const SizedBox(height: 6),
        Text(choice.$3, style: Theme.of(context).textTheme.bodySmall),
        Text(
          choice.$4,
          style: TextStyle(color: Theme.of(context).colorScheme.primary),
        ),
      ],
    );
  }
}
