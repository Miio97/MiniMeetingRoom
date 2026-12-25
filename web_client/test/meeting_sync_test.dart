import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter/services.dart';
import 'package:flutter/gestures.dart';
import 'package:material_ui/material_ui.dart'
    show FilledButton, ListTile;
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/media/meeting_media.dart';

import 'package:minimeeting_web/signaling/signaling_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';
import 'package:minimeeting_web/ui/meeting_app.dart';
import 'package:minimeeting_web/platform/platform.dart';

import 'workspace_pump.dart';

class _SessionApi extends _Api {
  bool expired = false;
  String? resumedToken;
  @override
  Future<JsonMap> request(
    String path, {
    JsonMap? body,
    String? requestId,
  }) async {
    if (path == 'config') return {'signalingUrl': 'wss://meeting.test'};
    if (path == 'auth') {
      if (body?['action'] == 'LOGIN') {
        return {
          'user': {'id': 1},
          'token': 'saved-token',
        };
      }
      if (body?['action'] == 'RESUME_SESSION') {
        resumedToken = token;
        if (expired) throw const MeetingException('SESSION_EXPIRED');
        return {
          'user': {'id': 1},
          'token': token,
        };
      }
      return {};
    }
    return super.request(path, body: body, requestId: requestId);
  }
}

JsonMap person(String id, {bool audio = false}) => {
  'participantId': id,
  'displayName': id,
  'role': id == 'self' ? 'HOST' : 'MEMBER',
  'mediaState': {'audioPublishing': audio},
};

JsonMap snapshot(int revision) => {
  'name': 'Sync test',
  'joinCode': 'CODE',
  'roomId': 'r',
  'revision': revision,
  'hostParticipantId': 'self',
  'locked': false,
  'participants': [person('self'), person('guest')],
  'collaborationRoom': {
    'id': 12,
    'hostId': 1,
    'participants': [
      {'userId': 1, 'displayName': 'self', 'role': 'CHU_PHONG'},
      {'userId': 2, 'displayName': 'guest', 'role': 'THANH_VIEN'},
    ],
  },
};

JsonMap chat(int id) => {
  'id': id,
  'displayName': 'guest',
  'content': 'chat $id',
};

class _Api extends ApiClient {
  _Api() : super(Uri.parse('https://meeting.test'));
  final decisions = <(String, int)>[];
  @override
  Future<JsonMap> request(
    String path, {
    JsonMap? body,
    String? requestId,
  }) async {
    if (path == 'room-control') {
      decisions.add((body!['action'] as String, body['target'] as int));
    }
    return {
      'preview': {'roomId': 'r', 'name': 'Preview'},
    };
  }
}

class _Media extends MeetingMedia {
  Set<String> visible = {};
  String? focus;
  String? quality;
  @override
  void visibleVideos(Set<String> ids, String? primary, [String layer = 'low']) {
    quality = layer;
    visible = ids;
    focus = primary;
  }

  final received = <JsonMap>[];
  @override
  final List<MediaFeed> feeds = [];
  @override
  Set<String> get publishing => {};
  @override
  String? get notice => null;
  @override
  Future<void> reconcile(JsonMap sources) async => received.add(sources);
  @override
  Future<void> reset() async {}
  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

class _Signal extends SignalingClient {
  final pushes = StreamController<JsonMap>.broadcast(sync: true);
  final calls = <(String, JsonMap)>[];
  final replies = <String, FutureOr<JsonMap> Function(JsonMap)>{};
  @override
  Stream<JsonMap> get events => pushes.stream;
  @override
  int serverGeneration = 1;
  @override
  Future<void> connect(Uri uri, String token) async {
    serverGeneration++;
    connected = true;
  }

  @override
  Future<void> dispose() async {
    await pushes.close();
    await super.dispose();
  }

