import 'dart:ui' show PointerDeviceKind;

import 'package:flutter_test/flutter_test.dart';

import 'workspace_pump.dart';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';
import 'package:minimeeting_web/ui/meeting_app.dart';

class _Api extends ApiClient {
  _Api() : super(Uri.parse('https://meeting.test'));
  final calls = <JsonMap>[];
  @override
  Future<JsonMap> request(
    String path, {
    JsonMap? body,
    String? requestId,
  }) async {
    calls.add(body!);
    if (body['action'] == 'LOGIN') {
      throw const MeetingException(
        'INVALID_CREDENTIALS',
        'Sai thông tin đăng nhập.',
      );
    }
    return {'registrationChallenge': 'challenge'};
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  setUpAll(() async {
    await (FontLoader(
      'Noto Sans',
    )..addFont(rootBundle.load('assets/fonts/NotoSans.ttf'))).load();
    await (FontLoader(
      'Instrument Sans',
    )..addFont(rootBundle.load('assets/fonts/InstrumentSans.ttf'))).load();
  });
  late _Api api;
  late AppController app;
  setUp(() {
    api = _Api();
    app = AppController(api);
  });
  tearDown(() => app.dispose());
  Future<void> render(WidgetTester t, Size size) async {
    await t.binding.setSurfaceSize(size);
    await t.pumpWidget(MeetingApp(controller: app));
    if (app.recovering) {
      await t.pump();
    } else {
      await t.pumpWorkspace();
    }
    // The test binding reports layout exceptions with the offending widget.
    expect(find.byType(MeetingApp), findsOneWidget, reason: size.toString());
  }

  Future<void> tap(WidgetTester t, Finder finder) async {
    await t.pumpWorkspace();
    await t.ensureVisible(finder);
    await t.pumpWorkspace();
    expect(finder.hitTestable(), findsWidgets);
    await t.tap(finder);
    await t.pumpWorkspace();
  }

  Finder field(String key) => find.byKey(ValueKey(key));
  Finder submit(String label) => find.widgetWithText(FilledButton, label);
  void signedIn() {
    app.user = {
      'id': 1,
      'username': 'tester',
      'displayName': "Nguyễn ${'Ánh' * 30}",
    };
  }

  testWidgets('Login card stays centered without illustrations', (t) async {
    addTearDown(() => t.binding.setSurfaceSize(null));
    for (final size in [const Size(1100, 800), const Size(390, 680)]) {
      await t.binding.setSurfaceSize(size);
      await t.pumpWidget(MeetingApp(controller: app));
      await t.pumpAndSettle();
      expect(field('login-panda'), findsNothing);
      expect(field('login-bamboo'), findsNothing);
      expect(t.getCenter(field('login-card')), size.center(Offset.zero));
    }
    await t.pumpWidget(const SizedBox());
  });

  testWidgets('Signup still transitions with reduced motion and skips avatar', (
    t,
  ) async {
    t.platformDispatcher.accessibilityFeaturesTestValue =
        const FakeAccessibilityFeatures(disableAnimations: true);
    addTearDown(t.platformDispatcher.clearAccessibilityFeaturesTestValue);
    addTearDown(() => t.binding.setSurfaceSize(null));
    await render(t, const Size(1200, 900));
    await t.pumpAndSettle();
    await t.tap(find.text('Đăng ký'));
    await t.pump();
    await t.pump(const Duration(milliseconds: 120));
    expect(field('confirmPassword'), findsNothing);
    final opacity = find
        .ancestor(of: field('username'), matching: find.byType(Opacity))
        .first;
    expect(t.widget<Opacity>(opacity).opacity, inExclusiveRange(0, 1));
    await t.pumpAndSettle();
    expect(field('confirmPassword'), findsOneWidget);
    expect(find.textContaining('Ảnh đại diện'), findsNothing);
    await t.tap(find.text('Đăng nhập').first);
    await t.pumpAndSettle();
    expect(field('confirmPassword'), findsNothing);
    await t.pumpWidget(const SizedBox());
  });

  testWidgets('Lobby logo repaints on hover and pauses off dashboard', (
    t,
  ) async {
    addTearDown(() => t.binding.setSurfaceSize(null));
    signedIn();
    await render(t, const Size(1440, 900));
    final logo = field('lobby-logo');
    final paint = find.descendant(of: logo, matching: find.byType(CustomPaint));
    final painter = t.widget<CustomPaint>(paint).painter!;
    int frames = 0;
    void record() => frames++;
    painter.addListener(record);
    final mouse = await t.createGesture(kind: PointerDeviceKind.mouse);
    await mouse.addPointer();
    await mouse.moveTo(t.getCenter(logo));
    await t.pump(const Duration(milliseconds: 120));
    expect(frames, greaterThan(0));
    await mouse.removePointer();
    t.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    t.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    frames = 0;
    await t.pump(const Duration(milliseconds: 120));
    expect(frames, 0);
    t.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    t.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await t.pump(const Duration(milliseconds: 120));
    expect(frames, greaterThan(0));
    painter.removeListener(record);
    await tap(t, find.byTooltip('Cài đặt'));
    expect(logo, findsNothing);
    await t.pumpWidget(const SizedBox());
  });

  testWidgets('Signup sweeps across the card and back', (t) async {
    addTearDown(() => t.binding.setSurfaceSize(null));
    await render(t, const Size(1200, 900));
    await t.pumpAndSettle();
    double x() => t.getCenter(field('username')).dx;
    final start = x();
    expect(start, lessThan(600));
    await t.tap(find.text('Đăng ký'));
    await t.pump();
    await t.pump(const Duration(milliseconds: 180));
    final middle = x();
    expect(middle, lessThan(start));
    await t.pump(const Duration(milliseconds: 370));
    final mask = t.widget<ClipPath>(
      find
          .descendant(of: field('login-card'), matching: find.byType(ClipPath))
          .first,
    );
    expect(
      mask.clipper!
          .getClip(const Size(960, 590))
          .contains(const Offset(480, 295)),
      isTrue,
    );
    await t.pumpAndSettle();
    expect(x(), greaterThan(600));
    await t.ensureVisible(find.text('Đăng nhập').first);
    await t.tap(find.text('Đăng nhập').first);
    await t.pumpAndSettle();
    expect(x(), closeTo(start, 1));
    await t.pumpWidget(const SizedBox());
  });

  testWidgets(
    'UI-01–05 · validation, keyboard and secrets stay local to each flow',
    (t) async {
      await render(t, const Size(390, 844));
      await tap(t, submit('Đăng nhập'));
      expect(api.calls, isEmpty);
      expect(
        t.widget<TextField>(field('username')).focusNode!.hasFocus,
        isTrue,
      );
      await t.sendKeyEvent(LogicalKeyboardKey.tab);
      await t.pumpAndSettle();
      expect(
        t.widget<TextField>(field('password')).focusNode!.hasFocus,
        isTrue,
      );
      await t.enterText(field('username'), 'tester');
      await t.enterText(field('password'), 'old');
      await t.testTextInput.receiveAction(TextInputAction.done);
      await t.pumpAndSettle();
      expect(api.calls, hasLength(1));
      expect(find.text('Sai thông tin đăng nhập.'), findsOneWidget);
      await tap(t, find.text('Đăng ký'));
      expect(find.text('Sai thông tin đăng nhập.'), findsNothing);
      expect(
        t.getBottomLeft(submit('Tạo tài khoản')).dy,
        lessThanOrEqualTo(844),
      );
      expect(find.byTooltip('Hiện mật khẩu xác nhận'), findsOneWidget);
      await tap(t, find.byTooltip('Hiện mật khẩu'));
      expect(t.widget<TextField>(field('password')).obscureText, isFalse);
      expect(t.widget<TextField>(field('confirmPassword')).obscureText, isTrue);
      await t.enterText(field('password'), 'Abcdef1!');
      await t.enterText(field('confirmPassword'), 'Abcdef1!');
      await tap(t, find.text('Đăng nhập').first);
      expect(t.widget<TextField>(field('password')).obscureText, isTrue);
      expect(t.widget<TextField>(field('password')).controller!.text, isEmpty);
      await tap(t, find.text('Đăng ký'));
      expect(
        t.widget<TextField>(field('confirmPassword')).controller!.text,
        isEmpty,
      );
      await render(t, const Size(320, 568));
      await t.enterText(field('username'), 't est');
      await tap(t, submit('Tạo tài khoản'));
      expect(
        t.widget<TextField>(field('username')).focusNode!.hasFocus,
        isTrue,
      );
      expect(field('username').hitTestable(), findsOneWidget);
      expect(api.calls, hasLength(1));
      for (final entry in {
        'username': 'tester',
        'displayName': 'Minh',
        'email': 'a@example.org',
        'password': 'Ánhminh1!',
        'confirmPassword': 'Ánhminh1!',
      }.entries) {
        await t.enterText(field(entry.key), entry.value);
      }
      await tap(t, submit('Tạo tài khoản'));
      expect(api.calls.last['action'], 'REGISTER');
      await t.enterText(field('otp'), '12');
      await tap(t, submit('Tiếp tục'));
      expect(api.calls.length, 2);
      await t.enterText(field('otp'), '123456');
      await tap(t, submit('Tiếp tục'));
      expect(api.calls.last['registrationChallenge'], 'challenge');
      await tap(t, find.text('Quên mật khẩu?'));
      await tap(t, submit('Gửi mã OTP'));
      expect(t.widget<TextField>(field('otp')).controller!.text, isEmpty);
      await t.enterText(field('otp'), '123456');
      await t.enterText(field('password'), 'Abcdef1!');
      await tap(t, submit('Tiếp tục'));
      expect(api.calls.last['action'], 'RESET_PASSWORD');
      await t.pumpWidget(const SizedBox());
    },
  );
  for (final w in [320, 599, 600, 1024]) {
    testWidgets('UI-07 · avatar menu logs out below profile at $w', (t) async {
      signedIn();
      await render(t, Size(w.toDouble(), 640));
      await tap(t, find.byTooltip('Tài khoản'));
      expect(
        find.descendant(
          of: field('header-menu'),
          matching: find.byType(ListTile),
        ),
        findsNWidgets(3),
      );
      expect(find.text('Xóa lịch sử'), findsNothing);
      expect(find.text('Cài đặt'), w >= 980 ? findsOneWidget : findsNothing);
      expect(find.text('Thiết lập tài khoản'), findsOneWidget);
      final wasDark = app.darkMode;
      await tap(t, find.text(wasDark ? 'Giao diện sáng' : 'Giao diện tối'));
      expect(app.darkMode, !wasDark);
      await tap(t, find.byTooltip('Tài khoản'));
      await tap(t, find.text(wasDark ? 'Giao diện tối' : 'Giao diện sáng'));
      expect(app.darkMode, wasDark);
      await tap(t, find.byTooltip('Tài khoản'));
      expect(
        t.getTopLeft(find.text('Đăng xuất')).dy,
        greaterThan(t.getBottomLeft(find.text('Thiết lập tài khoản')).dy),
      );
      await tap(t, find.text('Đăng xuất'));
      expect(api.calls.last['action'], 'LOGOUT');
      expect(app.user, isNull);
      await t.pumpWidget(const SizedBox());
    });
  }

  testWidgets('Five recent cards stay fixed and show past participants', (
    t,
  ) async {
    signedIn();
    app.signal.connected = true;
    app.catalogLoaded = true;
    app.catalog = List.generate(
      9,
      (i) => <String, dynamic>{
        'id': i + 1,
        'code': 'MMR-CODE$i',
        'name': i.isEven
            ? 'Họp nhóm sản phẩm và phát triển phần mềm $i'
            : 'Họp $i',
        'hostId': 1,
        'recentAt': '2026-12-16T10:0${9 - i}:00Z',
        if (i == 0) ...{
          'participantCount': 6,
          'participants': [
            for (final name in ['Anh Tú', 'Minh Khoa', 'Hồng Vy', 'Hoàng An'])
              {'displayName': name, if (name == 'Hồng Vy') 'userId': 42},
          ],
        },
        'people': 0,
        'capacity': 10,
        'status': i == 2 ? 'OPEN' : 'CLOSED',
      },
    );
    app.catalog = app.catalog.reversed.toList();
    app.avatars[42] = (await rootBundle.load('assets/holiday.png')).buffer
        .asUint8List();
    await render(t, const Size(1440, 1000));
    final strip = field('recent-rooms');
    await t.ensureVisible(strip);
    await t.pumpWorkspace();
    final first = t.getRect(field('recent-MMR-CODE0'));
    for (var i = 1; i < 5; i++) {
      final next = t.getRect(field('recent-MMR-CODE$i'));
      expect(next.height, first.height);
      expect(next.width, closeTo(first.width, 0.001));
      expect(next.bottom, first.bottom);
    }
    expect(find.textContaining('MMR-CODE'), findsNothing);
    expect(find.byTooltip('Tùy chọn phòng'), findsNothing);
    expect(find.text('Mở lại'), findsNothing);
    expect(first.height, lessThan(180));
    final arrow = find.byTooltip('Mở lại').first;
    expect(
      find.descendant(
        of: arrow,
        matching: find.byIcon(Icons.arrow_forward_rounded),
      ),
      findsOneWidget,
    );
    expect(t.getCenter(arrow).dy, greaterThan(first.center.dy));
    expect(t.getCenter(arrow).dx, greaterThan(first.right - 50));
    expect(
      t.getCenter(arrow).dy,
      t.getCenter(find.byTooltip('Mở lại').at(1)).dy,
    );
    expect(find.byTooltip('Phòng trước'), findsNothing);
    expect(find.byTooltip('Phòng tiếp theo'), findsNothing);
    final portrait = find.descendant(
      of: find.byTooltip('Hồng Vy'),
      matching: find.byType(CircleAvatar),
    );
    expect(
      t.widget<CircleAvatar>(portrait).foregroundImage,
      isA<MemoryImage>(),
    );
    expect(find.text('+2'), findsOneWidget);
    expect(find.byIcon(Icons.people_outline_rounded), findsNothing);
    expect(field('recent-MMR-CODE5'), findsNothing);
    for (final width in [1024.0, 1280.0, 1366.0, 1536.0]) {
      await render(t, Size(width, 768));
      await t.ensureVisible(strip);
      await t.pumpWorkspace();
      final first = t.getRect(field('recent-MMR-CODE0'));
      final last = t.getRect(field('recent-MMR-CODE4'));
      expect(last.top, first.top);
      expect(last.right, lessThanOrEqualTo(width));
      for (final kind in [PointerDeviceKind.mouse, PointerDeviceKind.touch]) {
        await t.dragFrom(t.getCenter(strip), const Offset(-480, 0), kind: kind);
        await t.pumpWorkspace();
        expect(t.getRect(field('recent-MMR-CODE0')), first);
        expect(field('recent-MMR-CODE5'), findsNothing);
      }
    }
    expect(find.text('Bạn đã sẵn sàng?'), findsNothing);
    await tap(t, field('view-all-recent'));
    await t.enterText(field('recent-dialog-search'), 'code7');
    await t.pumpWorkspace();
    expect(find.textContaining('MMR-CODE'), findsNothing);
    expect(
      find.descendant(
        of: field('recent-dialog-list'),
        matching: find.text('Họp 7'),
      ),
      findsOneWidget,
    );
    await t.enterText(field('recent-dialog-search'), 'khong-ton-tai');
    await t.pumpWorkspace();
    expect(find.text('Không tìm thấy phòng phù hợp'), findsOneWidget);
    await tap(t, find.byTooltip('Đóng danh sách phòng'));
    expect(find.byTooltip('Làm mới danh sách phòng'), findsNothing);
    await t.pumpWidget(const SizedBox());
  });

  testWidgets('Reduced motion keeps the recent rooms dialog translucent', (
    t,
  ) async {
    t.platformDispatcher.accessibilityFeaturesTestValue =
        const FakeAccessibilityFeatures(disableAnimations: true);
    addTearDown(t.platformDispatcher.clearAccessibilityFeaturesTestValue);
    signedIn();
    await render(t, const Size(1472, 694));
    await tap(t, field('view-all-recent'));
    final dialog = t.element(find.byType(Dialog));
    expect(Theme.of(dialog).dialogTheme.backgroundColor!.a, lessThan(1));
    expect(ModalRoute.of(dialog)!.animation!.isCompleted, isTrue);
    await tap(t, find.byTooltip('Đóng danh sách phòng'));
    await t.pumpWidget(const SizedBox());
  });

  testWidgets(
    'Settings keeps local history intact without the history and logout card',
    (t) async {
      signedIn();
      app.meetingHistory = [
        {
          'code': 'MMR-ABC123456789',
          'name': 'Họp nhóm',
          'startedAt': '2026-12-16T10:20:00Z',
          'host': true,
          'people': 3,
        },
      ];
      await render(t, const Size(1440, 900));
      expect(find.byTooltip('Tùy chọn phòng'), findsNothing);
      await tap(t, find.byTooltip('Cài đặt'));
      for (final size in [const Size(1440, 900), const Size(320, 568)]) {
        await render(t, size);
        expect(find.text('Quản lý thông báo'), findsOneWidget);
        expect(find.text('Lịch sử cuộc họp'), findsNothing);
        expect(find.text('Đăng xuất'), findsNothing);
        expect(app.meetingHistory, hasLength(1));
      }
      await t.pumpWidget(const SizedBox());
    },
  );

  testWidgets('Desktop menu stays centered independently of account name', (
    t,
  ) async {
    signedIn();
    for (final width in [980.0, 1024.0, 1366.0, 1536.0, 1920.0]) {
      for (final name in ['An', 'Nguyễn Hoàng Minh Anh']) {
        app.user!['displayName'] = name;
        await render(t, Size(width, 900));
        final left = t.getRect(find.byTooltip('Sảnh chính')).left;
        final right = t.getRect(find.byTooltip('Cài đặt')).right;
        expect((left + right) / 2, closeTo(width / 2, .01));
        expect(
          t.getRect(field('brand-wordmark')).right,
          lessThanOrEqualTo(left),
        );
        expect(t.getRect(field('mobile-account')).left, greaterThan(right));
      }
    }
    await t.pumpWidget(const SizedBox());
  });

  for (final dark in [false, true]) {
    final theme = dark ? 'dark' : 'light';
    testWidgets('Workspace fills the browser with the $theme lobby background without internal tabs', (
      t,
    ) async {
      addTearDown(() => t.binding.setSurfaceSize(null));
      signedIn();
      app.darkMode = dark;
      const size = Size(1440, 900);
      await render(t, size);
      final color = dark ? const Color(0xff0d1c17) : const Color(0xffe9efea);
      final background = field('workspace-backdrop');
      expect(background, findsOneWidget);
      expect(t.widget<ColoredBox>(background).color, color);
      expect(field('room-tab-strip'), findsNothing);
      expect(find.byTooltip('Thêm phòng'), findsNothing);
      final bounds = t.getRect(background);
      expect(bounds, Offset.zero & size);
      expect(bounds.contains(t.getCenter(field('brand-wordmark'))), isTrue);
      for (final label in ['Lịch', 'Cài đặt', 'Khám phá']) {
        await tap(t, find.byTooltip(label));
        expect(background, findsOneWidget, reason: label);
        expect(t.getRect(background), bounds, reason: label);
      }
      expect(find.byKey(const ValueKey('effects-studio')), findsOneWidget);
      await tap(t, find.byTooltip('Tài khoản'));
      await tap(t, find.text('Thiết lập tài khoản').last);
      expect(background, findsNothing);
      await t.pumpWidget(const SizedBox());
    });
  }

  testWidgets('Header navigation and account menu at two sizes', (t) async {
    signedIn();
    await render(t, const Size(1440, 900));
    expect(find.byKey(const ValueKey('workspace-pill-sidebar')), findsNothing);
    expect(find.text('Bản ghi'), findsNothing);
    await tap(t, find.byIcon(Icons.notifications_outlined).first);
    expect(find.text('Đánh dấu đã đọc tất cả'), findsOneWidget);
    expect(t.getTopLeft(find.text('Thông báo')).dy, lessThan(128));
    await t.tapAt(const Offset(20, 380));
    await t.pumpAndSettle();
    expect(find.text('Đánh dấu đã đọc tất cả'), findsNothing);
    await tap(t, find.byTooltip('Tài khoản'));
    expect(find.text('Đăng xuất'), findsOneWidget);
    expect(find.text('Xóa lịch sử'), findsNothing);
    expect(find.text('Cài đặt'), findsOneWidget);
    await t.tapAt(const Offset(20, 380));
    await t.pumpAndSettle();
    await tap(t, find.byTooltip('Cài đặt'));
    for (final label in [
      'Giao diện',
      'Giao diện sáng',
      'Giao diện tối',
      'Camera trên máy của bạn',
      'Micro',
      'Loa',
    ]) {
      expect(find.text(label), findsOneWidget);
    }
    for (final label in [
      'Tài khoản',
      'Làm mới thiết bị',
      'Bật âm thanh',
      'Ghim thanh điều khiển',
      'Thông báo tin nhắn',
    ]) {
      expect(find.text(label), findsNothing);
    }
    await tap(t, find.byTooltip('Khám phá'));
    expect(find.byKey(const ValueKey('effects-studio')), findsOneWidget);
    await tap(t, find.byTooltip('Tài khoản'));
    await tap(t, find.text('Thiết lập tài khoản').last);
    expect(find.text('Lưu thay đổi'), findsOneWidget);
    expect(find.text('Đăng xuất'), findsNothing);
    await render(t, const Size(600, 352));
    await tap(t, find.byTooltip('Tài khoản'));
    expect(
      find.descendant(
        of: field('header-menu'),
        matching: find.byType(ListTile),
      ),
      findsNWidgets(3),
    );
    expect(find.text('Xóa lịch sử'), findsNothing);
    await t.pumpWidget(const SizedBox());
  });

  testWidgets('UI-08 · only a successful catalog may show empty', (t) async {
    signedIn();
    const size = Size(390, 844);
    await render(t, size);
    expect(find.text('Kết nối lại'), findsOneWidget);
    expect(find.text('Chưa có phòng nào'), findsNothing);
    app.recovering = true;
    await render(t, size);
    expect(find.text('Đang kết nối lại…'), findsOneWidget);
    app.recovering = false;
    app.signal.connected = true;
    await render(t, size);
    expect(find.text('Đang tải danh sách phòng…'), findsOneWidget);
    app.catalogFailed = true;
    await render(t, size);
    expect(find.text('Không tải được phòng. Thử lại'), findsOneWidget);
    app.catalogFailed = false;
    app.catalogLoaded = true;
    await render(t, size);
    expect(find.text('Chưa có phòng nào'), findsOneWidget);
  });
  testWidgets(
    'Account actions preserve the email and only send relevant secrets',
    (t) async {
      signedIn();
      app.user!['email'] = 'a@example.org';
      await render(t, const Size(360, 800));
      await tap(t, find.byTooltip('Tài khoản'));
      await tap(t, find.text('Thiết lập tài khoản').last);
      await tap(t, find.text('Xác thực email'));
      await tap(t, find.text('Gửi mã OTP'));
      expect(api.calls.single['email'], 'a@example.org');
      await tap(t, find.text('Xác nhận'));
      expect(api.calls, hasLength(1));
      await t.enterText(find.byType(TextField).last, '123456');
      await tap(t, find.text('Xác nhận'));
      expect(api.calls.last['action'], 'VERIFY_EMAIL');
      await tap(t, find.text('Quên mật khẩu'));
      await t.enterText(find.byType(TextField).at(3), '654321');
      await t.enterText(find.byType(TextField).last, 'ValidPass9!');
      await tap(t, find.text('Xác nhận'));
      expect(api.calls.last['email'], 'a@example.org');
      expect(api.calls.last['password'], 'ValidPass9!');
      expect(api.calls.last['action'], 'RESET_ACCOUNT_PASSWORD');
      await tap(t, find.text('Đổi mật khẩu'));
      await t.enterText(find.byType(TextField).at(3), 'old');
      await t.enterText(find.byType(TextField).last, 'ValidPass9!');
      await tap(t, find.text('Xác nhận'));
      expect(api.calls.last['action'], 'CHANGE_PASSWORD');
      expect(api.calls.last.containsKey('otp'), isFalse);
      await tap(t, find.text('Lưu thay đổi'));
      expect(api.calls.last['action'], 'UPDATE_PROFILE');
      expect(api.calls.last.containsKey('password'), isFalse);
      await t.pumpWidget(const SizedBox());
    },
  );

  testWidgets('Room validation focuses the first invalid input before lookup', (
    t,
  ) async {
    signedIn();
    app.signal.connected = true;
    await render(t, const Size(320, 568));
    await t.enterText(find.byType(TextField).first, 'MMR-X');
    await tap(t, submit('Tham gia'));
    expect(find.text('Mã phòng gồm MMR- và 16 ký tự.'), findsOneWidget);
    expect(
      t.widget<TextField>(find.byType(TextField).first).focusNode!.hasFocus,
      isTrue,
    );
    expect(api.calls, isEmpty);
    await tap(t, find.text('Tạo phòng mới').first);
    await tap(t, submit('Tạo phòng'));
    expect(find.text('Nhập tên phòng.'), findsOneWidget);
    expect(api.calls, isEmpty);
    await tap(t, find.text('Hủy'));
    await t.pump(const Duration(milliseconds: 400));
  });

  testWidgets(
    'Registration scrolls above a simulated keyboard and rejects invalid email',
    (t) async {
      t.view.devicePixelRatio = 1;
      addTearDown(t.view.resetDevicePixelRatio);
      addTearDown(t.view.resetViewInsets);
      await render(t, const Size(320, 568));
      await tap(t, find.text('Đăng ký'));
      await t.enterText(field('username'), 'minh');
      await t.enterText(field('displayName'), 'Minh');
      await t.enterText(field('email'), 'minh.example.org');
      await t.enterText(field('password'), 'AnhMinh!2');
      await t.enterText(field('confirmPassword'), 'AnhMinh!2');
      t.view.viewInsets = const FakeViewPadding(bottom: 240);
      await t.pumpAndSettle();
      await tap(t, submit('Tạo tài khoản'));
      expect(api.calls, isEmpty);
      expect(find.text('Địa chỉ email không hợp lệ.'), findsOneWidget);
      expect(field('email').hitTestable(), findsOneWidget);
      expect(t.getBottomLeft(field('email')).dy, lessThanOrEqualTo(328));
      await t.pumpWidget(const SizedBox());
    },
  );
  for (final dark in [false, true]) {
    testWidgets(
      'Responsive login, registration, lobby and meeting, dark=$dark',
      (t) async {
        app.darkMode = dark;
        const sizes = [
          Size(320, 568),
          Size(360, 800),
          Size(390, 844),
          Size(414, 896),
          Size(479, 800),
          Size(480, 800),
          Size(481, 800),
          Size(599, 800),
          Size(600, 800),
          Size(601, 800),
          Size(768, 1024),
          Size(899, 720),
          Size(900, 720),
          Size(901, 720),
          Size(1023, 768),
          Size(1024, 768),
          Size(1025, 768),
          Size(1099, 720),
          Size(1100, 720),
          Size(1101, 720),
          Size(1280, 720),
          Size(1366, 768),
          Size(1440, 900),
          Size(1920, 1080),
          Size(640, 360),
        ];
        for (final size in sizes) {
          await render(t, size);
        }
        await tap(t, find.text('Đăng ký'));
        for (final size in sizes) {
          await render(t, size);
        }
        signedIn();
        app.signal.connected = true;
        app.catalog = [
          {
            'name': 'Phòng họp ' * 12,
            'code': 'MMR-ABCD2345EFGH6789',
            'people': 4,
            'capacity': 10,
            'status': 'OPEN',
          },
        ];
        for (final size in sizes) {
          await render(t, size);
        }
        app.self = 'me';
        app.room = {
          'name': 'Cuộc họp ' * 10,
          'joinCode': 'MMR-TEST',
          'hostParticipantId': 'me',
          'locked': false,
          'participants': [
            {
              'participantId': 'me',
              'displayName': 'Nguyễn Văn Minh',
              'role': 'HOST',
            },
          ],
        };
        for (final size in sizes) {
          await render(t, size);
        }
        await render(t, const Size(320, 568));
        Future<void> showFooter() async {
          final reveal = find.byKey(const ValueKey('meeting-footer-reveal'));
          if (reveal.evaluate().isNotEmpty) {
            await t.tap(reveal);
            await t.pumpAndSettle();
          }
        }

        for (final camera in [true, false]) {
          await showFooter();
          await tap(
            t,
            find.byTooltip(camera ? 'Chọn camera' : 'Chọn micro và loa'),
          );
          expect(find.text('Loa'), camera ? findsNothing : findsOneWidget);
          expect(
            find.text('Camera trên máy của bạn'),
            camera ? findsOneWidget : findsNothing,
          );
          await tap(t, find.byTooltip('Đóng').last);
          expect(app.media.publishing, isEmpty);
        }
        await showFooter();
        await tap(t, find.byTooltip('Cài đặt'));
        expect(find.text('Chia sẻ màn hình'), findsOneWidget);
        expect(find.text('Giơ tay'), findsOneWidget);
        expect(find.text('Bật âm thanh'), findsOneWidget);
        expect(find.text('Loa'), findsOneWidget);
        expect(find.text('Camera trên máy của bạn'), findsOneWidget);
        expect(app.media.publishing, isEmpty);
        await t.pumpWidget(const SizedBox());
      },
    );
  }
}
