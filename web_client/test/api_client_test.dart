import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';

void main() {
  test('A slow config fetch does not block the sign-in form', () async {
    final response = Completer<http.Response>();
    final api = ApiClient(
      Uri.parse('https://cold-start.test'),
      client: MockClient((request) => response.future),
    );
    final app = AppController(api);
    addTearDown(app.dispose);
    final init = app.perform(app.initialize);
    await Future<void>.delayed(Duration.zero);
    final blocked = app.busy;
    response.completeError(TimeoutException('config'));
    await init;
    await Future<void>.delayed(Duration.zero);
    expect(blocked, isFalse);
    expect(app.error, isNull);
    expect(app.user, isNull);
    expect(app.config, isNull);
  });

  test(
    'Registration verification does not create a logged-in session',
    () async {
      final api = ApiClient(
        Uri.parse('https://meeting.test'),
        client: MockClient((request) async {
          return http.Response(
            jsonEncode({
              'success': true,
              'code': 'OK',
              'user': {
                'id': 1,
                'username': 'new-user',
                'displayName': 'New user',
              },
            }),
            200,
          );
        }),
      );
      final app = AppController(api);
      await app.account('VERIFY_REGISTRATION', {
        'email': 'new@example.test',
        'otp': '123456',
      });
      expect(app.user, isNull);
      expect(api.token, isNull);
      app.dispose();
    },
  );
  test('Session uses Authorization, API errors retain safe backend code', () async {
    final api = ApiClient(
      Uri.parse('https://meeting.test'),
      client: MockClient((request) async {
        expect(request.url.path, '/api/v1/rooms');
        expect(request.url.query, isEmpty);
        expect(request.headers['Authorization'], 'Bearer test-session');
        expect(request.headers['Idempotency-Key'], 'stable-operation');
        expect(jsonDecode(request.body)['name'], 'Weekly');
        return http.Response(
          '{"success":false,"code":"ROOM_FULL","message":"Phòng đã đủ người."}',
          400,
          headers: {'content-type': 'application/json; charset=utf-8'},
        );
      }),
    )..token = 'test-session';
    await expectLater(
      api.request(
        'rooms',
        body: {'name': 'Weekly'},
        requestId: 'stable-operation',
      ),
      throwsA(
        isA<MeetingException>().having((e) => e.code, 'code', 'ROOM_FULL'),
      ),
    );
    api.close();
  });
}
