import 'dart:async';
import 'dart:convert';

import 'package:http/http.dart' as http;

import 'dart:js_interop';

import 'package:flutter/widgets.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/media/meeting_media.dart';
import 'package:minimeeting_web/platform/platform_web.dart' show mediaView;
import 'package:minimeeting_web/signaling/signaling_client.dart';
import 'package:minimeeting_web/state/app_controller.dart';
import 'package:web/web.dart' as web;

class _LocalIce extends ApiClient {
  _LocalIce() : super(Uri.base);
  @override
  Future<JsonMap> request(
    String path, {
    JsonMap? body,
    String? requestId,
  }) async {
    if (path != 'ice') throw StateError('Unexpected API request $path');
    return {'iceServers': []};
  }
}

class _CameraSignal extends SignalingClient {
  final web.MediaStream stream;
  final eventsController = StreamController<JsonMap>.broadcast();
  final calls = <String>[];
  final layers = <String>[];
  final sender = web.RTCPeerConnection();
  _CameraSignal(this.stream);
  @override
  Stream<JsonMap> get events => eventsController.stream;
  @override
  int get serverGeneration => 1;
  @override
  Future<JsonMap> request(
    String type,
    JsonMap body, {
    String? id,
    String? inRoom,
  }) async {
    calls.add(type);
    if (type == 'VIDEO_UNSUBSCRIBE') return {};
    if (type == 'VIDEO_LAYER') {
      layers.add(body['layer'] as String);
      if (layers.length == 1) throw const MeetingException('MEDIA_BUSY');
      return {};
    }
    if (type != 'VIDEO_SUBSCRIBE') throw StateError('Unexpected request $type');
    if (calls.length == 1) throw const MeetingException('MEDIA_BUSY');
    await sender
        .setRemoteDescription(
          web.RTCSessionDescriptionInit(
            type: 'offer',
            sdp: body['sdp'] as String,
          ),
        )
        .toDart;
    sender.addTrack(stream.getVideoTracks().toDart.single, stream);
    final answer = (await sender.createAnswer().toDart)!;
    await sender
        .setLocalDescription(
          web.RTCLocalSessionDescriptionInit(type: 'answer', sdp: answer.sdp),
        )
        .toDart;
    await _until(() => sender.iceGatheringState == 'complete');
    return {'sdp': sender.localDescription!.sdp};
  }
}

Future<void> _until(
  bool Function() done, [
  String step = 'ICE gathering',
]) async {
  final deadline = DateTime.now().add(const Duration(seconds: 15));
  while (!done() && DateTime.now().isBefore(deadline)) {
    await Future<void>.delayed(const Duration(milliseconds: 50));
  }
  if (!done()) throw TimeoutException('Not ready: $step');
}

// Run with flutter run -d chrome --target=test/browser/pushed_camera_check.dart.
Future<void> main() async {
  try {
    await checkPushedCamera();
    await checkVideoRebinding();
    await report(true, '');
    web.document.title = 'PASS';
    web.document.body!.textContent =
        'One camera push produced decoded video after a subscription retry.';
  } catch (error) {
    await report(false, error.toString());
    web.document.title = 'FAIL';
    web.document.body!.textContent = error.toString();
    rethrow;
  }
}

