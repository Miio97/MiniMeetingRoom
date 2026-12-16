import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';

extension WorkspacePump on WidgetTester {
  // The online indicator keeps animating behind menus and dialogs.
  Future<void> pumpWorkspace() async {
    await pump();
    if (find.byKey(const ValueKey('lobby-hero')).evaluate().isEmpty) {
      await pumpAndSettle();
      return;
    }
    for (var i = 0; i < 20 && binding.hasScheduledFrame; i++) {
      await pump(const Duration(milliseconds: 100));
    }
  }
}
