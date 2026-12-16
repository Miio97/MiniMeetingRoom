part of 'meeting_app.dart';

enum _RoomType {
  meeting('MEETING'),
  personal('PERSONAL'),
  social('SOCIAL'),
  classroom('CLASSROOM'),
  webinar('WEBINAR');

  const _RoomType(this.code);
  final String code;
  String get label => RoomTypePicker.label(code);
  IconData get icon => RoomTypePicker.icon(code);
  Color get color => RoomTypePicker.color(code);
  Color get ink =>
      color.computeLuminance() > .18 ? const Color(0xff071622) : Colors.white;

  static _RoomType of(AppController app, JsonMap entry) {
    final type = switch (app.roomTypeOf(entry)) {
      'EDUCATION' => 'CLASSROOM',
      'PRESENTATION' => 'WEBINAR',
      'ENTERTAINMENT' => 'SOCIAL',
      final code => code,
    };
    return values.where((e) => e.code == type).firstOrNull ?? meeting;
  }
}

class _TypePicker extends StatelessWidget {
  const _TypePicker(this.value, this.onChanged, {this.showHint = true});
  final bool showHint;
  final _RoomType value;
  final ValueChanged<_RoomType>? onChanged;

  @override
  Widget build(BuildContext context) => RoomTypePicker(
    value.code,
    onChanged == null
        ? null
        : (code) => onChanged!(
            _RoomType.values.firstWhere((type) => type.code == code),
          ),
    showHint: showHint,
  );
}
