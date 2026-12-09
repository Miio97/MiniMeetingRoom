import 'dart:convert';

import '../core/api_client.dart';
import '../platform/platform.dart';

class LobbyCache {
  final String scope;
  LobbyCache(Uri server, Object account)
    : scope = jsonEncode([server.origin, account]);
  Future<JsonMap?> read(String key, Duration ttl) async {
    try {
      final raw = await diskCache('$scope/$key');
      if (raw == null) return null;
      final record = jsonDecode(raw) as JsonMap;
      final age =
          DateTime.now().millisecondsSinceEpoch - (record['time'] as int);
      if (age < 0 || age >= ttl.inMilliseconds) return null;
      return record['data'] as JsonMap?;
    } catch (_) {
      return null;
    }
  }

  Future<void> save(String key, JsonMap? value) async {
    try {
      await diskCache(
        '$scope/$key',
        jsonEncode({
          'time': DateTime.now().millisecondsSinceEpoch,
          'data': value,
        }),
      );
    } catch (_) {
      /* Private browsing or a full disk still permits online use. */
    }
  }
}
