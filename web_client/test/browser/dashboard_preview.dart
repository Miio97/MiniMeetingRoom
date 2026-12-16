// Test-only browser fixture. This entrypoint is never used by lib/main.dart.
import 'package:material_ui/material_ui.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';
import 'package:minimeeting_web/ui/meeting_app.dart';

class _DashboardPreview extends AppController {
  _DashboardPreview() : super(ApiClient(Uri.parse('https://fixture.invalid'))) {
    user = {'id': 1, 'username': 'preview', 'displayName': 'Minh Anh'};
    signal.connected = true;
    catalogLoaded = true;
    catalog = [
      {
        'name': 'Họp nhóm sản phẩm',
        'code': 'MMR-ABCD2345EFGH6789',
        'people': 4,
        'capacity': 10,
        'status': 'OPEN',
      },
    ];
  }
  final extra = <JsonMap>[];
  @override
  Future<JsonMap> readSchedule({String? day}) async {
    final now = DateTime.now().toUtc();
    final today = now
        .add(const Duration(hours: 7))
        .toIso8601String()
        .substring(0, 10);
    final start = now.add(const Duration(minutes: 30));
    return {
      'date': day ?? today,
      'earliestDate': today,
      'slots': ['${day ?? today}T03:00:00Z'],
      'meetings': [
        {
          'title': 'Họp kế hoạch sản phẩm',
          'joinCode': 'MMR-ABCD2345EFGH6789',
          'startsAt': start.toIso8601String(),
          'endsAt': start.add(const Duration(hours: 1)).toIso8601String(),
        },
        {
          'title': 'Trao đổi với nhóm thiết kế',
          'joinCode': 'MMR-EFGH2345ABCD6789',
          'startsAt': start.add(const Duration(hours: 2)).toIso8601String(),
          'endsAt': start.add(const Duration(hours: 3)).toIso8601String(),
        },
        ...extra,
      ],
    };
  }

  @override
  Future<void> loadSchedule({String? day, bool refresh = false}) async {
    schedule = await readSchedule(day: day);
  }

  @override
  Future<void> bookSchedule(String title, String start, String end, [String pin = '', String roomType = 'MEETING']) async {
    extra.add({
      'title': title,
      'joinCode': 'MMR-TEST2345EFGH6789',
      'startsAt': start,
      'endsAt': end,
    });
    await loadSchedule(day: schedule?['date']);
  }
}

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(MeetingApp(controller: _DashboardPreview()));
}
