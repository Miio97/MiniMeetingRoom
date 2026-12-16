import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';
import 'package:minimeeting_web/ui/meeting_app.dart';

DateTime vietnamDay(DateTime instant) {
  final day = instant.toUtc().add(const Duration(hours: 7));
  return DateTime.utc(day.year, day.month, day.day);
}

String keyDay(DateTime day) => day.toIso8601String().substring(0, 10);

class CalendarController extends AppController {
  CalendarController() : super(ApiClient(Uri.parse('https://meeting.test'))) {
    user = {'id': 11, 'username': 'minh', 'displayName': 'Minh Anh'};
    signal.connected = true;
    catalogLoaded = true;
  }
  final days = <String?>[];
  final items = <JsonMap>[];
  String? openedCode, openedPin;
  bool fail = false;
  Completer<JsonMap>? pending;
  JsonMap data(String? day) => {
    'date': day ?? keyDay(vietnamDay(DateTime.now())),
    'earliestDate': keyDay(vietnamDay(DateTime.now())),
    'slots': ['${day ?? keyDay(vietnamDay(DateTime.now()))}T03:00:00Z'],
    'meetings': items,
  };
  @override
  Future<JsonMap> readSchedule({String? day}) async {
    days.add(day);
    if (pending != null) return pending!.future;
    if (fail) throw const MeetingException('CONNECTION_CLOSED');
    return data(day);
  }

  @override
  Future<void> loadSchedule({String? day, bool refresh = false}) async {
    schedule = await readSchedule(day: day);
  }

  @override
  Future<void> bookSchedule(String title, String start, String end, [String pin = '', String roomType = 'MEETING']) async {
    items.add({
      'title': title,
      'joinCode': 'MMR-ABCD2345EFGH6789',
      'startsAt': start,
      'endsAt': end,
      'reserved': true,
    });
    await loadSchedule(day: schedule?['date']);
  }

  @override
  Future<void> openSchedule(String code, String pin) async {
    openedCode = code;
    openedPin = pin;
  }
}

