import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:web_socket_channel/web_socket_channel.dart';

import '../core/api_client.dart';

String newId() {
  final random = Random.secure();
  final bytes = List<int>.generate(16, (_) => random.nextInt(256));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  final h = bytes.map((e) => e.toRadixString(16).padLeft(2, '0')).join();
  return '${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}';
}

class SignalingClient {
  final StreamController<JsonMap> _events = StreamController.broadcast();
  final Map<String, Completer<JsonMap>> _pending = {};
  Stream<JsonMap> get events => _events.stream;
  WebSocketChannel? _channel;
  StreamSubscription<dynamic>? _subscription;
  JsonMap? _welcome;
  int? get serverGeneration => _welcome?['generation'] as int?;
  String get effectCatalog => jsonEncode(_welcome?['body']?['effectCatalog']);
  Completer<void>? _welcomed;
  Timer? _heartbeat;
  int _generation = 0;
  bool _hasConnected = false;
  bool connected = false;
  String? roomId;
  bool serverFiles = false, rtcFiles = false, fileBackup = false;
  void Function()? onDisconnected;

  Future<void> connect(Uri uri, String token) async {
    await disconnect();
    final generation = ++_generation;
    final channel = WebSocketChannel.connect(uri);
    _channel = channel;
    _welcomed = Completer<void>();
    try {
      await channel.ready.timeout(const Duration(seconds: 12));
      _subscription = channel.stream.listen(
        (dynamic data) {
          if (generation != _generation) return;
          try {
            final message = jsonDecode(data as String) as JsonMap;
            if (message['version'] != 1) {
              throw const MeetingException('PROTOCOL_VERSION');
            }
            if (_welcome == null && message['type'] == 'SERVER_WELCOME') {
              _welcome = message;
              final body = message['body'] as JsonMap;
              rtcFiles = body['rtcFiles'] == true;
              serverFiles = body['serverFiles'] == true;
              fileBackup = serverFiles && body['fileBackup'] == true;
              _welcomed?.complete();
              return;
            }
            if (message['serverEpoch'] != _welcome?['serverEpoch'] ||
                message['connectionId'] != _welcome?['connectionId'] ||
                message['generation'] != _welcome?['generation']) {
              return;
            }
            final pending = _pending.remove(message['requestId']);
            if (pending != null) {
              if (message['type'] == 'ERROR') {
                pending.completeError(
                  MeetingException(
                    (message['body'] as JsonMap)['code'] as String,
                  ),
                );
              } else {
                pending.complete(message['body'] as JsonMap);
              }
            } else {
              _events.add(message);
            }
          } catch (_) {
            _lost(generation);
          }
        },
        onError: (Object _) => _lost(generation),
        onDone: () => _lost(generation),
      );
      await _welcomed!.future.timeout(const Duration(seconds: 12));
      await request('AUTHENTICATE', {'token': token, 'maxFrameBytes': 131072});
      connected = true;
      if (_hasConnected) {
        _events.add({'type': 'EFFECTS_CHANGED', 'body': <String, dynamic>{}});
      }
      _hasConnected = true;
      _heartbeat = Timer.periodic(const Duration(seconds: 7), (_) {
        request('HEARTBEAT', {}).catchError((Object _) {
          _lost(generation);
          return <String, dynamic>{};
        });
      });
    } catch (_) {
      await disconnect().catchError((Object _) {});
      rethrow;
    }
  }

  Future<JsonMap> request(
    String type,
    JsonMap body, {
    String? id,
    String? inRoom,
  }) async {
    if (_channel == null || _welcome == null) {
      throw const MeetingException('CONNECTION_CLOSED');
    }
    if (_pending.length >= 12) throw const MeetingException('SERVER_BUSY');
    final requestId = id ?? newId();
    final completer = Completer<JsonMap>();
    _pending[requestId] = completer;
    _channel!.sink.add(
      jsonEncode({
        'version': 1,
        'type': type,
        'requestId': requestId,
        'serverEpoch': _welcome!['serverEpoch'],
        'connectionId': _welcome!['connectionId'],
        'generation': _welcome!['generation'],
        'roomId': inRoom ?? roomId,
        'body': body,
      }),
    );
    try {
      return await completer.future.timeout(
        const Duration(seconds: 18),
        onTimeout: () => throw const MeetingException('REQUEST_TIMEOUT'),
      );
    } finally {
      _pending.remove(requestId);
    }
  }

  void _lost(int generation) {
    if (generation != _generation) return;
    _generation++;
    connected = false;
    _heartbeat?.cancel();
    if (!(_welcomed?.isCompleted ?? true)) {
      _welcomed?.completeError(const MeetingException('CONNECTION_CLOSED'));
    }
    for (final pending in _pending.values) {
      pending.completeError(const MeetingException('CONNECTION_CLOSED'));
    }
    _pending.clear();
    _channel?.sink.close();
    onDisconnected?.call();
  }

  Future<void> disconnect() async {
    _generation++;
    connected = false;
    _heartbeat?.cancel();
    for (final pending in _pending.values) {
      pending.completeError(const MeetingException('CONNECTION_CLOSED'));
    }
    _pending.clear();
    await _subscription?.cancel();
    await _channel?.sink.close();
    _subscription = null;
    _channel = null;
    _welcome = null;
  }

  Future<void> dispose() async {
    await disconnect();
    await _events.close();
  }
}
