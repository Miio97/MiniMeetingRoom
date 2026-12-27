import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:minimeeting_web/state/app_controller.dart';

void main() {
  test('Vietnamese speech examples shared with Desktop', () {
    for (final row in File('test/voice_cases.txt').readAsLinesSync()) {
      final fields = row.split('|');
      final actual = fields[0] == 'name'
          ? spokenName(fields[3], fields[2])
          : spokenShare(fields[3], fields[0] == 'own');
      expect(actual, fields[1] == '1', reason: row);
    }
  });

  test('Vietnamese names, questions, and sharing intent', () {
    expect(assistantName('Khoa ơi', 'An, Khóa'), isTrue);
    expect(assistantName('khoang hành lý', 'an,khoa'), isFalse);
    expect(assistantQuestion('Khi nào họp lại'), isTrue);
    expect(assistantQuestion('Link https://example.org/?a=1'), isFalse);
    expect(
      assistantShare('Các bạn có thấy màn hình của mình không', true),
      isTrue,
    );
    expect(assistantShare('Chưa thấy màn hình', false), isTrue);
    expect(assistantShare('Mình đang chia sẻ màn hình', false), isFalse);
    expect(assistantShare('Khoa share screen đi', false), isTrue);
    expect(assistantShare('Chưa thấy màn hình', true), isFalse);
  });

  test('continuous absence, cancellation and gaps', () {
    final v = AssistantVision();
    String? frame(int second) => v.observe(
      second * 1000,
      face: false,
      palm: false,
      seconds: 10,
      gestures: false,
      up: false,
    );
    for (final second in [0, 1, 2, 12, 13, 14, 15, 16, 17]) {
      expect(frame(second), isNull);
    }
    expect(v.countdown(17000, 10), 5);
    v.keep();
    for (var second = 18; second < 28; second++) {
      expect(frame(second), isNull);
    }
    expect(frame(28), 'stop');
  });

  test('gesture release must be continuous, never lower manual hand', () {
    final v = AssistantVision();
    String? frame(int second, bool palm, bool up) => v.observe(
      second * 1000,
      face: true,
      palm: palm,
      seconds: 10,
      gestures: true,
      up: up,
    );
    expect(frame(0, true, false), isNull);
    expect(frame(1, true, false), 'raise');
    for (var t = 2; t <= 6; t++) {
      expect(frame(t, false, true), isNull);
    }
    expect(frame(7, true, true), isNull);
    for (var t = 8; t <= 12; t++) {
      expect(frame(t, false, true), isNull);
    }
    expect(frame(13, false, true), 'lower');
    v.manual();
    for (var t = 14; t <= 21; t++) {
      expect(frame(t, false, true), isNull);
    }
  });
}
