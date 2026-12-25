import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import 'workspace_pump.dart';

import 'package:material_ui/material_ui.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';
import 'package:minimeeting_web/ui/meeting_app.dart';

class _PreviewApi extends ApiClient {
  _PreviewApi() : super(Uri.parse('https://meeting.test'));
  @override
  Future<JsonMap> request(
    String path, {
    JsonMap? body,
    String? requestId,
  }) async {
    if (path == 'rooms' && body?['action'] == 'LOOKUP_ROOM') {
      return {
        'preview': {'name': 'Design sync · Nhóm sản phẩm'},
      };
    }
    throw StateError('Unexpected API request during UI review: $path');
  }
}

class _PreviewController extends AppController {
  _PreviewController() : super(_PreviewApi());
  final penStrokes = <List>[];
  final busyDuringStroke = <bool>[];
  final textEdits = <JsonMap>[];
  final erased = <String>[];
  @override
  Future<void> boardAction(String action, [JsonMap body = const {}]) async {
    if (body['kind'] == 'PEN') penStrokes.add(body['pts'] as List);
    if (action == 'WB_ERASE') erased.add(body['id'] as String);
    if (action == 'WB_STROKE') busyDuringStroke.add(busy);
    if (body['kind'] == 'TEXT' || action == 'WB_TEXT_UPDATE') {
      textEdits.add(body);
    }
  }

  // This offline fixture has no signaling transport.
  @override
  Future<void> syncInbox({bool older = false}) async {}

  @override
  void boardVisible(bool visible) {
    boardOpen = visible;
  }

  @override
  Future<JsonMap> readSchedule({String? day}) async {
    final now = DateTime.now().toUtc();
    final start = now.add(const Duration(minutes: 30));
    final date = start
        .add(const Duration(hours: 7))
        .toIso8601String()
        .substring(0, 10);
    return {
      'date': date,
      'earliestDate': date,
      'slots': [start.toIso8601String()],
      'meetings': [
        for (final entry in [
          (2, 'Học tiếng Anh', 'EDUCATION'),
          (4, 'Phỏng vấn', 'INTERVIEW'),
          (5, 'Lên ý tưởng', 'IDEA'),
          (7, 'Đọc mã nguồn', 'DEVELOPMENT'),
          (10, 'Giao lưu', 'ENTERTAINMENT'),
          (12, 'Gặp khách hàng', 'SCHEDULE'),
        ])
          {
            'title': entry.$2,
            'roomType': entry.$3,
            'joinCode': 'DEMO-${entry.$1}',
            'startsAt': DateTime.utc(
              start.year,
              start.month,
              start.day + entry.$1,
              3,
            ).toIso8601String(),
          },
        {
          'title': 'Họp kế hoạch sản phẩm',
          'roomType': 'TEAM',
          'joinCode': 'MMR-ABCD2345EFGH6789',
          'startsAt': start.toIso8601String(),
        },
        {
          'title': 'Trao đổi với nhóm thiết kế',
          'roomType': 'PRESENTATION',
          'joinCode': 'MMR-EFGH2345ABCD6789',
          'startsAt': start.add(const Duration(hours: 2)).toIso8601String(),
        },
      ],
    };
  }
}

