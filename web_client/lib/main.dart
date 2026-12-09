import 'package:material_ui/material_ui.dart';

import 'core/api_client.dart';
import 'state/app_controller.dart';
import 'ui/meeting_app.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  const configured = String.fromEnvironment('API_BASE_URL');
  final base = configured.isNotEmpty
      ? Uri.parse(configured)
      : Uri.base.scheme == 'https'
      ? Uri.parse(Uri.base.origin)
      : Uri.parse('https://localhost:9443');
  final controller = AppController(ApiClient(base));
  runApp(MeetingApp(controller: controller));
  controller.perform(controller.initialize);
}
