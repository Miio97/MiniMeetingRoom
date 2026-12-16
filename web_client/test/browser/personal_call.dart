// Headless integration entry point. Uses Chromium synthetic devices and the isolated test server.
import 'dart:async';
import 'dart:convert';
import 'dart:js_interop';

import 'package:http/http.dart' as http;
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/platform/platform_web.dart';
import 'package:minimeeting_web/signaling/signaling_client.dart';
import 'package:web/web.dart' as web;

class _LocalIce extends ApiClient {
  final SignalingClient signal;
  _LocalIce(this.signal) : super(Uri.base);
  @override
  Future<JsonMap> request(
    String path, {
    JsonMap? body,
    String? requestId,
  }) async => signal.request('ICE_CONFIG', {});
}

Future<void> report(String result) async {
  await http.post(Uri.base.resolve('/result'), body: result);
}

Future<void> main() async {
  try {
    final settings = Uri.base.queryParameters;
    final signal = SignalingClient();
    final media = BrowserMedia(signal, _LocalIce(signal));
    await signal.connect(
      Uri.parse('wss://localhost:${settings['port']}/signaling'),
      settings['user']! * 43,
    );
    signal.roomId = settings['room'];
    final joined = await signal.request('JOIN_ROOM', {
      'joinCode': settings['code'],
      'pin': '',
      'watchBoard': false,
      'boardViewVersion': 0,
    });
    final info = joined['join']['room'];
    if (info['roomType'] != 'PERSONAL') throw StateError('Missing room type');
    media.personalRoom(true, true, false);
    var version = -1;
    void sources(JsonMap body) {
      if (body['revision'] <= version) return;
      version = body['revision'];
      media.sourcePolicy(body);
      unawaited(media.reconcile(body['sources']));
    }

    signal.events.listen((e) async {
      final type = e['type'] as String;
      if (type.startsWith('DIRECT_')) await media.directEvent(type, e['body']);
      if (type == 'DIRECT_TURN') await report('TURN');
      if (type == 'MEDIA_SOURCES') sources(e['body']);
    });
    sources(await signal.request('MEDIA_WATCH', {}));
    await media.toggle('VIDEO');
    await media.toggle('AUDIO');
    final seen = <String>{};
    for (int i = 0; i < 350; i++) {
      for (final feed in media.feeds.where((f) => !f.local)) {
        final stream = feed.stream as web.MediaStream;
        final id = feed.kind + stream.id;
        if (!seen.add(id)) continue;
        final element = web.HTMLVideoElement()
          ..muted = true
          ..autoplay = true
          ..srcObject = stream;
        web.document.body!.appendChild(element);
        element.onplaying = ((web.Event event) {
          unawaited(report('playing ${feed.kind}'));
        }).toJS;
      }
      await Future<void>.delayed(const Duration(milliseconds: 100));
    }
  } catch (failure, stack) {
    await report(
      jsonEncode({'failure': failure.toString(), 'stack': stack.toString()}),
    );
  }
}
