import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';
import 'package:minimeeting_web/ui/meeting_app.dart';

void main() {
  for (final size in [const Size(390, 844), const Size(1440, 900)]) {
    testWidgets('Account, lobby and meeting fit ${size.width}px', (
      tester,
    ) async {
      tester.view.physicalSize = size;
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final app = AppController(ApiClient(Uri.parse('https://localhost:9443')));
      await tester.pumpWidget(MeetingApp(controller: app));
      expect(find.text('Chào mừng bạn'), findsOneWidget);

      app.user = {'id': 1, 'username': 'tester', 'displayName': 'Tester'};
      await tester.pumpWidget(MeetingApp(controller: app));
      await tester.pump();
      expect(find.text('Xin chào, Tester'), findsOneWidget);
      expect(tester.takeException(), isNull);

      app.self = 'self';
      app.room = {
        'roomId': 'room',
        'name': 'Test room',
        'joinCode': 'MMR-TEST',
        'hostParticipantId': 'self',
        'locked': false,
        'participants': [
          {'participantId': 'self', 'displayName': 'Tester', 'role': 'HOST'},
        ],
      };
      await tester.pumpWidget(MeetingApp(controller: app));
      await tester.pump();
      expect(find.text('Test room'), findsOneWidget);
      expect(find.byTooltip('Rời phòng'), findsOneWidget);
      expect(tester.takeException(), isNull);

      await tester.pumpWidget(const SizedBox());
      app.dispose();
      await tester.pump();
    });
  }
}