void main() {
  late CalendarController app;
  setUpAll(() async {
    await (FontLoader(
      'Noto Sans',
    )..addFont(rootBundle.load('assets/fonts/NotoSans.ttf'))).load();
  });
  setUp(() => app = CalendarController());
  tearDown(() => app.dispose());
  Future<void> render(WidgetTester t, Size size) async {
    await t.binding.setSurfaceSize(size);
    await t.pumpWidget(MeetingApp(controller: app));
    await t.pumpAndSettle();
  }

  Future<void> tap(WidgetTester t, Finder f) async {
    await t.ensureVisible(f);
    await t.pumpAndSettle();
    await t.tap(f);
    await t.pumpAndSettle();
  }

  Finder calendar() => find.byKey(const ValueKey('lobby-week-schedule'));
  testWidgets(
    'Week selection uses Vietnam dates and does not fetch seven times',
    (t) async {
      final today = vietnamDay(DateTime.now());
      final start = today.add(
        const Duration(hours: 3),
      ); // UTC 03:00 is 10:00 in Vietnam.
      app.items.add({
        'title': 'Họp thiết kế',
        'joinCode': 'code',
        'startsAt': start.toIso8601String(),
        'endsAt': start.add(const Duration(hours: 1)).toIso8601String(),
      });
      await render(t, const Size(1440, 900));
      expect(find.text('Họp thiết kế'), findsOneWidget);
      expect(find.text('10:00'), findsOneWidget);
      expect(find.byTooltip('10:00 – 11:00 · Giờ Việt Nam'), findsOneWidget);
      expect(find.text('Hôm nay'), findsNothing);
      expect(app.days, hasLength(1));
      await tap(t, find.byTooltip('Tuần sau'));
      final next = today.add(const Duration(days: 7));
      expect(
        find.byKey(ValueKey('schedule-day-${keyDay(next)}')),
        findsOneWidget,
      );
      expect(
        find.text('Không có lịch sắp tới trong ngày này.'),
        findsOneWidget,
      );
      await tap(t, find.text('Hôm nay'));
      expect(find.text('Họp thiết kế'), findsOneWidget);
      expect(app.days, hasLength(1));
      await t.pumpWidget(const SizedBox());
    },
  );
  testWidgets('Booking inherits the selected date and refreshes the calendar', (
    t,
  ) async {
    await render(t, const Size(390, 844));
    await tap(t, find.byTooltip('Tuần sau'));
    final selected = keyDay(
      vietnamDay(DateTime.now()).add(const Duration(days: 7)),
    );
    await tap(t, find.widgetWithText(OutlinedButton, 'Đặt lịch'));
    expect(app.days.last, selected);
    await t.enterText(
      find
          .descendant(
            of: find.byType(AlertDialog),
            matching: find.byType(TextField),
          )
          .first,
      'Họp kế hoạch',
    );
    await tap(t, find.widgetWithText(FilledButton, 'Đặt lịch'));
    expect(app.items.single['title'], 'Họp kế hoạch');
    await tap(t, find.text('Đóng'));
    expect(find.text('Họp kế hoạch'), findsOneWidget);
    await t.pumpWidget(const SizedBox());
  });
  testWidgets('Meeting details preserve code and require PIN before opening', (
    t,
  ) async {
    final start = vietnamDay(DateTime.now()).add(const Duration(hours: 3));
    app.items.add({
      'title': 'Họp nhóm',
      'joinCode': 'existing',
      'startsAt': start.toIso8601String(),
      'endsAt': start.add(const Duration(hours: 1)).toIso8601String(),
    });
    await render(t, const Size(390, 844));
    await tap(t, find.byKey(const ValueKey('schedule-meeting-existing')));
    await tap(t, find.widgetWithText(FilledButton, 'Mở phòng'));
    expect(app.openedCode, isNull);
    await t.enterText(
      find
          .descendant(
            of: find.byType(AlertDialog),
            matching: find.byType(TextField),
          )
          .last,
      '1234',
    );
    await tap(t, find.widgetWithText(FilledButton, 'Mở phòng'));
    expect(app.openedCode, 'existing');
    expect(app.openedPin, '1234');
    await t.pumpWidget(const SizedBox());
  });
  testWidgets(
    'Loading, failure, retry and offline cannot look like an empty calendar',
    (t) async {
      app.pending = Completer<JsonMap>();
      await render(t, const Size(390, 844));
      expect(find.text('Đang tải lịch hẹn…'), findsOneWidget);
      expect(find.text('Không có lịch sắp tới trong ngày này.'), findsNothing);
      final response = app.pending!;
      app.pending = null;
      app.fail = true;
      response.completeError(const MeetingException('CONNECTION_CLOSED'));
      await t.pumpAndSettle();
      expect(find.text('Không tải được lịch hẹn.'), findsOneWidget);
      app.fail = false;
      await tap(t, find.text('Thử lại lịch hẹn'));
      expect(
        find.text('Không có lịch sắp tới trong ngày này.'),
        findsOneWidget,
      );
      app.signal.connected = false;
      await render(t, const Size(390, 844));
      expect(find.text('Kết nối lại máy chủ để xem lịch hẹn.'), findsOneWidget);
      expect(find.text('Không có lịch sắp tới trong ngày này.'), findsNothing);
      expect(
        t
            .widget<OutlinedButton>(
              find.widgetWithText(OutlinedButton, 'Đặt lịch'),
            )
            .onPressed,
        isNull,
      );
      await t.pumpWidget(const SizedBox());
    },
  );
  testWidgets(
    'Dashboard calendar fits narrow, zoomed and wide viewports in both themes',
    (t) async {
      final start = vietnamDay(DateTime.now()).add(const Duration(hours: 3));
      app.items.add({
        'title': 'Họp nhóm với tên tiếng Việt rất dài ' * 6,
        'joinCode': 'long',
        'startsAt': start.toIso8601String(),
        'endsAt': start.add(const Duration(hours: 1)).toIso8601String(),
      });
      app.catalog = [
        {'name': 'Đã kết thúc', 'status': 'CLOSED'},
      ];
      for (final dark in [false, true]) {
        app.darkMode = dark;
        for (final size in [
          const Size(320, 568),
          const Size(360, 800),
          const Size(390, 844),
          const Size(414, 896),
          const Size(768, 1024),
          const Size(1024, 768),
          const Size(1183, 720),
          const Size(1184, 720),
          const Size(1185, 720),
          const Size(1280, 720),
          const Size(1366, 768),
          const Size(1440, 900),
          const Size(1920, 1080),
          const Size(640, 360),
        ]) {
          await render(t, size);
          expect(calendar(), findsOneWidget);
          expect(t.takeException(), isNull, reason: '$size dark=$dark');
          expect(find.text('Đã kết thúc'), findsNothing);
        }
      }
      await t.pumpWidget(const SizedBox());
    },
  );
}