void main() {
  testWidgets(
    'Review reference screens and navigate meeting panels at desktop and mobile widths',
    (tester) async {
      for (final font in [
        ('Instrument Sans', 'InstrumentSans'),
        ('Wix Madefor Display', 'WixMadeforDisplay'),
        ('Source Code Pro', 'SourceCodePro'),
        ('Noto Sans', 'NotoSans'),
        ('Lora', 'Lora-Italic'),
      ]) {
        await (FontLoader(
          font.$1,
        )..addFont(rootBundle.load('assets/fonts/${font.$2}.ttf'))).load();
      }
      await (FontLoader(
        'MaterialIcons',
      )..addFont(rootBundle.load('fonts/MaterialIcons-Regular.otf'))).load();
      final app = _PreviewController();
      final key = GlobalKey();
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      Future<void> tap(Finder finder) async {
        final revealFooter = find.byKey(
          const ValueKey('meeting-footer-reveal'),
        );
        if (revealFooter.evaluate().isNotEmpty) {
          await tester.tap(revealFooter);
          await tester.pumpAndSettle();
        }
        await tester.ensureVisible(finder);
        await tester.tap(finder);
      }

      Future<void> render(String name, Size size) async {
        tester.view.physicalSize = size;
        await tester.pumpWidget(
          RepaintBoundary(
            key: key,
            child: MeetingApp(controller: app),
          ),
        );
        await tester.pumpWorkspace();
        expect(tester.takeException(), isNull, reason: name);
        final boundary =
            key.currentContext!.findRenderObject()! as RenderRepaintBoundary;
        await tester.runAsync(() async {
          final image = await boundary.toImage(pixelRatio: 1);
          final bytes = await image.toByteData(format: ui.ImageByteFormat.png);
          final directory = Directory('build/ui-review')
            ..createSync(recursive: true);
          await File('${directory.path}/$name.png')
              .writeAsBytes(bytes!.buffer.asUint8List());
          image.dispose();
        });
      }

      await render('auth-desktop', const Size(1440, 900));
      await render('auth-wide', const Size(1920, 1080));
      const laptop = Size(1366, 768);
      final password = find.byKey(const ValueKey('password'));
      await tap(password);
      await render('auth-covered', laptop);
      expect(tester.widget<TextField>(password).obscureText, isTrue);
      await tap(find.byTooltip('Hiện mật khẩu'));
      await render('auth-peek', laptop);
      expect(tester.widget<TextField>(password).obscureText, isFalse);
      await tap(find.byTooltip('Ẩn mật khẩu'));
      FocusManager.instance.primaryFocus?.unfocus();
      await tap(find.byTooltip('Giao diện tối'));
      await render('auth-dark', laptop);
      await tap(find.byTooltip('Giao diện sáng'));
      await tester.pumpAndSettle();
      await render('auth-reference-size', const Size(960, 600));
      await tap(find.text('Đăng ký').first);
      await tester.pumpAndSettle();
      expect(find.text('Nhập lại mật khẩu'), findsOneWidget);
      await render('register-desktop', const Size(960, 600));
      await render('register-mobile', const Size(390, 844));
      await tap(find.text('Đăng nhập').first);
      await tester.pumpAndSettle();
      await tap(find.text('Quên mật khẩu?'));
      await tester.pumpAndSettle();
      await render('password-reset-desktop', const Size(960, 600));
      await tap(find.text('Về đăng nhập'));
      await tester.pumpAndSettle();
      await render('auth-mobile', const Size(390, 844));
      await render('auth-small-mobile', const Size(375, 812));
      app.user = {
        'id': 11,
        'username': 'minhanh',
        'displayName': 'Minh Anh',
        'email': 'minhanh@example.test',
      };
      app.signal.connected = true;
      app.meetingHistory = [
        {'code': 'MMR-ABCD2345EFGH6789', 'name': 'Design sync'},
      ];
      app.catalog = [
        {
          'name': 'Design sync · Nhóm sản phẩm',
          'code': 'MMR-ABCD2345EFGH6789',
          'participants': [
            for (final name in [
              'Minh Anh',
              'Hoàng Nam',
              'Thu Hà',
              'Quang Huy',
              'Lan Chi',
              'Tuấn Anh',
            ])
              {'displayName': name},
          ],
          'people': 6,
          'capacity': 10,
          'locked': false,
          'status': 'OPEN',
        },
        for (final entry in [
          'Họp tuần',
          'Lập trình ứng dụng MiniMeeting trên web',
          'Góp ý giao diện',
          'Phỏng vấn',
          'Họp dự án',
          'Kế hoạch tháng',
        ].indexed)
          {
            'id': entry.$1 + 30,
            'hostId': 11,
            'name': entry.$2,
            'code': 'MMR-ABCD2345EFGH678${entry.$1}',
            'people': 0,
            'capacity': 10,
            'status': 'CLOSED',
            'roomType': [
              'TEAM',
              'DEVELOPMENT',
              'IDEA',
              'INTERVIEW',
              'EDUCATION',
              'MEETING',
            ][entry.$1],
          },
      ];
      // Wait for real image decoding before the first simulated dashboard frame.
      final logo = AssetImage(
        DateTime.now().month == 12
            ? 'assets/holiday.png'
            : 'assets/minimeeting.png',
      );
      await tester.runAsync(
        () => precacheImage(
          ResizeImage(
            logo,
            width: 360,
            height: 360,
            policy: ResizeImagePolicy.fit,
          ),
          tester.element(find.byType(MeetingApp)),
          onError: (error, stack) => fail('Logo failed to decode: $error'),
        ),
      );
      await render('lobby-desktop', const Size(1440, 900));
      expect(find.byKey(const ValueKey('lobby-logo')), findsOneWidget);
      expect(find.text('Đang diễn ra  •  6 người'), findsOneWidget);
      await tester.tap(
        find.descendant(
          of: find.byKey(const ValueKey('recent-rooms')),
          matching: find.byTooltip('Tham gia'),
        ),
      );
      await tester.pumpWorkspace();
      final joinFields = tester.widgetList<TextField>(find.byType(TextField));
      expect(joinFields.first.controller!.text, 'MMR-ABCD2345EFGH6789');
      expect(joinFields.elementAt(1).focusNode!.hasFocus, isTrue);
      joinFields.first.controller!.clear();
      joinFields.elementAt(1).focusNode!.unfocus();
      expect(
        find.byKey(const ValueKey('workspace-pill-sidebar')),
        findsNothing,
      );
      await render('lobby-wide', const Size(1920, 1080));
      await tap(find.byKey(const ValueKey('view-all-recent')));
      await render('recent-popup', const Size(1440, 900));
      app.darkMode = true;
      await render('recent-popup-dark', const Size(1440, 900));
      app.darkMode = false;
      await render('recent-popup-mobile', const Size(375, 812));
      await tap(find.byTooltip('Đóng danh sách phòng'));
      app.darkMode = true;
      await render('recent-dark', const Size(1920, 960));
      app.darkMode = false;
      await render('lobby-tablet', const Size(768, 1024));
      await render('lobby-reference-size', const Size(1100, 700));
      // Room code and PIN stay aligned in the join card.
      final fields = find.byType(TextField);
      expect(
        tester.getTopLeft(fields.at(0)).dy,
        tester.getTopLeft(fields.at(1)).dy,
      );
      await tester.pumpWorkspace();
      await tap(find.text('Tạo phòng mới').first);
      await tester.pumpWorkspace();
      await render('create-room-desktop', const Size(1100, 700));
      expect(find.text('PIN gồm 4–6 chữ số'), findsNothing);
      await tap(find.text('Yêu cầu PIN'));
      await tester.pumpWorkspace();
      expect(find.text('PIN gồm 4–6 chữ số'), findsOneWidget);
      await tap(find.text('Hủy'));
      await tester.pumpWorkspace();
      await tester.enterText(
        find.byType(TextField).at(0),
        'MMR-ABCD2345EFGH6789',
      );
      await tester.enterText(find.byType(TextField).at(1), '12');
      await tap(find.widgetWithText(FilledButton, 'Tham gia').first);
      await tester.pumpWorkspace();
      expect(find.text('PIN gồm 4–6 chữ số.'), findsOneWidget);
      expect(find.byType(SnackBar), findsNothing);
      await tester.enterText(find.byType(TextField).at(1), '1234');
      await tester.pumpWorkspace();
      expect(find.text('PIN gồm 4–6 chữ số.'), findsNothing);
      await tester.enterText(find.byType(TextField).at(1), '');
      await tester.pumpWorkspace();
      final beforeNotice = tester.getRect(fields.first);
      await app.perform(() async => app.success('Đã lưu thay đổi.'));
      await tester.pump();
      expect(find.text('Đã lưu thay đổi.'), findsOneWidget);
      expect(tester.getRect(fields.first), beforeNotice);
      await tester.pump(const Duration(seconds: 3));
      expect(find.text('Đã lưu thay đổi.'), findsNothing);
      await tap(find.widgetWithText(FilledButton, 'Tham gia').first);
      await tester.pumpWorkspace();
      expect(find.text('Bạn đã sẵn sàng?'), findsOneWidget);
      await render('prejoin-desktop', const Size(1280, 800));
      await render('prejoin-mobile', const Size(390, 844));
      await tap(find.text('Quay lại sảnh'));
      await tester.pumpWorkspace();
      await render('lobby-after-join', const Size(1440, 900));
      await tap(find.byTooltip('Cài đặt'));
      await tester.pumpAndSettle();
      expect(find.text('Lịch sử cuộc họp'), findsNothing);
      expect(find.text('Đăng xuất'), findsNothing);
      await tap(find.byTooltip('Lịch'));
      await tester.pumpAndSettle();
      await render('calendar-laptop', const Size(1366, 640));
      await render('calendar-1536', const Size(1536, 744));
      await render('calendar-desktop', const Size(1440, 900));
      await render('calendar-mobile', const Size(390, 844));
      await render('calendar-wide', const Size(1920, 1080));
      await tap(find.byTooltip('Tháng sau'));
      await tester.pumpAndSettle();
      await tap(find.byKey(const ValueKey('room-type-CLASSROOM')));
      await tester.pumpAndSettle();
      await tester.enterText(
        find.byKey(const ValueKey('quick-title')),
        'Lên ý tưởng tính năng',
      );
      await render('calendar-picker', const Size(1536, 1080));
      app.darkMode = true;
      await render('calendar-dark', const Size(1280, 900));
      app.darkMode = false;
      await render('calendar-tablet', const Size(768, 1024));
      await render('calendar-return', const Size(1440, 900));
      expect(find.byTooltip('Bản ghi'), findsNothing);
      await tap(find.byTooltip('Khám phá'));
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('effects-studio')), findsOneWidget);
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Cài đặt'));
      await tester.pumpAndSettle();
      expect(find.text('Camera trên máy của bạn'), findsOneWidget);
      for (final dark in [false, true]) {
        app.darkMode = dark;
        await render(
          dark ? 'settings-dark' : 'settings-desktop',
          const Size(1440, 900),
        );
        for (final title in ['Giao diện', 'Thông báo', 'Thiết lập thiết bị']) {
          final card = find.ancestor(
            of: find.text(title),
            matching: find.byType(Card),
          );
          expect(tester.widget<Card>(card).color!.a, inExclusiveRange(0, 1));
        }
      }
      app.darkMode = false;
      await render('settings-mobile', const Size(390, 844));
      app.inboxItems = [
        for (var i = 0; i < 4; i++)
          {
            'id': i,
            'kind': i.isEven ? 'SECURITY' : 'SCHEDULE',
            'detail': [
              'Ảnh đại diện vừa được cập nhật.',
              'Đã đặt lịch “Họp nhóm” · 09:00 17/12/2026',
              'Thông tin tài khoản vừa được cập nhật.',
              'Đã đặt lịch “Họp demo đồ án chuyên ngành” · 14:00 17/12/2026',
            ][i],
            'created': DateTime(2026, 12, 16, 20 - i).millisecondsSinceEpoch,
            'read': i != 0,
          },
      ];
      app.unread = 1;
      await tap(find.text('Quản lý thông báo'));
      await tester.pumpAndSettle();
      await render('inbox-desktop', const Size(1440, 900));
      final read = find.widgetWithText(TextButton, 'Đánh dấu đã đọc tất cả');
      expect(
        tester.getRect(read).right,
        closeTo(tester.getRect(find.byType(ListView).last).right, 1),
      );
      await render('inbox-mobile', const Size(320, 568));
      await tester.drag(find.byType(ListView).last, const Offset(0, -350));
      await tester.pumpAndSettle();
      expect(
        find.textContaining('Họp demo đồ án').hitTestable(),
        findsOneWidget,
      );
      await tap(find.text('Đóng'));
      await tester.pumpAndSettle();
      final menu = find.byKey(const ValueKey('header-menu'));
      for (final size in [const Size(320, 568), const Size(1440, 900)]) {
        tester.view.physicalSize = size;
        await tester.pumpAndSettle();
        final bell = find.byIcon(Icons.notifications_outlined).first;
        await tap(bell);
        await tester.pumpAndSettle();
        await render('bell-menu-${size.width.toInt()}', size);
        expect(
          tester.getRect(menu).top,
          greaterThan(tester.getRect(bell).bottom),
        );
        expect(tester.widget<Material>(menu).color!.a, lessThan(1));
        await tester.tapAt(const Offset(4, 8));
        await tester.pumpAndSettle();
        expect(menu, findsNothing);
      }
      app.inboxItems = [];
      app.unread = 0;
      await render('settings-return', const Size(1440, 900));
      await tap(find.byTooltip('Tài khoản'));
      await tester.pumpAndSettle();
      await render('account-menu', const Size(1440, 900));
      expect(tester.widget<Material>(menu).color!.a, lessThan(1));
      await tap(find.text('Thiết lập tài khoản'));
      await tester.pumpAndSettle();
      expect(find.text('Lưu thay đổi'), findsOneWidget);
      await render('account-desktop', const Size(1100, 700));
      await tap(find.byTooltip('Sảnh chính'));
      await tester.pumpWorkspace();
      await render('lobby-mobile', const Size(390, 844));
      final compactLogo = tester.getRect(
        find.byKey(const ValueKey('lobby-logo')),
      );
      expect(
        compactLogo.bottom,
        lessThan(tester.getTopLeft(find.text('Mọi người,')).dy),
      );
      await render('lobby-small-mobile', const Size(375, 812));
      app.darkMode = true;
      await render('lobby-dark', const Size(1440, 900));
      expect(
        tester.widget<Text>(find.byKey(const ValueKey('brand-wordmark'))).data,
        'MiniMeeting',
      );
      app.darkMode = false;
      app.self = 'self';
      app.room = {
        'roomId': 'room',
        'name': 'Design sync · Nhóm sản phẩm',
        'joinCode': 'MMR-ABCD2345EFGH6789',
        'hostParticipantId': 'self',
        'locked': false,
        'participants': [
          {'participantId': 'self', 'displayName': 'Minh Anh', 'role': 'HOST'},
          {'participantId': 'p2', 'displayName': 'Hoàng Nam', 'role': 'MEMBER'},
          {'participantId': 'p3', 'displayName': 'Thu Linh', 'role': 'MEMBER'},
          {'participantId': 'p4', 'displayName': 'Ngọc Mai', 'role': 'MEMBER'},
        ],
      };
      await render('meeting-desktop', const Size(1440, 900));
      await render('meeting-wide', const Size(1920, 1080));
      await render('meeting-reference-size', const Size(1280, 800));
      for (final item in [
        ('Trợ lý thông minh', 'Đóng', 'assistant'),
        ('Nghe bù', 'Xong', 'catch-up'),
      ]) {
        if (item.$3 == 'assistant') {
          await tap(find.byTooltip(item.$1));
        } else {
          await tap(find.byTooltip('Cài đặt'));
          await tester.pumpAndSettle();
          await render('meeting-settings', const Size(1280, 800));
          expect(find.text('Khóa phòng'), findsOneWidget);
          expect(find.text('Duyệt người tham gia'), findsOneWidget);
          expect(find.text('Trợ lý thông minh'), findsNothing);
          await tap(find.text(item.$1));
        }
        await tester.pumpAndSettle();
        final panel = find.byKey(const ValueKey('settings-detail'));
        expect(tester.widget<Dialog>(panel).backgroundColor!.a, 1);
        await render('meeting-${item.$3}', const Size(1280, 800));
        app.darkMode = true;
        await render('meeting-${item.$3}-mobile-dark', const Size(360, 640));
        expect(tester.widget<Dialog>(panel).backgroundColor!.a, 1);
        await tester.tap(find.text(item.$2).last);
        await tester.pumpAndSettle();
        expect(panel, findsNothing);
        expect(find.text('Cài đặt cuộc họp'), item.$3 == 'assistant' ? findsNothing : findsOneWidget);
        app.darkMode = false;
        await render('meeting-settings-return', const Size(1280, 800));
      }
      await tester.tap(find.byTooltip('Đóng').last);
      await tester.pumpAndSettle();
      expect(find.byTooltip('Đóng bảng bên'), findsNothing);
      await tap(find.byTooltip('Trong cuộc họp'));
      await tester.pumpAndSettle();
      await render('participants-desktop', const Size(1280, 800));
      expect(find.text('Khóa phòng'), findsNothing);
      expect(find.text('Duyệt người tham gia'), findsNothing);
      await tap(find.text('Chat'));
      await tester.pumpAndSettle();
      await render('chat-desktop', const Size(1280, 800));
      await tap(find.text('Tệp').first);
      await tester.pumpAndSettle();
      await render('files-desktop', const Size(1280, 800));
      await tap(find.byTooltip('Đóng bảng bên'));
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Bảng trắng'));
      await tester.pumpAndSettle();
      await render('whiteboard-desktop', const Size(1440, 900));
      expect(find.byTooltip('Chèn ảnh'), findsOneWidget);
      expect(find.byTooltip('Lưu bảng trắng PNG'), findsNothing);
      expect(find.byTooltip('Phóng to'), findsOneWidget);
      await tap(find.byTooltip('Phóng to'));
      await tester.pumpAndSettle();
      await tap(find.text('125%'));
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Di chuyển bảng'));
      await tester.pumpAndSettle();
      final board = find.byType(InteractiveViewer);
      final view = tester
          .widget<InteractiveViewer>(board)
          .transformationController!;
      final initial = view.value.clone();
      await tester.drag(
        board,
        const Offset(100, 60),
        kind: ui.PointerDeviceKind.mouse,
      );
      await tester.pumpAndSettle();
      expect(
        view.value.getTranslation().x,
        greaterThan(initial.getTranslation().x),
      );
      await tap(find.text('100%'));
      await tester.pumpAndSettle();
      expect(view.value, initial);
      await tap(find.byTooltip('Bút vẽ'));
      await tester.pumpAndSettle();
      expect(find.text('4 px'), findsNothing);
      await tap(find.byTooltip('Màu nét'));
      await tester.pumpAndSettle();
      expect(find.byTooltip('#000000'), findsOneWidget);
      expect(find.text('4 px'), findsNothing);
      await tap(find.byTooltip('Độ dày nét'));
      await tester.pumpAndSettle();
      expect(find.byTooltip('#000000'), findsNothing);
      await tap(find.text('4 px'));
      await tester.pumpAndSettle();
      await tap(find.text('8 px').last);
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Văn bản'));
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Cỡ chữ'));
      await tester.pumpAndSettle();
      await tap(find.text('24 px'));
      await tester.pumpAndSettle();
      await tap(find.text('36 px').last);
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Bút vẽ'));
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Tẩy'));
      await tester.pumpAndSettle();
      expect(find.text('8 px'), findsNothing);
      expect(find.byTooltip('#000000'), findsNothing);
      await tap(find.byTooltip('Bút vẽ'));
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Độ dày nét'));
      await tester.pumpAndSettle();
      expect(find.text('8 px'), findsOneWidget);
      await tester.drag(
        board,
        const Offset(90, 40),
        kind: ui.PointerDeviceKind.mouse,
      );
      await tester.pumpAndSettle();
      expect(app.busyDuringStroke, [false]);
      for (var step = 1; step <= 4; step++) {
        await tap(find.byTooltip('Thu nhỏ'));
        await tester.pumpAndSettle();
        if (step != 2 && step != 4) continue;
        final rect = tester.getRect(board);
        final before = app.penStrokes.length;
        // Leave the floating tool palette clear on the left.
        for (final x in [rect.left + 88, rect.right - 12]) {
          final start = Offset(x, rect.center.dy - 100);
          await tester.dragFrom(
            start,
            const Offset(0, 130),
            kind: ui.PointerDeviceKind.mouse,
          );
          await tester.pumpAndSettle();
          final currentView = tester
              .widget<InteractiveViewer>(board)
              .transformationController!;
          expect(
            app.penStrokes.last.first,
            closeTo(
              currentView.toScene(start - rect.topLeft).dx / (2 * rect.width),
              .002,
            ),
          );
        }
        expect(app.penStrokes.length, before + 2);
      }
      await tap(find.text('50%'));
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Văn bản'));
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Cỡ chữ'));
      await tester.pumpAndSettle();
      expect(find.text('36 px'), findsOneWidget);
      final editor = find.byKey(const ValueKey('whiteboard-text-editor'));
      await tester.tap(board);
      await tester.pumpAndSettle();
      expect(editor, findsOneWidget);
      expect(find.byType(AlertDialog), findsNothing);
      await tester.enterText(editor, 'Xin chào\nViệt Nam');
      await tester.sendKeyDownEvent(LogicalKeyboardKey.controlLeft);
      await tester.sendKeyEvent(LogicalKeyboardKey.enter);
      await tester.sendKeyUpEvent(LogicalKeyboardKey.controlLeft);
      await tester.pumpAndSettle();
      expect(editor, findsNothing);
      expect(app.textEdits.single['text'], 'Xin chào\nViệt Nam');
      expect(app.textEdits.single['width'], 36);
      await tester.tap(board);
      await tester.pumpAndSettle();
      await tester.enterText(editor, 'Hủy');
      await tester.sendKeyEvent(LogicalKeyboardKey.delete);
      expect(app.erased, isEmpty);
      await tester.sendKeyEvent(LogicalKeyboardKey.escape);
      await tester.pumpAndSettle();
      expect(editor, findsNothing);
      expect(app.textEdits, hasLength(1));
      await tester.tap(board);
      await tester.pumpAndSettle();
      await tester.enterText(editor, 'Lưu');
      await tester.tapAt(tester.getCenter(board) - const Offset(160, 100));
      await tester.pumpAndSettle();
      expect(editor, findsNothing);
      expect(app.textEdits.last['text'], 'Lưu');
      final saved = app.textEdits.last;
      app.strokes.add(saved);
      await tap(find.byTooltip('Phóng to'));
      await tester.pumpAndSettle();
      await tester.tapAt(tester.getCenter(board) - const Offset(0, 8));
      await tester.pumpAndSettle();
      expect(tester.widget<TextField>(editor).controller!.text, 'Lưu');
      await tester.enterText(editor, 'Đã sửa');
      await tester.tapAt(tester.getCenter(board) - const Offset(160, 100));
      await tester.pumpAndSettle();
      expect(app.textEdits.last['id'], saved['id']);
      expect(app.textEdits.last['text'], 'Đã sửa');
      app.strokes.remove(saved);
      final imageStroke = <String, dynamic>{
        'id': 'img',
        'kind': 'IMAGE',
        'text': '42',
        'owner': 'self',
        'pts': [.45, .45, .55, .55],
      };
      app.strokes.add(imageStroke);
      await tap(find.byTooltip('Chọn và di chuyển chữ hoặc ảnh'));
      await tester.pumpAndSettle();
      // The footer may auto-hide while settling after the drag.
      final area = tester.getSize(board);
      await tester.drag(
        board,
        const Offset(100, 50),
        kind: ui.PointerDeviceKind.mouse,
      );
      await tester.pumpAndSettle();
      final move = app.textEdits.last;
      expect(move['id'], 'img');
      expect(move['text'], '42');
      expect(move['w'], closeTo(.1, .0001));
      expect(move['h'], closeTo(.1, .0001));
      expect(move['x'], closeTo(.45 + 100 / (area.width * 2.5), .001));
      expect(move['y'], closeTo(.45 + 50 / (area.height * 2.5), .001));
      await tester.sendKeyEvent(LogicalKeyboardKey.backspace);
      expect(app.erased, isEmpty);
      await tester.sendKeyEvent(LogicalKeyboardKey.delete);
      await tester.pumpAndSettle();
      await tester.sendKeyEvent(LogicalKeyboardKey.delete);
      expect(app.erased, ['img']);
      app.strokes.remove(imageStroke);
      expect(find.byTooltip('Tài liệu'), findsNothing);
      await render('whiteboard-mobile', const Size(390, 844));
      expect(find.byTooltip('Vừa nội dung'), findsOneWidget);
      expect(find.byTooltip('Đóng bảng'), findsOneWidget);
      app.darkMode = true;
      await render('whiteboard-dark', const Size(1440, 900));
      await tap(find.byTooltip('Bảng trắng'));
      await tester.pumpAndSettle();
      await render('meeting-dark', const Size(1440, 900));
      await render('meeting-mobile', const Size(390, 844));
      await render('meeting-small-mobile', const Size(375, 812));
      app.admission = {
        'state': {
          'waiting': [
            <String, dynamic>{'name': 'Nguyễn Minh Tuấn', 'userId': 17},
          ],
        },
      };
      app.raisedHands = ['p2'];
      app.clearError();
      await tester.pump();
      final reveal = find.byKey(const ValueKey('meeting-header-reveal'));
      if (reveal.evaluate().isNotEmpty) {
        await tap(reveal);
        await tester.pumpAndSettle();
      }
      tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
        SystemChannels.platform,
        (call) async => null,
      );
      await tap(find.byTooltip('Sao chép mã phòng'));
      await tester.pump();
      await tester.pumpAndSettle();
      await render('notifications-mobile', const Size(375, 812));
      await render('notifications-dark', const Size(1280, 800));
      app.darkMode = false;
      await render('notifications-light', const Size(1280, 800));
      expect(find.byTooltip('Đóng thông báo'), findsNWidgets(3));
      app.clearError();
      app.darkMode = false;
      app.game = {'revision': 1, 'session': 1, 'players': <JsonMap>[]};
      await render('game-invite', const Size(1280, 800));
      if (find.text('Hiện thanh điều khiển').evaluate().isNotEmpty) {
        await tap(find.text('Hiện thanh điều khiển'));
        await tester.pumpAndSettle();
      }
      await tap(find.byTooltip('Mini game'));
      await tester.pumpAndSettle();
      await render('game-setup', const Size(1280, 800));
      await render('game-compact', const Size(375, 812));
      for (final item in ['WHEEL', 'DUCKS', 'ROULETTE'].indexed) {
        app.game = {
          'revision': item.$1 + 2,
          'session': 1,
          'kind': item.$2,
          'players': [
            for (final m in app.participants)
              <String, dynamic>{
                'name': m['displayName'],
                'participantId': m['participantId'],
              },
          ],
          'winner': 2,
          'seconds': 5,
          'startsAt': 0,
        };
        await render('game-${item.$2}', const Size(1100, 700));
      }
      app.game = null;
      app.room = null;
      app.lastMeeting = {
        'name': 'Design sync · Nhóm sản phẩm',
        'duration': 1542,
        'people': 4,
      };
      app.darkMode = false;
      await render('ended-desktop', const Size(1100, 700));
      await render('ended-mobile', const Size(390, 844));
      await tester.pumpWidget(const SizedBox());
      app.dispose();
    },
  );
}
