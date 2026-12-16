import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';
import 'package:minimeeting_web/ui/meeting_app.dart';

import 'workspace_pump.dart';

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
  bool? bookedPin;
  String? openedCode;
  String? openedPin;
  int openWindowMinutes = 10;
  String? requestedPinCode;
  String? savedPin = '012345';
  @override
  Future<void> resetSchedulePin(String code) async {
    expect(code, 'MMR-DETAILS');
    savedPin = '045678';
  }

  @override
  Future<String> viewRoomPin(String code) async {
    requestedPinCode = code;
    if (savedPin == null) throw const MeetingException('PIN_UNAVAILABLE');
    return savedPin!;
  }

  bool fail = false;
  Completer<JsonMap>? pending;
  JsonMap data(String? day) => {
    'openWindowMinutes': openWindowMinutes,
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
  Future<void> bookSchedule(
    String title,
    String start, {
    String roomType = 'MEETING',
    bool requirePin = true,
  }) async {
    bookedPin = requirePin;
    items.add({
      'title': title,
      'roomType': roomType,
      'joinCode': 'MMR-ABCD2345EFGH6789',
      'startsAt': start,
      'reserved': true,
    });
    await loadSchedule(day: schedule?['date']);
  }

  @override
  Future<void> changeSchedule(
    String code, {
    String? title,
    String? start,
    String? roomType,
  }) async {
    if (title == null) {
      items.removeWhere((m) => m['joinCode'] == code);
    } else {
      items.singleWhere((m) => m['joinCode'] == code).addAll({
        'title': title,
        'roomType': ?roomType,
        'startsAt': start,
      });
    }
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
    await t.pumpWorkspace();
  }

  Future<void> tap(WidgetTester t, Finder f) async {
    await t.ensureVisible(f);
    await t.pumpWorkspace();
    await t.tap(f);
    await t.pumpWorkspace();
  }

  Finder calendar() => find.byKey(const ValueKey('lobby-week-schedule'));
  testWidgets('Lobby balances margins and scrolls only after two meetings', (
    t,
  ) async {
    final today = vietnamDay(DateTime.now());
    for (var i = 0; i < 3; i++) {
      final start = today.add(Duration(hours: 2 + i));
      app.items.add({
        'title': 'Meeting $i',
        'joinCode': 'meet$i',
        'startsAt': start.toIso8601String(),
      });
    }
    for (final width in [1024.0, 1366.0, 1536.0, 1920.0]) {
      await render(t, Size(width, 800));
      final hero = t.getRect(find.byKey(const ValueKey('lobby-hero')));
      final week = t.getRect(calendar());
      expect(hero.left, closeTo(width - week.right, .01));
      expect(hero.left, greaterThanOrEqualTo(32));
      expect(hero.bottom, week.bottom);
      expect(hero.top, week.top);
      expect(find.text('Meeting 1').hitTestable(), findsOneWidget);
      expect(find.text('Meeting 2').hitTestable(), findsNothing);
    }
    await t.drag(find.text('Meeting 1'), const Offset(0, -100));
    await t.pumpWorkspace();
    expect(find.text('Meeting 2').hitTestable(), findsOneWidget);
    expect(find.byTooltip('Tuần sau').hitTestable(), findsOneWidget);
    await t.pumpWidget(const SizedBox());
  });
  testWidgets(
    'Quick entry shows each room type and keeps selected code on reload',
    (t) async {
      await render(t, const Size(1440, 900));
      await tap(t, find.byTooltip('Lịch'));
      await tap(t, find.byTooltip('Tháng sau'));
      const names = {
        'MEETING': 'Họp nhóm',
        'PERSONAL': 'Cá nhân',
        'SOCIAL': 'Giải trí',
        'CLASSROOM': 'Giảng dạy',
        'WEBINAR': 'Hội thảo',
      };
      for (final e in names.entries) {
        await tap(t, find.byKey(ValueKey('room-type-${e.key}')));
        expect(find.text(e.value), findsOneWidget);
      }
      await t.enterText(
        find.byKey(const ValueKey('quick-title')),
        'Đọc mã nguồn',
      );
      await t.pumpWorkspace();
      await tap(t, find.byKey(const ValueKey('quick-add')));
      expect(app.bookedPin, isTrue);
      expect(app.items.single['roomType'], 'WEBINAR');
      expect(DateTime.parse(app.items.single['startsAt']).toUtc().hour, 2);
      await tap(t, find.byTooltip('Sảnh chính'));
      await tap(t, find.byTooltip('Lịch'));
      expect(find.byTooltip('Hội thảo'), findsWidgets);
      await t.pumpWidget(const SizedBox());
    },
  );
  testWidgets('Quick schedule allows explicitly disabling automatic PIN', (
    t,
  ) async {
    await render(t, const Size(1366, 768));
    await tap(t, find.byTooltip('Lịch'));
    await tap(t, find.byTooltip('Tháng sau'));
    final toggle = find.byKey(const ValueKey('quick-require-pin'));
    final pin = find.byKey(const ValueKey('quick-pin'));
    final add = find.byKey(const ValueKey('quick-add'));
    await t.enterText(find.byKey(const ValueKey('quick-title')), 'Họp nhóm');
    expect(pin, findsNothing);
    await tap(t, toggle);
    expect(pin, findsNothing);
    await tap(t, add);
    expect(app.bookedPin, isFalse);
    await t.pumpWidget(const SizedBox());
  });
  testWidgets('Instant room type changes without a participant limit field', (
    t,
  ) async {
    await render(t, const Size(1440, 900));
    await tap(t, find.text('Tạo phòng mới').first);
    expect(find.textContaining('Một ô nổi'), findsNothing);
    await tap(t, find.byKey(const ValueKey('room-type-PERSONAL')));
    expect(find.text('Cá nhân'), findsOneWidget);
    expect(find.textContaining('Số người tối đa'), findsNothing);
    await tap(t, find.byKey(const ValueKey('room-type-CLASSROOM')));
    expect(find.textContaining('Số người tối đa'), findsNothing);
    expect(find.text('Giảng dạy'), findsOneWidget);
    await tap(t, find.text('Yêu cầu PIN'));
    expect(find.text('PIN gồm 4–6 chữ số'), findsOneWidget);
    await tap(t, find.text('Yêu cầu PIN'));
    expect(find.text('PIN gồm 4–6 chữ số'), findsNothing);
    await tap(t, find.text('Hủy'));
    await t.pump(const Duration(milliseconds: 300));
    await t.pumpWidget(const SizedBox());
  });
  testWidgets('Desktop month keeps six weeks and booking in view', (t) async {
    final today = vietnamDay(DateTime.now());
    var month = DateTime.utc(today.year, today.month + 1);
    while (DateTime.utc(month.year, month.month + 1, 0).day +
            month.weekday -
            1 <=
        35) {
      month = DateTime.utc(month.year, month.month + 1);
    }
    for (var i = 0; i < 8; i++) {
      final event = month.add(Duration(hours: i + 2));
      app.items.add({
        'title': 'Cuộc họp $i',
        'joinCode': 'code$i',
        'startsAt': event.toIso8601String(),
      });
    }
    await render(t, const Size(1536, 744));
    await tap(t, find.byTooltip('Lịch'));
    for (
      var m = DateTime.utc(today.year, today.month);
      m.isBefore(month);
      m = DateTime.utc(m.year, m.month + 1)
    ) {
      await tap(t, find.byTooltip('Tháng sau'));
    }
    final last = month.add(Duration(days: 42 - month.weekday));
    final lastCell = find.byKey(ValueKey('month-day-${keyDay(last)}'));
    final grid = find.byKey(const ValueKey('month-grid'));
    final side = find.byKey(const ValueKey('calendar-side'));
    for (final size in [
      const Size(1536, 744),
      const Size(1366, 640),
      const Size(1280, 600),
      const Size(1024, 768),
      const Size(1440, 900),
      const Size(1920, 1080),
    ]) {
      await render(t, size);
      expect(t.takeException(), isNull, reason: size.toString());
      expect(t.getRect(grid).right, lessThan(t.getRect(side).left));
      expect(t.getRect(lastCell).bottom, closeTo(t.getRect(grid).bottom, .1));
      expect(t.getRect(side).bottom, lessThan(size.height));
      expect(lastCell.hitTestable(), findsOneWidget, reason: size.toString());
      expect(
        t.getRect(find.byKey(const ValueKey('quick-add'))).bottom,
        lessThan(t.getRect(find.text('Sắp diễn ra')).top),
      );
    }
    await tap(t, find.text('Xem tất cả'));
    expect(find.byTooltip('Tháng'), findsOneWidget);
    await tap(t, find.byTooltip('Tháng'));
    expect(lastCell.hitTestable(), findsOneWidget);
    await t.pumpWidget(const SizedBox());
  });
  testWidgets('Month navigation reuses one schedule request', (t) async {
    await render(t, const Size(1440, 900));
    await tap(t, find.byTooltip('Lịch'));
    expect(find.text('Đặt lịch'), findsNothing);
    expect(find.textContaining('60 phút · GMT+7'), findsNothing);
    expect(find.byIcon(Icons.ios_share_outlined), findsNothing);
    expect(find.byTooltip('Danh sách'), findsOneWidget);
    final count = app.days.length;
    await tap(t, find.byTooltip('Tháng sau'));
    expect(app.days.length, count);
    await tap(t, find.text('Hôm nay'));
    expect(find.text('Sắp diễn ra'), findsOneWidget);
    await render(t, const Size(320, 568));
    expect(t.takeException(), isNull);
    await t.pumpWidget(const SizedBox());
  });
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
      });
      await render(t, const Size(1440, 900));
      expect(find.text('Họp thiết kế'), findsOneWidget);
      expect(find.text('10:00'), findsOneWidget);
      expect(find.byTooltip('10:00 · Giờ Việt Nam'), findsOneWidget);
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
    expect(find.byType(DropdownButton<int>), findsNothing);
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
  testWidgets('Edit and cancel a reserved future meeting with confirmation', (
    t,
  ) async {
    await render(t, const Size(1440, 900));
    await tap(t, find.byTooltip('Tuần sau'));
    await tap(t, find.widgetWithText(OutlinedButton, 'Đặt lịch'));
    final input = find
        .descendant(
          of: find.byType(AlertDialog),
          matching: find.byType(TextField),
        )
        .first;
    await t.enterText(input, 'Phiên 1');
    await tap(t, find.widgetWithText(FilledButton, 'Đặt lịch'));
    await tap(t, find.byTooltip('Quản lý lịch hẹn'));
    await tap(t, find.text('Chỉnh sửa'));
    expect(find.byType(AlertDialog), findsNothing);
    expect(find.byKey(const ValueKey('quick-cancel-edit')), findsOneWidget);
    await t.enterText(find.byKey(const ValueKey('quick-title')), 'Phiên 2');
    await tap(t, find.byKey(const ValueKey('room-type-SOCIAL')));
    await tap(t, find.text('Lưu thay đổi'));
    expect(app.items.single['title'], 'Phiên 2');
    expect(app.items.single['roomType'], 'SOCIAL');
    expect(find.byKey(const ValueKey('quick-cancel-edit')), findsNothing);
    await tap(t, find.text('Phiên 2').first);
    await tap(t, find.text('Hủy lịch'));
    expect(app.items, isNotEmpty);
    await tap(t, find.text('Xác nhận hủy'));
    expect(app.items, isEmpty);
    await t.pumpWidget(const SizedBox());
  });
  testWidgets('Host can add a PIN to an upcoming unprotected meeting', (
    t,
  ) async {
    app.items.add({
      'title': 'Chưa bảo vệ',
      'joinCode': 'MMR-DETAILS',
      'startsAt': DateTime.now()
          .toUtc()
          .add(const Duration(days: 1))
          .toIso8601String(),
      'reserved': true,
      'hasPin': false,
    });
    app.savedPin = '';
    await render(t, const Size(1440, 900));
    await tap(t, find.byTooltip('Lịch'));
    await tap(t, find.text('Chưa bảo vệ').last);
    await tap(t, find.textContaining('Chưa có PIN'));
    expect(app.savedPin, isEmpty);
    await tap(t, find.text('Tạo PIN'));
    expect(find.textContaining('045678'), findsOneWidget);
    await t.pumpWidget(const SizedBox());
  });
  testWidgets(
    'Upcoming details copy the room code and separate cancellation from editing',
    (t) async {
      final start = DateTime.now().toUtc().add(const Duration(days: 1));
      app.items.add({
        'title': 'Thi CSDLNC',
        'joinCode': 'MMR-DETAILS',
        'startsAt': start.toIso8601String(),
        'roomType': 'CLASSROOM',
        'reserved': true,
        'hasPin': true,
      });
      final copied = <String>[];
      final messenger = t.binding.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
        if (call.method == 'Clipboard.setData') {
          copied.add(call.arguments['text']);
        }
        return null;
      });
      addTearDown(
        () => messenger.setMockMethodCallHandler(SystemChannels.platform, null),
      );
      await render(t, const Size(1440, 900));
      await tap(t, find.byTooltip('Lịch'));
      await tap(t, find.text('Thi CSDLNC').last);
      final dialog = find.byType(AlertDialog);
      expect(dialog, findsOneWidget);
      expect(find.text('Đóng'), findsNothing);
      expect(find.text('Nhấn để sao chép'), findsNothing);
      expect(find.text('Chưa đến giờ'), findsOneWidget);
      expect(
        t.getCenter(find.text('Hủy lịch')).dx,
        lessThan(t.getCenter(find.text('Chỉnh sửa')).dx),
      );
      expect(
        t.getCenter(find.text('Chỉnh sửa')).dx,
        lessThan(t.getCenter(find.text('Mở phòng')).dx),
      );
      await tap(
        t,
        find.descendant(of: dialog, matching: find.text('Thi CSDLNC')),
      );
      await tap(
        t,
        find.descendant(
          of: dialog,
          matching: find.byIcon(Icons.school_outlined),
        ),
      );
      expect(copied, ['MMR-DETAILS', 'MMR-DETAILS']);
      expect(app.requestedPinCode, isNull);
      await tap(t, find.text('Xem PIN'));
      expect(app.requestedPinCode, 'MMR-DETAILS');
      await tap(t, find.textContaining('012345'));
      expect(find.textContaining('012345'), findsNothing);
      await tap(t, find.text('Xem PIN'));
      await t.pump(const Duration(seconds: 16));
      expect(find.textContaining('012345'), findsNothing);
      app.savedPin = null;
      await tap(t, find.text('Xem PIN'));
      await tap(t, find.textContaining('Đặt lại PIN'));
      expect(app.savedPin, isNull);
      await tap(t, find.text('Tạo PIN'));
      expect(find.textContaining('045678'), findsOneWidget);
      await t.tapAt(const Offset(12, 12));
      await t.pumpWorkspace();
      expect(dialog, findsNothing);
      expect(app.items.single['joinCode'], 'MMR-DETAILS');
      expect(app.openedCode, isNull);
      await tap(t, find.text('Thi CSDLNC').last);
      expect(dialog, findsOneWidget);
      await tap(t, find.text('Hủy lịch'));
      await tap(t, find.text('Giữ lịch'));
      expect(app.items, hasLength(1));
      await tap(t, find.text('Chỉnh sửa'));
      expect(find.text('Lưu thay đổi'), findsOneWidget);
      await t.pumpWidget(const SizedBox());
    },
  );
  testWidgets(
    'Host must enter PIN within the opening window configured by Admin',
    (t) async {
      app.openWindowMinutes = 20;
      app.items.add({
        'title': 'Họp nhóm',
        'joinCode': 'existing',
        'hasPin': true,
        'reserved': true,
        'startsAt': DateTime.now()
            .toUtc()
            .subtract(const Duration(minutes: 12))
            .toIso8601String(),
      });
      await render(t, const Size(390, 844));
      await tap(t, find.byKey(const ValueKey('schedule-meeting-existing')));
      final field = find.byKey(const ValueKey('schedule-open-pin'));
      expect(field, findsOneWidget);
      await tap(t, find.widgetWithText(FilledButton, 'Mở phòng'));
      expect(app.openedCode, isNull);
      await t.enterText(field, '012345');
      await tap(t, find.widgetWithText(FilledButton, 'Mở phòng'));
      expect(app.openedCode, 'existing');
      expect(app.openedPin, '012345');
      await t.pumpWidget(const SizedBox());
    },
  );
  testWidgets('Unprotected schedule opens without a PIN prompt', (t) async {
    app.items.add({
      'title': 'Họp nhóm',
      'joinCode': 'public',
      'hasPin': false,
      'reserved': true,
      'startsAt': DateTime.now().toUtc().toIso8601String(),
    });
    await render(t, const Size(390, 844));
    await tap(t, find.byKey(const ValueKey('schedule-meeting-public')));
    expect(find.byKey(const ValueKey('schedule-open-pin')), findsNothing);
    await tap(t, find.widgetWithText(FilledButton, 'Mở phòng'));
    expect(app.openedCode, 'public');
    expect(app.openedPin, '');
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
      await t.pumpWorkspace();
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
