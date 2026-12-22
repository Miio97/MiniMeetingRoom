import 'package:material_ui/material_ui.dart';

import 'core/api_client.dart';
import 'state/app_controller.dart';
import 'platform/platform.dart';
import 'ui/meeting_app.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  const configured = String.fromEnvironment('API_BASE_URL');
  final base = configured.isNotEmpty
      ? Uri.parse(configured)
      : Uri.base.scheme == 'https'
      ? Uri.parse(Uri.base.origin)
      : Uri.parse('https://localhost:9443');
  final controller = AppController(ApiClient(base));
  final request = takeRoomLaunch();
  controller.openRoomTab = openBrowserRoom;
  bindBrowserRoom(controller.focusRoom);
  String? lastCode;
  controller.addListener(() {
    final code = controller.room?['joinCode'] as String?;
    if (code != lastCode) {
      lastCode = code;
      setRoomTabName(code);
    }
  });
  runApp(MeetingApp(controller: controller));
  await controller.perform(controller.initialize);
  if (request != null && controller.error == null) {
    await controller.perform(() => controller.enterRoom(request));
    if (controller.room == null && !controller.waiting) setRoomTabName(null);
  }
}
