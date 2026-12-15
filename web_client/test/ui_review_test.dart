import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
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

void main() {
  testWidgets(
    'Review reference screens and navigate meeting panels at desktop and mobile widths',
    (tester) async {
      for (final font in [
        ('Instrument Sans', 'InstrumentSans'),
        ('Wix Madefor Display', 'WixMadeforDisplay'),
        ('Source Code Pro', 'SourceCodePro'),
        ('Noto Sans', 'NotoSans'),
      ]) {
        await (FontLoader(
          font.$1,
        )..addFont(rootBundle.load('assets/fonts/${font.$2}.ttf'))).load();
      }
      await (FontLoader(
        'MaterialIcons',
      )..addFont(rootBundle.load('fonts/MaterialIcons-Regular.otf'))).load();
      final app = AppController(_PreviewApi());
      final key = GlobalKey();
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      Future<void> tap(Finder finder) async {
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
        await tester.pumpAndSettle();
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
      await render('auth-reference-size', const Size(960, 600));
      await tap(find.text('Đăng ký').first);
      await tester.pumpAndSettle();
      expect(find.text('Nhập lại mật khẩu'), findsOneWidget);
      await render('register-desktop', const Size(960, 600));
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
      app.catalog = [
        {
          'name': 'Design sync · Nhóm sản phẩm',
          'code': 'MMR-20481920',
          'people': 4,
          'capacity': 10,
          'locked': false,
          'status': 'OPEN',
        },
      ];
      await render('lobby-desktop', const Size(1440, 900));
      await render('lobby-wide', const Size(1920, 1080));
      await render('lobby-tablet', const Size(768, 1024));
      await render('lobby-reference-size', const Size(1100, 700));
      // Room code and PIN stay aligned in the join card.
      final fields = find.byType(TextField);
      expect(
        tester.getTopLeft(fields.at(0)).dy,
        tester.getTopLeft(fields.at(1)).dy,
      );
      await tap(find.byTooltip('Thu gọn thanh điều hướng'));
      await tester.pumpAndSettle();
      await render('lobby-collapsed', const Size(1100, 700));
      await tap(find.byTooltip('Mở thanh điều hướng'));
      await tester.pumpAndSettle();
      await tap(find.text('Tạo phòng mới').first);
      await tester.pumpAndSettle();
      await render('create-room-desktop', const Size(1100, 700));
      await tap(find.text('Hủy'));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextField).at(0), 'MMR-20481920');
      await tester.enterText(find.byType(TextField).at(1), '1234');
      await tap(find.widgetWithText(FilledButton, 'Tham gia').first);
      await tester.pumpAndSettle();
      expect(find.text('Bạn đã sẵn sàng?'), findsOneWidget);
      await render('prejoin-desktop', const Size(1280, 800));
      await render('prejoin-mobile', const Size(390, 844));
      await tap(find.text('Quay lại sảnh'));
      await tester.pumpAndSettle();
      await render('lobby-desktop', const Size(1440, 900));
      await tap(find.text('Lịch sử').first);
      await tester.pumpAndSettle();
      expect(find.text('Lịch sử cuộc họp'), findsOneWidget);
      await render('history-desktop', const Size(1440, 900));
      await tap(find.text('Cài đặt').first);
      await tester.pumpAndSettle();
      expect(find.text('Camera trên máy của bạn'), findsOneWidget);
      await render('settings-desktop', const Size(1440, 900));
      await tap(find.text('Tài khoản'));
      await tester.pumpAndSettle();
      expect(find.text('Lưu thay đổi'), findsOneWidget);
      await render('account-desktop', const Size(1100, 700));
      await tap(find.text('Sảnh chính').first);
      await tester.pumpAndSettle();
      await render('lobby-mobile', const Size(390, 844));
      await render('lobby-small-mobile', const Size(375, 812));
      app.darkMode = true;
      await render('lobby-dark', const Size(1440, 900));
      app.darkMode = false;
      app.self = 'self';
      app.room = {
        'roomId': 'room',
        'name': 'Design sync · Nhóm sản phẩm',
        'joinCode': 'MMR-20481920',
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
      expect(find.byTooltip('Đóng bảng bên'), findsNothing);
      await tap(find.byTooltip('Trong cuộc họp'));
      await tester.pumpAndSettle();
      await render('participants-desktop', const Size(1280, 800));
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
      await tap(find.byTooltip('Tài liệu'));
      await tester.pumpAndSettle();
      expect(find.text('Lưu cho mọi người'), findsOneWidget);
      await tester.enterText(
        find.byType(TextField).last,
        'Thống nhất giao diện mới và các bước tiếp theo.',
      );
      await tap(find.byTooltip('Tài liệu'));
      await tester.pumpAndSettle();
      await tap(find.byTooltip('Tài liệu'));
      await tester.pumpAndSettle();
      expect(
        find.text('Thống nhất giao diện mới và các bước tiếp theo.'),
        findsOneWidget,
      );
      await render('document-mobile', const Size(390, 844));
      await tap(find.byTooltip('Bảng trắng'));
      await tester.pumpAndSettle();
      await render('whiteboard-mobile', const Size(390, 844));
      app.darkMode = true;
      await render('whiteboard-dark', const Size(1440, 900));
      await tap(find.byTooltip('Bảng trắng'));
      await tester.pumpAndSettle();
      await render('meeting-dark', const Size(1440, 900));
      await render('meeting-mobile', const Size(390, 844));
      await render('meeting-small-mobile', const Size(375, 812));
      app.clearError();
      app.darkMode = false;
      app.game = {'revision': 1, 'session': 1, 'players': <JsonMap>[]};
      await render('game-invite', const Size(1280, 800));
      await tap(find.text('Mini game'));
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