Future<void> checkPushedCamera() async {
  final canvas = web.HTMLCanvasElement()
    ..width = 160
    ..height = 90;
  final paint = canvas.getContext('2d') as web.CanvasRenderingContext2D;
  final camera = canvas.captureStream(15);
  final frames = Timer.periodic(const Duration(milliseconds: 65), (t) {
    paint.fillStyle = (t.tick.isEven ? 'red' : 'blue').toJS;
    paint.fillRect(0, 0, 160, 90);
  });
  final signal = _CameraSignal(camera)
    ..connected = true
    ..roomId = 'r';
  final app = AppController(_LocalIce(), signaling: signal)
    ..room = {'roomId': 'r'};
  runApp(
    Directionality(
      textDirection: TextDirection.ltr,
      child: ListenableBuilder(
        listenable: app.media,
        builder: (_, _) => app.media.feeds.isEmpty
            ? const SizedBox()
            : mediaView(app.media.feeds.single),
      ),
    ),
  );
  try {
    signal.eventsController.add({
      'type': 'MEDIA_SOURCES',
      'roomId': 'r',
      'body': {
        'snapshot': true,
        'generation': 1,
        'revision': 8,
        'sources': {
          'VIDEO': {'guest': 'camera'},
        },
      },
    });
    const selector = 'video[data-meeting-media="VIDEO-guest"]';
    await _until(
      () => web.document.querySelector(selector) != null,
      'video DOM',
    );
    final video = web.document.querySelector(selector) as web.HTMLVideoElement;
    video.muted = true;
    await video.play().toDart.timeout(const Duration(seconds: 10));
    await _until(
      () => video.videoWidth == 160 && video.currentTime > .1,
      'RTC decoded frames',
    );
    if (signal.calls.join(',') !=
        'VIDEO_SUBSCRIBE,VIDEO_UNSUBSCRIBE,VIDEO_SUBSCRIBE') {
      throw StateError('Unexpected signaling calls: ${signal.calls}');
    }
    app.media.visibleVideos({'guest'}, 'guest');
    await _until(
      () => signal.layers.length >= 2,
      'high layer retry: ${signal.calls} / ${signal.layers}',
    );
    if (signal.layers.take(2).any((layer) => layer != 'high')) {
      throw StateError('Main camera was not promoted/retried');
    }
    app.media.visibleVideos({'guest'}, null);
    await _until(() => signal.layers.last == 'low', 'floating low layer');
  } finally {
    runApp(const SizedBox());
    frames.cancel();
    app.dispose();
    signal.sender.close();
    for (final track in camera.getTracks().toDart) {
      track.stop();
    }
    await signal.eventsController.close();
  }
}

Future<void> report(bool passed, String error) async {
  if (Uri.base.queryParameters['report'] != 'true') return;
  await http.post(
    Uri.base.resolve('/result'),
    body: jsonEncode({'passed': passed, 'error': error}),
    headers: {'Content-Type': 'application/json'},
  );
}

Future<void> checkVideoRebinding() async {
  final canvases = [
    web.HTMLCanvasElement()
      ..width = 160
      ..height = 90,
    web.HTMLCanvasElement()
      ..width = 320
      ..height = 180,
  ];
  final streams = canvases.map((c) => c.captureStream(15)).toList();
  final repaint = Timer.periodic(const Duration(milliseconds: 60), (_) {
    for (var i = 0; i < canvases.length; i++) {
      final paint =
          canvases[i].getContext('2d') as web.CanvasRenderingContext2D;
      paint.fillStyle = (i == 0 ? 'red' : 'blue').toJS;
      paint.fillRect(0, 0, canvases[i].width, canvases[i].height);
    }
  });
  final feed = ValueNotifier(
    MediaFeed('host', 'host', 'VIDEO', streams[0], local: true),
  );
  runApp(
    Directionality(
      textDirection: TextDirection.ltr,
      child: ValueListenableBuilder<MediaFeed>(
        valueListenable: feed,
        builder: (_, current, _) => SizedBox(
          width: 400,
          height: 300,
          child: mediaView(current, key: const ValueKey('main-camera-video')),
        ),
      ),
    ),
  );
  try {
    await _until(
      () =>
          web.document.querySelector('video[data-meeting-media="host"]') !=
          null,
    );
    final video = web.document.querySelector(
      'video[data-meeting-media="host"]',
    ) as web.HTMLVideoElement;
    await _until(() => video.videoWidth == 160, 'first canvas decode');
    feed.value = MediaFeed(
      'speaker',
      'speaker',
      'VIDEO',
      streams[1],
      local: true,
    );
    await _until(
      () =>
          video.getAttribute('data-meeting-media') == 'speaker' &&
          video.videoWidth == 320,
      'new main canvas decode',
    );
  } finally {
    runApp(const SizedBox());
    repaint.cancel();
    feed.dispose();
    for (final stream in streams) {
      for (final track in stream.getTracks().toDart) {
        track.stop();
      }
    }
  }
}
