import 'package:flutter_test/flutter_test.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/signaling/signaling_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';

class InteractionSignal extends SignalingClient {
  final calls = <String>[];
  int syncCalls = 0;
  bool conflict = false;
  @override
  Future<JsonMap> request(
    String type,
    JsonMap body, {
    String? id,
    String? inRoom,
  }) async {
    calls.add(type);
    if (type == 'DOC_SAVE') {
      return {...body, 'accepted': !conflict, 'revision': conflict ? 3 : 2};
    }
    if (type == 'INTERACTION_SYNC') {
      if (body['includeBoard'] == false) {
        return {
          'hands': ['self'],
          'wb': {
            'open': false,
            'editors': ['self'],
          },
        };
      }
      expect(body['boardOnly'], true);
      syncCalls++;
      return {
        'boardRevision': 1,
        'strokes': [
          {
            'id': 'stroke-$syncCalls',
            'pts': [0.1, 0.2],
          },
        ],
        'next': 1,
        'done': body['after'] == 1,
      };
    }
    return {};
  }
}

void main() {
  late InteractionSignal signal;
  late AppController app;
  setUp(() {
    signal = InteractionSignal()..roomId = 'room';
    app =
        AppController(
            ApiClient(Uri.parse('https://meeting.test')),
            signaling: signal,
          )
          ..self = 'self'
          ..room = {
            'roomId': 'room',
            'hostParticipantId': 'host',
            'participants': [],
          };
  });
  tearDown(() => app.dispose());
  test(
    'Board sync combines pages and applies drawing permissions and hands',
    () async {
      await app.syncInteractions();
      expect(signal.syncCalls, 0);
      expect(app.strokes, isEmpty);
      await app.setBoardOpen(true);
      expect(app.strokes.map((s) => s['id']), ['stroke-1', 'stroke-2']);
      expect(app.raisedHands, ['self']);
      expect(app.canDraw, isTrue);
      app.self = 'viewer';
      expect(app.canDraw, isFalse);
    },
  );
  test(
    'Document conflict retains the server revision and reports a conflict',
    () async {
      signal.conflict = true;
      await expectLater(
        app.saveDocument('Draft', 'My notes', 1),
        throwsA(
          isA<MeetingException>().having(
            (e) => e.code,
            'code',
            'DOCUMENT_CONFLICT',
          ),
        ),
      );
      expect(app.document['revision'], 3);
    },
  );
  testWidgets(
    'Autosave batches notes, keeps conflicting draft and stops on discard',
    (tester) async {
      app.editNotes('A', 'one', 1);
      await tester.pump(const Duration(milliseconds: 500));
      app.editNotes('A', '- [x] two', 1);
      await tester.pump(const Duration(milliseconds: 800));
      expect(signal.calls, isEmpty);
      await tester.pump(const Duration(milliseconds: 101));
      expect(signal.calls, ['DOC_SAVE']);
      expect(app.documentDraft, isNull);
      expect(app.document['text'], '- [x] two');
      signal.conflict = true;
      app.editNotes('A', 'draft', 2);
      await tester.pump(const Duration(seconds: 1));
      expect(app.noteConflict, isTrue);
      expect(app.documentDraft?['text'], 'draft');
      app.discardNotes();
      expect(app.noteConflict, isFalse);
      expect(app.documentDraft, isNull);
    },
  );
  test(
    'Reactions go through signaling and provide immediate feedback',
    () async {
      await app.sendReaction('CLAP');
      expect(signal.calls, ['REACTION_SEND']);
      expect(app.reaction, contains('👏'));
    },
  );
}
