import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:minimeeting_web/state/screen_ink.dart';

Map<String, dynamic> mark(int rev, [List<double> pts = const [.1, .2]]) => {
  'layer': 'screen',
  'screenRevision': rev,
  'id': 'stroke-1',
  'kind': 'PEN',
  'pts': pts,
};

void main() {
  test(
    'Screen ink stitches chunks, erases and handles clear independently',
    () {
      final ink = ScreenInk();
      addTearDown(ink.dispose);
      Future<Map<String, dynamic>> noSnapshot(_) async =>
          fail('unexpected sync');
      ink.event('SCREEN_ANNOTATION_STROKE', mark(1), noSnapshot);
      ink.event('SCREEN_ANNOTATION_STROKE', mark(2, [.3, .4]), noSnapshot);
      expect(ink.value.single['pts'], [.1, .2, .3, .4]);
      ink.event('SCREEN_ANNOTATION_UNDONE', mark(3), noSnapshot);
      expect(ink.value, isEmpty);
      ink.event('SCREEN_ANNOTATION_CLEARED', mark(7), noSnapshot);
      ink.event('SCREEN_ANNOTATION_STROKE', mark(6), noSnapshot);
      expect(ink.value, isEmpty);
      ink.event('WB_STROKE', {...mark(8), 'layer': 'board'}, noSnapshot);
      expect(ink.value, isEmpty);
    },
  );

  test('Late join pages snapshots and merges an incoming chunk', () async {
    final ink = ScreenInk();
    addTearDown(ink.dispose);
    final second = Completer<Map<String, dynamic>>();
    final synced = ink.sync((request) async {
      expect(request['screenOnly'], true);
      if (request['after'] == 0) {
        return {
          'screenRevision': 4,
          'strokes': [mark(4)],
          'done': false,
          'next': 1,
        };
      }
      expect(request['after'], 1);
      return second.future;
    });
    await Future<void>.delayed(Duration.zero);
    ink.event(
      'SCREEN_ANNOTATION_STROKE',
      mark(5, [.7, .8]),
      (_) async => fail('already loading'),
    );
    second.complete({'screenRevision': 4, 'strokes': [], 'done': true});
    await synced;
    expect(ink.value.single['pts'], [.1, .2, .7, .8]);
  });

  test(
    'Leaving a room discards a late reply; older servers are harmless',
    () async {
      final ink = ScreenInk();
      addTearDown(ink.dispose);
      final reply = Completer<Map<String, dynamic>>();
      final synced = ink.sync((_) => reply.future);
      ink.reset();
      reply.complete({
        'screenRevision': 1,
        'strokes': [mark(1)],
        'done': true,
      });
      await synced;
      expect(ink.value, isEmpty);
      await ink.sync((_) async => {'boardRevision': 0, 'strokes': []});
      expect(ink.value, isEmpty);
    },
  );
}