  List<JsonMap> sent(String type) =>
      calls.where((c) => c.$1 == type && c.$2['screenOnly'] != true).map((c) => c.$2).toList();
  void push(String type, JsonMap body) =>
      pushes.add({'type': type, 'roomId': 'r', 'body': body});
  JsonMap sources(int revision, [String camera = 'cam']) => {
    'revision': revision,
    'generation': serverGeneration,
    'snapshot': true,
    'sources': {
      'VIDEO': {'guest': camera},
    },
  };
  @override
  Future<JsonMap> request(
    String type,
    JsonMap body, {
    String? id,
    String? inRoom,
  }) async {
    calls.add((type, body));
    if (replies.containsKey(type)) return await replies[type]!(body);
    return switch (type) {
      'JOIN_ROOM' || 'RESUME_ROOM' => {
        'join': {'room': snapshot(1), 'selfParticipantId': 'self'},
      },
      'GET_ADMISSION_VIEW' => {
        'admission': {'version': 1, 'state': <String, dynamic>{}},
      },
      'STAGE_WATCH' => {
        'revision': 1,
        'primary': 'self',
        'sharing': false,
        'order': ['self', 'guest'],
      },
      'FILES_WATCH' => {
        'version': 0,
        'files': <JsonMap>[],
        'more': false,
        'next': 0,
      },
      'CHAT_HISTORY' => {'messages': <JsonMap>[]},
      'INTERACTION_SYNC' => {
        'hands': <String>[],
        'wb': {'open': true},
        'boardRevision': 0,
        'strokes': <JsonMap>[],
        'done': true,
      },
      'MEDIA_WATCH' => sources(3),
      'ROOM_CATALOG_WATCH' || 'DOC_GET' => {},
      _ => throw StateError('Unexpected request: $type'),
    };
  }
}

void main() {
  late AppController app;
  late _Signal signal;
  late _Media media;

  setUp(() {
    signal = _Signal()..connected = true;
    media = _Media();

    app =
        AppController(
            _Api()..token = 'test',
            signaling: signal,
            meetingMedia: media,
          )
          ..config = {'signalingUrl': 'wss://meeting.test'}
          ..user = {'id': 1, 'displayName': 'self'};
  });

  Future<void> tap(WidgetTester tester, String title) async {
    await tester.tap(find.text(title).first);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
  }

  Future<void> open(WidgetTester tester, String code) async {
    await tester.enterText(find.byType(EditableText).first, code);
    await tap(tester, 'Tham gia');
  }

  testWidgets('Browser launch leaves the lobby in place for codes and links', (tester) async {
    await tester.binding.setSurfaceSize(const Size(1440, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    final requests = <JsonMap>[];
    app.openRoomTab = requests.add;
    await tester.pumpWidget(MeetingApp(controller: app));
    for (final input in ['MMR-ABCDEFGHJKLMNPQR', 'https://meeting.test/?room=MMR-ABCDEFGHJKLMNPQS']) {
      await open(tester, input);
      await tap(tester, 'Vào phòng họp');
      expect(app.room, isNull);
      expect(find.byKey(const ValueKey('room-tab-strip')), findsNothing);
      expect(find.text('Tham gia'), findsWidgets);
    }
    expect(requests.map((r) => r['code']), ['MMR-ABCDEFGHJKLMNPQR', 'MMR-ABCDEFGHJKLMNPQS']);
    expect(requests.every((r) => r['account'] == 1 && r['action'] == 'join'), isTrue);
    expect(signal.sent('JOIN_ROOM'), isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  test('A tab cannot join with another account', () async {
    await expectLater(app.enterRoom({'action': 'join', 'account': 2}),
        throwsA(isA<MeetingException>()));
    expect(signal.sent('JOIN_ROOM'), isEmpty);
  });

  test('Tab visibility controls the foreground media state', () async {
    await app.focusRoom(false);
    expect(app.roomForeground, isFalse);
    await app.focusRoom(true);
    expect(app.roomForeground, isTrue);
  });

  test('Reload restores the saved session and logout clears it', () async {
    const key = 'session-https://meeting.test';
    writePreference(key, '');
    final first = AppController(
      _SessionApi(),
      signaling: _Signal(),
      meetingMedia: _Media(),
    );
    await first.login('user', 'password');
    expect(readPreference(key), 'saved-token');
    first.dispose();
    final api = _SessionApi();
    final reloaded = AppController(
      api,
      signaling: _Signal(),
      meetingMedia: _Media(),
    );
    await reloaded.initialize();
    expect(api.resumedToken, 'saved-token');
    expect(reloaded.user?['id'], 1);
    expect(reloaded.signal.connected, isTrue);
    await reloaded.logout();
    expect(readPreference(key), '');
    expect(api.token, isNull);
    reloaded.dispose();
  });

  test('Expired sessions are removed on reload', () async {
    const key = 'session-https://meeting.test';
    writePreference(key, 'expired-token');
    final api = _SessionApi()..expired = true;
    final reloaded = AppController(
      api,
      signaling: _Signal(),
      meetingMedia: _Media(),
    );
    await reloaded.initialize();
    expect(readPreference(key), '');
    expect(reloaded.user, isNull);
    expect(api.token, isNull);
    reloaded.dispose();
  });

  testWidgets('Only the host can reopen a closed room after prejoin', (
    tester,
  ) async {
    await tester.binding.setSurfaceSize(const Size(390, 844));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    app.catalogLoaded = true;
    app.catalog = [
      for (final host in [1, 2])
        {
          'id': host,
          'hostId': host,
          'name': 'Old room $host',
          'code': 'CODE',
          'status': 'DA_DONG',
          'people': 0,
          'capacity': 10,
        },
    ];
    signal.replies['REOPEN_ROOM'] = (_) => {'room': snapshot(1)};
    await tester.pumpWidget(MeetingApp(controller: app));
    await tester.pumpWorkspace();
    final reopen = find.byTooltip('Mở lại');
    expect(reopen, findsOneWidget);
    await tester.ensureVisible(reopen);
    await tester.pumpWorkspace();
    await tester.tap(reopen);
    await tester.pumpWorkspace();
    expect(signal.sent('REOPEN_ROOM'), isEmpty);
    final enter = find.text('Mở lại và vào phòng');
    await tester.ensureVisible(enter);
    await tester.pumpWorkspace();
    await tester.tap(enter);
    await tester.pumpWorkspace();
    expect(signal.sent('REOPEN_ROOM').single, {'joinCode': 'CODE'});
    expect(signal.sent('JOIN_ROOM').single['pin'], '');
    expect(app.host, isTrue);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'Inbox invitation previews before joining with the server grant',
    (tester) async {
      signal.replies['INBOX_SYNC'] = (_) => {
        'items': [
          {
            'id': 7,
            'read': false,
            'kind': 'INVITATION',
            'detail': 'Mời họp video',
            'created': 1000,
            'invitationId': 'grant',
            'joinCode': 'CODE',
          },
        ],
        'unread': 1,
      };
      signal.replies['INBOX_READ'] = (_) => {};
      await tester.pumpWidget(MeetingApp(controller: app));
      await tester.pumpWorkspace();
      await tester.runAsync(() async {
        signal.pushes.add({
          'type': 'INBOX_CHANGED',
          'body': <String, dynamic>{'detail': 'Mời họp video'},
        });
        await Future<void>.delayed(Duration.zero);
      });
      await tester.pumpWorkspace();
      expect(app.unread, 1);
      await tester.tap(find.byTooltip('Thông báo (1 chưa đọc)'));
      await tester.pumpWorkspace();
      await tester.tap(find.widgetWithText(ListTile, 'Mời họp video'));
      await tester.pumpWorkspace();
      expect(signal.sent('INBOX_READ').single['id'], 7);
      expect(signal.sent('JOIN_ROOM'), isEmpty);
      expect(find.text('Bạn đã sẵn sàng?'), findsOneWidget);
      final enter = find.text('Vào phòng họp');
      await tester.ensureVisible(enter);
      await tester.pumpWorkspace();
      await tester.tap(enter);
      await tester.pumpWorkspace();
      expect(signal.sent('JOIN_ROOM').single['invitationId'], 'grant');
      expect(signal.sent('JOIN_ROOM').single['pin'], '');
      await tester.pumpWidget(const SizedBox());
    },
  );

  test('A room reopened on another device can still be joined', () async {
    signal.replies['REOPEN_ROOM'] = (_) =>
        throw const MeetingException('ROOM_ALREADY_ACTIVE');
    signal.replies['LOOKUP_ROOM'] = (_) => {
      'preview': {'roomId': 'r'},
    };
    await app.reopenRoom('CODE');
    expect(signal.sent('JOIN_ROOM').single['joinCode'], 'CODE');
    app.dispose();
  });

  test('Cleanup blocks reopen without creating a new room', () async {
    signal.replies['REOPEN_ROOM'] = (_) =>
        throw const MeetingException('ROOM_CLEANING');
    await app.perform(() => app.reopenRoom('CODE'));
    expect(app.error, contains('dọn dữ liệu'));
    expect(signal.sent('JOIN_ROOM'), isEmpty);
    expect(signal.roomId, isNull);
    app.dispose();
  });

  testWidgets('JavaFX ink sits inside the browser video frame and clears', (tester) async {
    await tester.binding.setSurfaceSize(const Size(1100, 680));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await app.joinRoom('code', 'pin');
    final ratio = ValueNotifier(9 / 16);
    addTearDown(ratio.dispose);
    media.feeds.add(MediaFeed('guest-screen', 'guest', 'SCREEN', Object(), aspectRatio: ratio));
    await tester.pumpWidget(MeetingApp(controller: app));
    final frame = find.byKey(const ValueKey('share-native-frame'));
    final layer = find.byKey(const ValueKey('share-annotation-layer'));
    expect(frame, findsOneWidget);
    expect(layer, findsNothing);
    signal.push('SCREEN_ANNOTATION_STROKE', {
      'layer': 'screen', 'screenRevision': 1, 'id': 'pen-demo',
      'kind': 'PEN', 'color': '#FF5D5D', 'width': 4, 'pts': [.2, .3, .6, .7],
    });
    await tester.pump();
    expect(layer, findsOneWidget);
    expect(tester.getRect(layer), tester.getRect(frame));
    ratio.value = 2.4;
    await tester.pump();
    expect(tester.getRect(layer), tester.getRect(frame));
    expect(app.strokes, isEmpty);
    signal.push('SCREEN_ANNOTATION_CLEARED', {'layer': 'screen', 'screenRevision': 2});
    await tester.pump();
    expect(layer, findsNothing);
    await tester.pumpWidget(const SizedBox());
  });

  for (final reason in [
    'TU_ROI',
    'BI_MOI_RA',
    'DEVICE_REPLACED',
    'OTHER_REASON',
  ]) {
    test('Room exit does not expose $reason', () async {
      await app.joinRoom('code', 'pin');
      signal.push('ROOM_LEFT', {'reason': reason});
      await Future<void>.delayed(Duration.zero);
      expect(app.room, isNull);
      if (reason == 'TU_ROI') {
        expect(app.info, isNull);
      } else {
        expect(app.info, isNotNull);
        expect(app.info, isNot(contains(reason)));
      }
    });
  }

  testWidgets(
    'Room header idles, reveals at the top edge and preserves sharing and REC',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(1440, 900));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await app.joinRoom('code', 'pin');
      app.room!['roomType'] = 'CLASSROOM';
      app.meetingStage!['sharing'] = true;
      app.recording = {
        'active': ['self'],
      };
      final ratio = ValueNotifier(9 / 16);
      media.feeds.add(
        MediaFeed(
          'local-SCREEN',
          'self',
          'SCREEN',
          Object(),
          local: true,
          aspectRatio: ratio,
        ),
      );
      await tester.pumpWidget(MeetingApp(controller: app));
      final header = find.byKey(const ValueKey('meeting-header'));
      final frame = find.byKey(const ValueKey('share-native-frame'));
      final initialHeight = tester.getSize(frame).height;
      final source = tester.element(frame);
      expect(header, findsOneWidget);
      await tester.pump(const Duration(seconds: 3));
      await tester.pump(const Duration(milliseconds: 200));
      expect(header, findsNothing);
      final expandedHeight = tester.getSize(frame).height;
      expect(expandedHeight, greaterThan(initialHeight));
      expect(tester.getSize(frame).aspectRatio, closeTo(9 / 16, .001));
      expect(tester.element(frame), same(source));
      expect(
        find.byKey(const ValueKey('meeting-recording-status')),
        findsOneWidget,
      );
      expect(signal.sent('SCREEN_STOP'), isEmpty);
      final mouse = await tester.createGesture(kind: PointerDeviceKind.mouse);
      await mouse.addPointer(location: const Offset(700, 200));
      for (var i = 0; i < 30; i++) {
        await mouse.moveTo(const Offset(700, 2));
        await tester.pump(const Duration(milliseconds: 12));
        await mouse.moveTo(const Offset(700, 200));
      }
      await tester.pump(const Duration(milliseconds: 300));
      expect(header, findsNothing);
      await mouse.moveTo(const Offset(700, 2));
      await tester.pump(const Duration(milliseconds: 250));
      expect(header, findsNothing);
      await tester.pump(const Duration(milliseconds: 40));
      await tester.pumpAndSettle();
      expect(tester.getSize(frame).height, expandedHeight);
      expect(tester.element(frame), same(source));
      expect(header, findsOneWidget);
      await mouse.moveTo(tester.getCenter(header));
      await tester.pump(const Duration(seconds: 4));
      expect(header, findsOneWidget);
      await mouse.moveTo(const Offset(700, 400));
      await tester.pump(const Duration(seconds: 3));
      await tester.pumpAndSettle();
      expect(header, findsNothing);
      await tester.tap(find.byKey(const ValueKey('meeting-header-reveal')));
      await tester.pumpAndSettle();
      expect(header, findsOneWidget);
      Focus.of(tester.element(find.byTooltip('Sao chép mã phòng'))).requestFocus();
      await tester.pump();
      await tester.pump(const Duration(seconds: 4));
      expect(header, findsOneWidget);
      await mouse.removePointer();
      await tester.pumpWidget(const SizedBox());
      ratio.dispose();
    },
  );

  test('Catch-up is opt-in, keeps markers on resume and purges a missed revocation', () async {
    await app.joinRoom('code', 'pin');
    final c = app.catchUp;
    expect(c.allowed, isFalse);
    c.toggle();
    expect(c.capturing, isFalse);
    signal.replies['RECORDING_CATCHUP'] = (body) => {
      'revision': 1, 'catchUp': body['allowed'], 'catchUpEpoch': 1,
    };
    await c.grant(true);
    expect(signal.sent('RECORDING_CATCHUP').single, {'allowed': true});
    expect(c.capturing, isFalse);
    c.setAuto(true);
    await app.focusRoom(false);
    expect(c.capturing, isTrue);
    c.mark('Gọi tên');
    c.lost();
    expect(c.allowed, isFalse);
    expect(c.capturing, isFalse);
    signal.push('RECORDING_CHANGED', {'revision': 2, 'catchUp': true, 'catchUpEpoch': 1});
    c.reconnected();
    expect(c.marks.single.label, 'Gọi tên');
    await app.focusRoom(true);
    expect(c.returning, isTrue);
    c.lost();
    signal.push('RECORDING_CHANGED', {'revision': 4, 'catchUp': true, 'catchUpEpoch': 3});
    c.reconnected();
    expect(c.marks, isEmpty);
    expect(c.returning, isFalse);
    c.toggle();
    c.mark('Câu hỏi');
    expect(c.capturing, isTrue);
    signal.push('RECORDING_CHANGED', {'revision': 5, 'catchUp': false, 'catchUpEpoch': 4});
    signal.push('RECORDING_CHANGED', {'revision': 3, 'catchUp': true, 'catchUpEpoch': 3});
    expect(c.allowed, isFalse);
    expect(c.capturing, isFalse);
    expect(c.marks, isEmpty);
    expect(signal.sent('RECORDING_START'), isEmpty);
    c.setAuto(false);
    app.dispose();
  });

  testWidgets('Meeting settings expose opt-in and the return prompt', (tester) async {
    await tester.binding.setSurfaceSize(const Size(1280, 800));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await app.joinRoom('code', 'pin');
    signal.replies['RECORDING_CATCHUP'] = (body) => {
      'revision': 1, 'catchUp': body['allowed'], 'catchUpEpoch': 1,
    };
    await tester.pumpWidget(MeetingApp(controller: app));
    await tester.tap(find.byTooltip('Cài đặt'));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('Nghe bù'));
    await tap(tester, 'Nghe bù');
    await tester.pumpAndSettle();
    await tap(tester, 'Cho phép cả phòng nghe bù');
    expect(app.catchUp.allowed, isTrue);
    await tap(tester, 'Tự lưu khi chuyển sang tab khác');
    await tap(tester, 'Xong');
    await tester.tap(find.byTooltip('Đóng').last);
    await tester.pumpAndSettle();
    await app.focusRoom(false);
    await tester.pump();
    await app.focusRoom(true);
    await tester.pumpAndSettle();
    expect(app.catchUp.manual, isFalse);
    expect(find.text('Về trực tiếp'), findsOneWidget);
    await tester.ensureVisible(find.text('Về trực tiếp'));
    await tap(tester, 'Về trực tiếp');
    expect(app.catchUp.returning, isFalse);
    expect(app.catchUp.capturing, isFalse);
    app.catchUp.setAuto(false);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('Web host grants, denies and revokes desktop recording', (tester) async {
    await tester.binding.setSurfaceSize(const Size(1280, 800));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await app.joinRoom('code', 'pin');
    var revision = 0;
    signal.replies['RECORDING_PERMISSION'] = (body) => {
      'revision': ++revision,
      'allowed': <String>[if (body['allowed'] == true) 'guest'],
    };
    await tester.pumpWidget(MeetingApp(controller: app));
    await tester.tap(find.byTooltip('Trong cuộc họp'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Quyền ghi hình'));
    await tester.pumpAndSettle();
    Future<void> decide(String label, bool allowed) async {
      await tester.ensureVisible(find.text(label));
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
      expect(signal.sent('RECORDING_PERMISSION').last, {
        'targetParticipantId': 'guest',
        'allowed': allowed,
      });
    }
    await decide('Cho phép tất cả', true);
    await decide('Thu hồi tất cả', false);
    await decide('Cho phép', true);
    signal.push('RECORDING_CHANGED', {
      'revision': ++revision,
      'allowed': ['guest'],
      'paused': ['guest'],
    });
    await tester.pumpAndSettle();
    expect(find.text('Tạm dừng ghi · guest'), findsOneWidget);
    await decide('Thu hồi', false);
    await tester.binding.setSurfaceSize(const Size(390, 844));
    await tester.pumpAndSettle();
    // The narrow layout opens a separate full-width member panel.
    await tester.tap(find.text('Quyền ghi hình'));
    await tester.pumpAndSettle();
    for (final allow in [false, true]) {
      signal.push('RECORDING_CHANGED', {
        'revision': ++revision,
        'requested': ['guest'],
      });
      await tester.pumpAndSettle();
      expect(find.text('1 yêu cầu đang chờ duyệt'), findsOneWidget);
      await decide(allow ? 'Duyệt' : 'Từ chối', allow);
    }
    signal.push('RECORDING_CHANGED', {'revision': 1, 'allowed': []});
    await tester.pumpAndSettle();
    expect(find.text('Thu hồi'), findsOneWidget);
    app.room!['hostParticipantId'] = 'guest';
    await tester.pumpWidget(MeetingApp(controller: app));
    expect(find.text('Quyền ghi hình'), findsNothing);
    expect(signal.sent('RECORDING_START'), isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'Host notices pin one request, dismiss safely and send the right decision',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(1280, 800));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await app.joinRoom('code', 'pin');
      await tester.pumpWidget(MeetingApp(controller: app));
      void waiting(int version, List<int> ids) {
        signal.push('ADMISSION_CHANGED', {
          'admission': {
            'version': version,
            'state': {
              'waiting': [
                for (final id in ids)
                  <String, dynamic>{'userId': id, 'name': 'Guest $id'},
              ],
            },
          },
        });
      }

      waiting(2, [11, 12, 13]);
      signal.push('HAND_CHANGED', {
        'raised': ['guest', 'self'],
      });
      await tester.pumpAndSettle();
      expect(find.text('guest đã giơ tay'), findsOneWidget);
      expect(find.text('self đã giơ tay'), findsNothing);
      String? clipboard;
      tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
        SystemChannels.platform,
        (call) async {
          if (call.method == 'Clipboard.setData') {
            clipboard = call.arguments['text'] as String;
          }
          return null;
        },
      );
      await tester.tap(find.byTooltip('Sao chép mã phòng'));
      await tester.pump(const Duration(milliseconds: 200));
      await tester.pumpAndSettle();
      expect(clipboard, 'CODE');
      expect(find.text('Đã sao chép mã phòng'), findsOneWidget);
      await tester.tap(find.byTooltip('Thông tin phòng'));
      await tester.pumpAndSettle();
      expect(find.text('Mã phòng'), findsOneWidget);
      await tester.tap(find.byTooltip('Sao chép liên kết mời'));
      await tester.pumpAndSettle();
      expect(clipboard, 'https://meeting.test/?room=CODE');
      expect(find.byTooltip('Đóng thông báo'), findsNWidgets(3));
      await tester.pump(const Duration(seconds: 7));
      expect(find.byTooltip('Đóng thông báo'), findsOneWidget);
      await tester.tap(find.byTooltip('Đóng thông báo'));
      await tester.pump();
      waiting(3, [11, 12, 13]);
      await tester.pump();
      expect(find.text('Guest 12 muốn tham gia'), findsOneWidget);
      expect((app.api as _Api).decisions, isEmpty);
      await tester.tap(find.byKey(const ValueKey('notice-approve-12')));
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const ValueKey('notice-reject-13')));
      await tester.pumpAndSettle();
      expect((app.api as _Api).decisions, [
        ('ROOM_PENDING_APPROVE', 12),
        ('ROOM_PENDING_REJECT', 13),
      ]);
      waiting(4, []);
      await tester.pump();
      app.room!['locked'] = true;
      waiting(5, [11]);
      await tester.pump();
      expect(
        tester
            .widget<FilledButton>(
              find.byKey(const ValueKey('notice-approve-11')),
            )
            .onPressed,
        isNull,
      );
      app.room!['hostParticipantId'] = 'guest';
      await tester.pumpWidget(MeetingApp(controller: app));
      expect(find.text('Guest 11 muốn tham gia'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  for (final size in [
    const Size(375, 812),
    const Size(1100, 680),
    const Size(1536, 686),
    const Size(1920, 1080),
  ]) {
    testWidgets(
      'Share keeps its ratio and position during notices at ${size.width}',
      (tester) async {
        await tester.binding.setSurfaceSize(size);
        addTearDown(() => tester.binding.setSurfaceSize(null));
        await app.joinRoom('code', 'pin');
        app.room!['roomType'] = 'CLASSROOM';
        app.meetingStage!['sharing'] = true;
        app.recording = {
          'active': ['self'],
        };
        final ratio = ValueNotifier(2.4);
        media.feeds.add(
          MediaFeed(
            'local-SCREEN',
            'self',
            'SCREEN',
            Object(),
            local: true,
            aspectRatio: ratio,
          ),
        );
        await tester.pumpWidget(MeetingApp(controller: app));
        final frame = find.byKey(const ValueKey('share-native-frame'));
        final before = tester.getRect(frame);
        final scanner = find.byTooltip('Quét nội dung');
        expect(scanner, findsOneWidget);
        expect(before.contains(tester.getCenter(scanner)), isTrue);
        expect(before.width / before.height, closeTo(2.4, .001));
        if (size.width < 600) {
          expect(before.width, greaterThan(240));
          expect(tester.getCenter(find.byKey(const ValueKey('meeting-side-strip'))).dx, greaterThan(before.right));
        }
        expect(find.text('Dừng chia sẻ'), findsOneWidget);
        expect(
          find.byKey(const ValueKey('meeting-recording-status')),
          findsOneWidget,
        );
        await app.perform(
          () async => throw const MeetingException('TEST', 'Thử thông báo'),
        );
        await tester.pump();
        final toast = find.byKey(const ValueKey('meeting-toast'));
        expect(tester.getSize(toast).width, lessThan(size.width));
        expect(tester.getRect(frame), before);
        await tester.tap(find.byTooltip('Đóng thông báo'));
        await tester.pump();
        expect(toast, findsNothing);
        expect(tester.getRect(frame), before);
        ratio.value = 9 / 16;
        await tester.pump();
        expect(tester.getSize(frame).aspectRatio, closeTo(9 / 16, .001));
        await app.perform(() async {
          app.info = 'Đã lưu bản ghi';
        });
        await tester.pump();
        expect(toast, findsOneWidget);
        await tester.pump(const Duration(seconds: 6));
        expect(toast, findsNothing);
        await tester.pumpWidget(const SizedBox());
        ratio.dispose();
      },
    );
  }

  testWidgets('Social grid caps streams and counts all hidden members', (
    tester,
  ) async {
    await app.joinRoom('code', 'pin');
    app.room!['roomType'] = 'SOCIAL';
    for (final size in [2, 3, 6, 7, 12, 13, 20]) {
      app.room!['participants'] = [
        person('self'),
        for (int i = 1; i < size; i++) person('p$i'),
      ];
      signal.push('MEETING_STAGE', {
        'revision': size + 10,
        'primary': 'self',
        'sharing': false,
        'order': ['p${size - 1}', 'self'],
      });
      await tester.pump();
      expect(media.visible.length, size > 12 ? 11 : size);
      expect(media.visible.contains('p${size - 1}'), isTrue);
      expect(media.focus, isNull);
      expect(
        media.quality,
        size <= 2
            ? 'high'
            : size <= 6
            ? 'mid'
            : 'low',
      );
    }
    await tester.pumpWidget(MeetingApp(controller: app));
    expect(find.text('+9'), findsOneWidget);
    expect(find.byKey(const ValueKey('seat-p19')), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('Personal seats turn vertically in a narrow window', (
    tester,
  ) async {
    await app.joinRoom('code', 'pin');
    app.room!['roomType'] = 'PERSONAL';
    addTearDown(() => tester.binding.setSurfaceSize(null));
    for (final width in [1560.0, 440.0]) {
      await tester.binding.setSurfaceSize(Size(width, 800));
      await tester.pumpWidget(MeetingApp(controller: app));
      await tester.pumpAndSettle();
      final a = tester.getRect(find.byKey(const ValueKey('seat-self')));
      final b = tester.getRect(find.byKey(const ValueKey('seat-guest')));
      expect(a.size, b.size);
      expect(width > 1000 ? a.top : a.left, width > 1000 ? b.top : b.left);
      expect(
        width > 1000 ? b.left : b.top,
        greaterThan(width > 1000 ? a.right : a.bottom),
      );
    }
    await tester.pumpWidget(const SizedBox());
  });

  test(
    'Stage chooses only the main and visible thumbnail videos for each layout',
    () async {
      await app.joinRoom('code', 'pin');
      app.room!['participants'] = [
        person('self'),
        for (var i = 0; i < 8; i++) person('p$i'),
      ];
      signal.push('MEETING_STAGE', {
        'revision': 2,
        'primary': 'p3',
        'sharing': false,
        'order': ['p3', 'p1', 'p7', 'self', 'p0', 'p2', 'p4', 'p5', 'p6'],
      });
      await Future<void>.delayed(Duration.zero);
      app.room!['roomType'] = 'CLASSROOM';
      signal.push('MEETING_STAGE', {...app.meetingStage!});
      expect(media.focus, 'p3');
      expect(media.visible, {'p3', 'p1', 'p7', 'self'});
      app.room!['roomType'] = 'WEBINAR';
      signal.push('MEETING_STAGE', {...app.meetingStage!});
      expect(media.visible.length, 6);
      app.room!['roomType'] = 'MEETING';
      app.setMeetingLayout('top');
      expect(app.sideCount, 5);
      app.setMeetingLayout('bottom');
      expect(app.sideCount, 5);
      app.setMeetingLayout('float');
      signal.push('MEETING_STAGE', {...app.meetingStage!});
      expect(media.visible, {'p3', 'p1'});
      signal.push('MEETING_STAGE', {
        'revision': 3,
        'primary': 'p4',
        'sharing': true,
        'order': ['p1', 'p7', 'p4', 'self'],
      });
      await Future<void>.delayed(Duration.zero);
      expect(media.focus, isNull);
      expect(media.visible, {'p1'});
    },
  );

  test(
    'File metadata deltas update locally and a version gap reloads a snapshot',
    () async {
      await app.joinRoom('code', 'pin');
      final requests = signal.sent('FILES_WATCH').length;
      signal.push('FILES_DELTA', {
        'baseVersion': 0,
        'version': 1,
        'added': [
          {
            'id': 9,
            'transport': 'rtc',
            'originalName': 'notes.txt',
            'sizeBytes': 1,
          },
        ],
        'removed': <String>[],
      });
      await Future<void>.delayed(Duration.zero);
      expect(app.directOffers.single['id'], 9);
      expect(signal.sent('FILES_WATCH').length, requests);
      signal.push('FILES_DELTA', {
        'baseVersion': 1,
        'version': 2,
        'added': <JsonMap>[],
        'removed': ['rtc:9'],
      });
      await Future<void>.delayed(Duration.zero);
      expect(app.directOffers, isEmpty);
      signal.push('FILES_DELTA', {
        'baseVersion': 9,
        'version': 10,
        'added': <JsonMap>[],
        'removed': <String>[],
      });
      await Future<void>.delayed(Duration.zero);
      expect(signal.sent('FILES_WATCH').length, requests + 1);
    },
  );

  test('Admission waits for push without periodic status requests', () async {
    signal.replies['JOIN_ROOM'] = (_) =>
        throw const MeetingException('APPROVAL_PENDING');
    var approved = false;
    signal.replies['ADMISSION_STATUS'] = (_) {
      if (!approved) throw const MeetingException('APPROVAL_PENDING');
      return {
        'join': {'room': snapshot(1), 'selfParticipantId': 'self'},
      };
    };
    signal.replies['ADMISSION_ACK'] = (_) => {};
    await app.joinRoom('code', 'pin');
    await Future<void>.delayed(Duration.zero);
    expect(app.waiting, isTrue);
    final requests = signal.sent('ADMISSION_STATUS').length;
    await Future<void>.delayed(const Duration(milliseconds: 3100));
    expect(signal.sent('ADMISSION_STATUS').length, requests);
    approved = true;
    signal.push('ADMISSION_DECISION', {'decisionId': 'd', 'approved': true});
    await Future<void>.delayed(Duration.zero);
    expect(app.waiting, isFalse);
    expect(app.room, isNotNull);
    expect(signal.sent('ADMISSION_ACK'), hasLength(1));
  });

  test('Changes received before the join reply survive installation of the snapshot', () async {
    final join = Completer<JsonMap>();
    signal.replies['JOIN_ROOM'] = (_) => join.future;
    final entering = app.joinRoom('code', 'pin');
    await Future<void>.delayed(Duration.zero);
    signal.push('PARTICIPANT_STATE', {
      'delta': {
        'revision': 2,
        'userId': 2,
        'member': person('guest', audio: true),
      },
    });
    join.complete({
      'join': {'room': snapshot(1), 'selfParticipantId': 'self'},
    });
    await entering;
    expect(app.room!['revision'], 2);
    expect(app.participants.last['mediaState']['audioPublishing'], true);
    expect(signal.sent('GET_ROOM'), isEmpty);
  });

  test('Roster pushes preserve unaffected rows and only a revision gap requests a snapshot', () async {
    await app.joinRoom('code', 'pin');
    final self = app.participants.first;
    final change = {
      'delta': {
        'revision': 2,
        'userId': 2,
        'member': person('guest', audio: true),
      },
    };
    signal.push('PARTICIPANT_STATE', change);
    signal.push('PARTICIPANT_STATE', change);
    expect(app.participants.first, same(self));
    expect(app.participants.last['mediaState']['audioPublishing'], true);
    signal.push('PARTICIPANT_JOINED', {
      'delta': {'revision': 3, 'userId': 3, 'member': person('third')},
    });
    signal.replies['SET_LOCKED'] = (body) {
      expect(body['sinceRevision'], 3);
      return {
        'delta': {'revision': 4, 'locked': true},
      };
    };
    await app.lockRoom();
    signal.push('PARTICIPANT_LEFT', {
      'delta': {'revision': 5, 'removed': 'third', 'host': 'self'},
    });
    signal.push('ROOM_STATE', {
      'delta': {'revision': 6, 'host': 'guest'},
    });
    expect(app.room!['locked'], true);
    expect(app.host, false);
    expect(app.admission, isNull);
    expect(app.participants.last['role'], 'HOST');
    expect(app.room!['collaborationRoom']['hostId'], 2);
    expect(app.room!['collaborationRoom']['people'], 2);
    expect(signal.sent('GET_ROOM'), isEmpty);
    expect(signal.sent('GET_ADMISSION_VIEW'), hasLength(1));
    final full = Completer<JsonMap>();
    signal.replies['GET_ROOM'] = (_) => full.future;
    signal.push('ROOM_STATE', {
      'delta': {'revision': 8, 'locked': false},
    });
    signal.push('PARTICIPANT_STATE', {
      'delta': {'revision': 9, 'member': person('guest')},
    });
    full.complete({'room': snapshot(9)});
    await Future<void>.delayed(Duration.zero);
    expect(signal.sent('GET_ROOM'), hasLength(1));
    expect(app.room!['revision'], 9);
    expect(app.host, true);
    expect(signal.sent('GET_ADMISSION_VIEW'), hasLength(2));
  });

  testWidgets('Assistant questions are private and do not replay', (tester) async {
    await tester.binding.setSurfaceSize(const Size(390, 760));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await app.joinRoom('code', 'pin');
    await tester.pumpWidget(MeetingApp(controller: app));
    final request = {...chat(1001), 'userId': 2, 'content': 'Khi nào demo?'};
    signal.push('CHAT_MESSAGE', request);
    signal.push('CHAT_MESSAGE', request);
    signal.push('CHAT_MESSAGE', {...request, 'id': 1002, 'userId': 1});
    await tester.pump();
    expect(app.assistant.questions.keys, [1001]);
    await tap(tester, '?  1');
    await tap(tester, 'Đã trả lời');
    await tap(tester, 'Đóng');
    signal.push('CHAT_MESSAGE', request);
    await tester.pump();
    expect(app.assistant.questions, isEmpty);
    expect(app.messages.where((m) => m['id'] == 1001), hasLength(1));
    expect(signal.sent('CHAT_SEND'), isEmpty);
    signal.push('CHAT_MESSAGE', {...request, 'id': 1003});
    await tester.pump();
    await tap(tester, '?  1');
    await tap(tester, 'Không quan tâm ▾');
    await tap(tester, 'Ẩn trong 5 phút');
    expect(app.assistant.quiet, isTrue);
    await tester.pumpWidget(const SizedBox());
    app.dispose();
  });

  test(
    'Chat counts only other users and ignores duplicate live delivery',
    () async {
      await app.joinRoom('code', 'pin');
      signal.push('CHAT_MESSAGE', {...chat(1001), 'userId': 1});
      expect(app.unreadChat, 0);
      for (var i = 0; i < 2; i++) {
        signal.push('CHAT_MESSAGE', {...chat(1002), 'userId': 2});
      }
      await Future<void>.delayed(Duration.zero);
      expect(app.unreadChat, 1);
      expect(app.incomingChat?['id'], 1002);
      app.readChat();
      expect(app.unreadChat, 0);
      expect(app.incomingChat, isNull);
    },
  );
  test(
    'Chat merges live arrivals with pages, send echoes and timeout receipts',
    () async {
      final firstPage = Completer<JsonMap>();
      signal.replies['CHAT_HISTORY'] = (_) => firstPage.future;
      final joining = app.joinRoom('code', 'pin');
      await Future<void>.delayed(Duration.zero);
      signal.push('CHAT_MESSAGE', chat(101));
      firstPage.complete({
        'messages': [for (var i = 51; i <= 100; i++) chat(i)],
      });
      await joining;
      expect(app.messages.last['id'], 101);
      final older = Completer<JsonMap>();
      signal.replies['CHAT_HISTORY'] = (body) {
        expect(body['beforeId'], 51);
        return older.future;
      };
      app.loadOlderMessages();
      app.loadOlderMessages();
      signal.push('CHAT_MESSAGE', chat(102));
      signal.replies['CHAT_SEND'] = (_) {
        signal.push('CHAT_MESSAGE', chat(103));
        return {'id': 103};
      };
      await app.sendChat('from self');
      signal.replies['CHAT_SEND'] = (_) =>
          throw const MeetingException('REQUEST_TIMEOUT');
      signal.replies['CHAT_STATUS'] = (_) => {
        'messages': [
          {'id': 104},
        ],
      };
      await app.sendChat('receipt');
      older.complete({
        'messages': [chat(50)],
      });
      await Future<void>.delayed(Duration.zero);
      expect(app.messages.map((m) => m['id']), [
        for (var i = 50; i <= 104; i++) i,
      ]);
      expect(app.messages.last['content'], 'receipt');
      expect(signal.sent('CHAT_HISTORY'), hasLength(2));
      expect(app.hasOlderMessages, false);
    },
  );

  test('Board opens on demand, replays live chunks over a snapshot and merges own edits', () async {
    await app.joinRoom('code', 'pin');
    expect(signal.sent('JOIN_ROOM').single['watchBoard'], false);
    expect(signal.sent('INTERACTION_SYNC').single['includeBoard'], false);
    signal.push('WB_CHANGED', {'boardRevision': 5});
    expect(app.strokes, isEmpty);
    final board = Completer<JsonMap>();
    signal.replies['INTERACTION_SYNC'] = (_) => board.future;
    final opening = app.setBoardOpen(true);
    signal.push('WB_CURSOR', {'participantId': 'peer', 'x': .25, 'y': .75});
    await Future<void>.delayed(Duration.zero);
    expect(app.boardCursor.value?['x'], .25);
    expect(app.strokes, isEmpty);
    app.roomForeground = false;
    signal.push('WB_CURSOR', {'participantId': 'peer', 'x': .8, 'y': .75});
    await Future<void>.delayed(Duration.zero);
    expect(app.boardCursor.value?['x'], .25);
    app.roomForeground = true;
    final chunk = {
      'id': 'p',
      'kind': 'PEN',
      'pts': [.1, .2],
    };
    signal.push('WB_STROKE', {...chunk, 'boardRevision': 6});
    board.complete({
      'boardRevision': 5,
      'strokes': [chunk],
      'done': true,
    });
    await opening;
    signal.push('WB_STROKE', {...chunk, 'boardRevision': 6});
    expect(app.strokes.single['pts'], [.1, .2, .1, .2]);
    final ack = Completer<JsonMap>();
    signal.replies['WB_STROKE'] = (_) => ack.future;
    final drawing = app.boardAction('WB_STROKE', {
      'id': 'text',
      'pts': [0, 0],
    });
    signal.push('WB_TEXT_UPDATED', {
      'boardRevision': 8,
      'id': 'text',
      'text': 'updated',
      'x': .2,
      'y': .3,
    });
    ack.complete({'boardRevision': 7, 'id': 'text', 'kind': 'TEXT'});
    await drawing;
    expect(app.strokes.last['pts'], [.2, .3]);
    signal.push('WB_CLEARED', {'layer': 'screen'});
    expect(app.strokes, hasLength(2));
    signal.push('WB_UNDONE', {'boardRevision': 9, 'id': 'text'});
    expect(app.strokes.single['id'], 'p');
    signal.push('WB_CLEARED', {'boardRevision': 10});
    expect(app.strokes, isEmpty);
    expect(signal.sent('INTERACTION_SYNC'), hasLength(2));
    await app.setBoardOpen(false);
    signal.push('WB_CHANGED', {'boardRevision': 11});
    expect(signal.sent('INTERACTION_SYNC').last['includeBoard'], false);
    signal.replies['INTERACTION_SYNC'] = (_) => {
      'boardRevision': 11,
      'done': true,
      'strokes': [chunk],
    };
    await app.setBoardOpen(true);
    expect(app.strokes.single['id'], 'p');
    expect(signal.sent('INTERACTION_SYNC'), hasLength(4));
  });

  test('Board discards pages from different revisions and ignores a response after closing', () async {
    await app.joinRoom('code', 'pin');
    var page = 0;
    signal.replies['INTERACTION_SYNC'] = (request) {
      page++;
      return {
        'boardRevision': page == 1 ? 1 : 2,
        'done': page != 1,
        'next': 1,
        'strokes': [
          {'id': 'page-$page'},
        ],
      };
    };
    await app.setBoardOpen(true);
    expect(page, 3);
    expect(app.strokes.single['id'], 'page-3');
    final late = Completer<JsonMap>();
    signal.replies['INTERACTION_SYNC'] = (request) =>
        request['includeBoard'] == false ? <String, dynamic>{} : late.future;
    signal.push('WB_CHANGED', {'boardRevision': 4});
    await app.setBoardOpen(false);
    late.complete({
      'boardRevision': 4,
      'done': true,
      'strokes': [
        {'id': 'late'},
      ],
    });
    await Future<void>.delayed(Duration.zero);
    expect(app.strokes, isEmpty);
  });

  JsonMap game(int revision, {int session = 1, String? kind, int age = 0}) {
    final now = DateTime.now().millisecondsSinceEpoch + 40000;
    return {
      'revision': revision,
      'session': session,
      'serverTime': now,
      'kind': kind,
      'startsAt': now - age,
      'seconds': 5,
      'winner': 1,
      'players': <JsonMap>[
        if (kind != null) ...[
          {'participantId': 'self', 'name': 'Lan'},
          {'participantId': 'guest', 'name': 'An'},
        ],
      ],
    };
  }

  testWidgets(
    'Only the viewing member switches to the game, with no media requests',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(1200, 800));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      Future<void> tapGame() async {
        final reveal = find.byKey(const ValueKey('meeting-footer-reveal'));
        if (reveal.evaluate().isNotEmpty) {
          await tester.tap(reveal);
          await tester.pumpAndSettle();
        }
        await tester.tap(find.byKey(const ValueKey('meeting-game')));
      }

      await app.joinRoom('code', 'pin');
      app.room!['hostParticipantId'] = 'guest';
      await tester.pumpWidget(MeetingApp(controller: app));
      expect(find.byTooltip('Mini game'), findsNothing);
      final count = signal.calls.length;
      signal.push('GAME_CHANGED', game(1));
      await tester.pump();
      expect(find.byTooltip('Mini game'), findsOneWidget);
      expect(find.textContaining('đang chuẩn bị'), findsNothing);
      await tapGame();
      await tester.pump();
      expect(find.textContaining('đang chuẩn bị'), findsOneWidget);
      expect(find.text('Bắt đầu'), findsNothing);
      for (final entry in ['WHEEL', 'DUCKS', 'ROULETTE'].indexed) {
        signal.push(
          'GAME_CHANGED',
          game(2 + entry.$1, kind: entry.$2, age: 3200),
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 500));
        expect(find.textContaining('Chiến thắng'), findsNothing);
        await tester.pump(const Duration(seconds: 2));
        expect(find.textContaining('#2  An'), findsOneWidget);
        expect(find.text('Ván mới'), findsNothing);
      }
      await tapGame();
      await tester.pump();
      expect(find.textContaining('Chiến thắng'), findsNothing);
      signal.push('GAME_CHANGED', game(5, session: 0));
      signal.push('GAME_CHANGED', game(2, kind: 'DUCKS'));
      await tester.pump();
      expect(find.byTooltip('Mini game'), findsNothing);
      expect(signal.calls.length, count);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Late join gets the result via sync and a reopened game requires another click',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(1200, 800));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      Future<void> tapGame() async {
        final reveal = find.byKey(const ValueKey('meeting-footer-reveal'));
        if (reveal.evaluate().isNotEmpty) {
          await tester.tap(reveal);
          await tester.pumpAndSettle();
        }
        await tester.tap(find.byKey(const ValueKey('meeting-game')));
      }

      signal.replies['INTERACTION_SYNC'] = (_) => {
        'hands': <String>[],
        'wb': {'open': true},
        'game': game(2, kind: 'ROULETTE', age: 6200),
      };
      await app.joinRoom('code', 'pin');
      app.room!['hostParticipantId'] = 'guest';
      await tester.pumpWidget(MeetingApp(controller: app));
      await tapGame();
      await tester.pumpAndSettle();
      expect(find.textContaining('#2  An'), findsOneWidget);
      signal.push('GAME_CHANGED', game(3, session: 0));
      await tester.pump();
      expect(find.textContaining('Chiến thắng'), findsNothing);
      signal.push('GAME_CHANGED', game(4, session: 4));
      await tester.pump();
      expect(find.byTooltip('Mini game'), findsOneWidget);
      expect(find.textContaining('đang chuẩn bị'), findsNothing);
      await tapGame();
      await tester.pump();
      await app.logout();
      await tester.pump();
      expect(app.game, isNull);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Host selects members, names and duration without editing the meeting roster',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(1200, 800));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      Future<void> tapGame() async {
        final reveal = find.byKey(const ValueKey('meeting-footer-reveal'));
        if (reveal.evaluate().isNotEmpty) {
          await tester.tap(reveal);
          await tester.pumpAndSettle();
        }
        await tester.tap(find.byKey(const ValueKey('meeting-game')));
      }

      await app.joinRoom('code', 'pin');
      app.room!['participants'] = [
        person('self'),
        person('guest'),
        person('other'),
      ];
      final opening = Completer<JsonMap>();
      signal.replies['GAME_OPEN'] = (_) => opening.future;
      signal.replies['GAME_START'] = (_) => game(2, kind: 'WHEEL', age: 6000);
      signal.replies['GAME_CLOSE'] = (_) => game(3, session: 0);
      await tester.pumpWidget(MeetingApp(controller: app));
      await tapGame();
      await tester.pump();
      expect(
        app.busy,
        isFalse,
        reason: 'Game commands must not disable the call controls',
      );
      await tapGame();
      expect(signal.sent('GAME_OPEN'), hasLength(1));
      opening.complete(game(1));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Bỏ chọn'));
      await tester.pump();
      expect(find.textContaining('ít nhất 2'), findsOneWidget);
      await tester.tap(find.text('Chọn tất cả'));
      await tester.pump();
      await tester.enterText(
        find.byKey(const ValueKey('game-name-guest')),
        'An',
      );
      await tester.enterText(find.byKey(const ValueKey('game-seconds')), '61');
      await tester.pump();
      expect(find.textContaining('1 đến 60'), findsOneWidget);
      await tester.enterText(find.byKey(const ValueKey('game-seconds')), '9');
      await tester.pump();
      await tester.ensureVisible(find.text('Bắt đầu'));
      await tester.tap(find.text('Bắt đầu'));
      await tester.pumpAndSettle();
      final body = signal.sent('GAME_START').single;
      expect(body['revision'], 1);
      expect(body['seconds'], 9);
      expect((body['players'] as List)[1]['name'], 'An');
      expect(app.participants[1]['displayName'], 'guest');
      expect(find.textContaining('#2  An'), findsOneWidget);
      await tester.tap(find.text('Ván mới'));
      await tester.pumpAndSettle();
      expect(find.text('Thiết lập ván chơi'), findsOneWidget);
      await tester.tap(find.text('Đóng cho cả phòng'));
      await tester.pumpAndSettle();
      expect(app.gameSession, 0);
      expect(find.byTooltip('Về cuộc họp'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Compact rails center participants without manual layout or document tools',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(1200, 800));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await app.joinRoom('code', 'pin');
      await tester.pumpWidget(MeetingApp(controller: app));
      for (final layout in ['CLASSROOM', 'WEBINAR', 'MEETING']) {
        app.room!['roomType'] = layout;
        signal.push('MEETING_STAGE', {
          'revision': 50,
          'primary': 'self',
          'order': ['self', 'guest'],
        });
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(find.byKey(const ValueKey('meeting-recording')), findsNothing);
        final selector = find.byKey(const ValueKey('meeting-layout'));
        expect(selector, findsNothing);
        expect(find.byTooltip('Tài liệu'), findsNothing);
        final thumbnail = find.byKey(const ValueKey('thumbnail-guest'));
        if (layout == 'MEETING') {
          expect(media.focus, 'self');
          expect(media.visible, {'self', 'guest'});
          continue;
        }
        expect(tester.getSize(thumbnail), const Size(160, 100));
        final strip = find.byKey(
          ValueKey(
            layout == 'WEBINAR'
                ? 'meeting-horizontal-strip'
                : 'meeting-side-strip',
          ),
        );
        final center = tester.getCenter(strip);
        if (layout == 'WEBINAR') {
          expect(tester.getCenter(thumbnail).dy, lessThan(400));
          expect(tester.getCenter(thumbnail).dx, closeTo(center.dx, .1));
        } else {
          expect(tester.getCenter(thumbnail).dy, closeTo(center.dy, .1));
        }
      }
      expect(find.text('Chú thích'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Scrolling to the oldest visible chat requests the preceding page',
    (tester) async {
      tester.view.physicalSize = const Size(1280, 800);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      signal.replies['CHAT_HISTORY'] = (body) => {
        'messages': body['beforeId'] == null
            ? [for (var i = 51; i <= 100; i++) chat(i)]
            : [chat(50)],
      };
      await app.joinRoom('code', 'pin');
      await tester.pumpWidget(MeetingApp(controller: app));
      await tester.tap(find.byTooltip('Trong cuộc họp'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Chat'));
      await tester.pumpAndSettle();
      expect(find.text('chat 100'), findsOneWidget);
      expect(signal.sent('CHAT_HISTORY'), hasLength(1));
      final list = find.byType(ListView);
      await tester.drag(list, const Offset(0, 6000));
      await tester.pumpAndSettle();
      expect(signal.sent('CHAT_HISTORY').last['beforeId'], 51);
      expect(app.messages.first['id'], 50);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Media retries a failed watch, idles on success and registers again on reconnect',
    (tester) async {
      signal.replies['MEDIA_WATCH'] = (_) =>
          throw const MeetingException('SERVER_BUSY');
      await app.joinRoom('code', 'pin');
      signal.replies.remove('MEDIA_WATCH');
      await tester.pump(const Duration(seconds: 1));
      expect(signal.sent('MEDIA_WATCH'), hasLength(2));
      signal.push('MEDIA_SOURCES', signal.sources(10, 'new'));
      signal.push('MEDIA_SOURCES', signal.sources(9, 'old'));
      signal.push('MEDIA_SOURCES', {...signal.sources(11), 'generation': 0});
      await tester.pump(const Duration(seconds: 40));
      expect(signal.sent('MEDIA_WATCH'), hasLength(2));
      expect(media.received.map((s) => s['VIDEO']['guest']), ['cam', 'new']);
      signal.connected = false;
      signal.onDisconnected!();
      await tester.pump();
      await tester.pump(const Duration(seconds: 1));
      expect(signal.sent('RESUME_ROOM'), hasLength(1));
      expect(signal.sent('MEDIA_WATCH'), hasLength(3));
      expect(media.received.last['VIDEO']['guest'], 'cam');
      await tester.pump(const Duration(seconds: 40));
      expect(signal.sent('MEDIA_WATCH'), hasLength(3));
    },
  );
}
