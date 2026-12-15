import 'package:flutter_test/flutter_test.dart';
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
      await t.pumpAndSettle();
    }
    // The test binding reports layout exceptions with the offending widget.
    expect(find.byType(MeetingApp), findsOneWidget, reason: size.toString());
  }

  Future<void> tap(WidgetTester t, Finder finder) async {
    await t.pumpAndSettle();
    await t.ensureVisible(finder);
    await t.pumpAndSettle();
    expect(finder.hitTestable(), findsWidgets);
    await t.tap(finder);
    await t.pumpAndSettle();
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
    testWidgets('UI-07 · logout from shared account at $w', (t) async {
      signedIn();
      await render(t, Size(w.toDouble(), 640));
      if (w == 1024) {
        await t.tapAt(
          t.getCenter(find.byKey(const ValueKey('workspace-pill-sidebar'))),
        );
      }
      await t.pumpAndSettle();
      await tap(t, find.byTooltip('Tài khoản'));
      if (w < 600) {
        await tap(t, find.text('Đăng xuất'));
      } else {
        await tap(t, find.byKey(const ValueKey('sidebar-logout')));
      }
      expect(api.calls.single['action'], 'LOGOUT');
      expect(find.text('Chào mừng bạn'), findsOneWidget);
    });
  }

  testWidgets(
    'Fixed sidebar ignores blank clicks and keeps account menu usable',
    (t) async {
      signedIn();
      await render(t, const Size(1440, 900));
      final rail = find.byKey(const ValueKey('workspace-pill-sidebar'));
      expect(t.getSize(rail).width, 72);
      await tap(t, find.byTooltip('Lịch sử'));
      expect(find.text('Lịch sử cuộc họp'), findsOneWidget);
      expect(t.getSize(rail).width, 72);
      expect(find.byIcon(Icons.menu_rounded), findsNothing);
      await t.tapAt(
        t.getCenter(find.byKey(const ValueKey('workspace-pill-sidebar'))),
      );
      await t.pumpAndSettle();
      expect(t.getSize(rail).width, 72);
      await tap(t, find.byTooltip('Tài khoản'));

      expect(find.text('Lưu thay đổi'), findsOneWidget);
      expect(t.getSize(rail).width, 72);
      await t.tapAt(t.getCenter(rail));
      await t.pumpAndSettle();
      expect(t.getSize(rail).width, 72);
      await render(t, const Size(600, 352));
      await tap(t, find.byTooltip('Tài khoản'));
      final settings = find.byTooltip('Cài đặt');
      final avatar = find.byKey(const ValueKey('sidebar-account'));
      final logout = find.byKey(const ValueKey('sidebar-logout'));
      expect(t.getCenter(settings).dy, greaterThan(t.getCenter(avatar).dy));
      expect(t.getCenter(avatar).dy, t.getCenter(logout).dy);
      expect(t.getCenter(avatar).dx, lessThan(t.getCenter(logout).dx));
      expect(t.getCenter(logout).dy, lessThan(t.getTopLeft(rail).dy));
      await tap(t, logout);
      expect(api.calls.last['action'], 'LOGOUT');
      await t.pumpWidget(const SizedBox());
    },
  );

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
      await tap(t, find.text('Tài khoản').last);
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
        for (final camera in [true, false]) {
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
