import 'dart:async';
import 'dart:convert';
import 'dart:js_interop';
import 'dart:js_interop_unsafe';

import 'package:material_ui/material_ui.dart';
import 'package:http/http.dart' as http;
import 'package:web/web.dart' as web;
import 'package:minimeeting_web/platform/platform_web.dart' show gatherOffer;

// A release-built test entry point. No camera, microphone, account or database is used.
void main() => runApp(const MaterialApp(home: _InteropPage()));

class _InteropPage extends StatefulWidget {
  const _InteropPage();
  @override
  State<_InteropPage> createState() => _InteropState();
}

class _InteropState extends State<_InteropPage> {
  @override
  void initState() {
    super.initState();
    if (Uri.base.queryParameters['autorun'] == 'true') {
      WidgetsBinding.instance.addPostFrameCallback((_) => run());
    }
  }

  String status =
      'Kiểm chứng hình VP8 và thoại Opus hai chiều với JavaFX qua Pion bằng nguồn tổng hợp.';
  bool running = false;
  Future<void> run() async {
    setState(() {
      running = true;
      status = 'Đang thiết lập media…';
    });
    final base = Uri.base.origin;
    try {
      final counts = await runInterop(base);
      setState(
        () => status =
            'PASS · JavaFX nhận ${counts['videoFrames']} frame video và ${counts['audioFrames']} frame âm thanh. Trình duyệt đã nhận VP8 và Opus từ JavaFX.',
      );
      await http.post(
        Uri.parse('$base/result'),
        body: jsonEncode({'passed': true}),
        headers: {'Content-Type': 'application/json'},
      );
    } catch (error) {
      setState(() => status = 'FAIL · $error');
      await http.post(
        Uri.parse('$base/result'),
        body: jsonEncode({'passed': false, 'error': error.toString()}),
        headers: {'Content-Type': 'application/json'},
      );
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('MiniMeeting · Media interoperability')),
    body: Center(
      child: SizedBox(
        width: 680,
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(status, style: const TextStyle(fontSize: 22)),
              const SizedBox(height: 24),
              FilledButton(
                onPressed: running ? null : run,
                child: const Text('Kiểm chứng media'),
              ),
            ],
          ),
        ),
      ),
    ),
  );
}

Future<Map<String, dynamic>> runInterop(String base) async {
  final client = http.Client();
  final peers = <web.RTCPeerConnection>[];
  final streams = <web.MediaStream>[];
  final canvas = web.HTMLCanvasElement()
    ..width = 1280
    ..height = 720;
  final context = canvas.getContext('2d') as web.CanvasRenderingContext2D;
  var tick = 0;
  final painter = Timer.periodic(const Duration(milliseconds: 50), (_) {
    context.fillStyle = (tick++ % 2 == 0 ? '#2b72df' : '#42c691').toJS;
    context.fillRect(0, 0, 1280, 720);
  });
  final videoStream = canvas.captureStream(20);
  streams.add(videoStream);
  final audioContext = web.AudioContext();
  final oscillator = audioContext.createOscillator()..frequency.value = 660;
  final destination = audioContext.createMediaStreamDestination();
  oscillator.connect(destination);
  oscillator.start();
  streams.add(destination.stream);
  final videoFrames = Completer<void>(), audioPackets = Completer<void>();
  void check(bool ok, String message) {
    if (!ok) throw StateError(message);
  }

  Future<Map<String, dynamic>> post(
    String path,
    Map<String, dynamic> body,
  ) async {
    final response = await client.post(
      Uri.parse('$base/$path'),
      headers: {'Content-Type': 'application/json'},
      body: jsonEncode(body),
    );
    check(response.statusCode == 200, 'Bridge $path: ${response.body}');
    return jsonDecode(response.body) as Map<String, dynamic>;
  }

  Future<void> waitFor(bool Function() condition, String message) async {
    final until = DateTime.now().add(const Duration(seconds: 20));
    while (!condition() && DateTime.now().isBefore(until)) {
      await Future<void>.delayed(const Duration(milliseconds: 100));
    }
    check(condition(), message);
  }

  try {
    await audioContext.resume().toDart.timeout(const Duration(seconds: 8));
    for (final kind in ['VIDEO', 'AUDIO']) {
      final receive = web.RTCPeerConnection();
      peers.add(receive);
      receive.addTransceiver(
        (kind == 'VIDEO' ? 'video' : 'audio').toJS,
        web.RTCRtpTransceiverInit(direction: 'recvonly'),
      );
      String? receiveTransport;
      receive.ontrack = ((web.RTCTrackEvent event) {
        final stream = web.MediaStream([event.track].toJS);
        streams.add(stream);
        if (kind == 'VIDEO') {
          final video = web.HTMLVideoElement()
            ..muted = true
            ..autoplay = true
            ..srcObject = stream;
          web.document.body!.appendChild(video);
          () async {
            try {
              await video.play().toDart;
              await waitFor(
                () => video.videoWidth == 1280 && video.currentTime > .15,
                'Browser did not decode JavaFX VP8',
              );
              await waitFor(
                () => receiveTransport != null,
                'Missing receive transport',
              );
              for (final layer in ['low', 'mid', 'high']) {
                await post('layer', {
                  'kind': 'VIDEO',
                  'transport': receiveTransport,
                  'layer': layer,
                });
                final width = layer == 'low'
                    ? 320
                    : layer == 'mid'
                    ? 640
                    : 1280;
                await waitFor(
                  () => video.videoWidth == width,
                  'Layer $layer did not decode ($width)',
                );
              }
              if (!videoFrames.isCompleted) videoFrames.complete();
            } catch (error, stack) {
              if (!videoFrames.isCompleted) {
                videoFrames.completeError(error, stack);
              }
            } finally {
              video.remove();
            }
          }();
        } else {
          () async {
            try {
              await waitFor(
                () => receive.connectionState == 'connected',
                'Browser audio did not connect',
              );
              final until = DateTime.now().add(const Duration(seconds: 20));
              var received = false;
              while (!received && DateTime.now().isBefore(until)) {
                final report = await receive.getStats().toDart;
                report.callMethod<JSAny?>(
                  'forEach'.toJS,
                  ((JSAny value, JSAny key, JSAny map) {
                    final stats = value.dartify() as Map;
                    if (stats['type'] == 'inbound-rtp' &&
                        stats['kind'] == 'audio' &&
                        (stats['packetsReceived'] as num? ?? 0) > 10) {
                      received = true;
                    }
                  }).toJS,
                );
                await Future<void>.delayed(const Duration(milliseconds: 100));
              }
              check(received, 'Browser did not receive native Opus RTP');
              if (!audioPackets.isCompleted) audioPackets.complete();
            } catch (error, stack) {
              if (!audioPackets.isCompleted) {
                audioPackets.completeError(error, stack);
              }
            }
          }();
        }
      }).toJS;
      final answer = await post('offer', {
        'kind': kind,
        'operation': 'subscribe',
        'sdp': await gatherOffer(receive),
      });
      receiveTransport = answer['transport'] as String;
      await receive
          .setRemoteDescription(
            web.RTCSessionDescriptionInit(
              type: 'answer',
              sdp: answer['sdp'] as String,
            ),
          )
          .toDart;
      final publish = web.RTCPeerConnection();
      peers.add(publish);
      final local = kind == 'VIDEO' ? videoStream : destination.stream;
      for (final track in local.getTracks().toDart) {
        if (kind == 'VIDEO') {
          publish.addTransceiver(
            track,
            web.RTCRtpTransceiverInit(
              direction: 'sendonly',
              streams: [local].toJS,
              sendEncodings: [
                web.RTCRtpEncodingParameters(
                  rid: 'low',
                  scaleResolutionDownBy: 4,
                  maxBitrate: 200000,
                ),
                web.RTCRtpEncodingParameters(
                  rid: 'mid',
                  scaleResolutionDownBy: 2,
                  maxBitrate: 600000,
                ),
                web.RTCRtpEncodingParameters(
                  rid: 'high',
                  scaleResolutionDownBy: 1,
                  maxBitrate: 2500000,
                ),
              ].toJS,
            ),
          );
        } else {
          publish.addTrack(track, local);
        }
      }
      final reply = await post('offer', {
        'kind': kind,
        'operation': 'publish',
        'sdp': await gatherOffer(publish),
      });
      await publish
          .setRemoteDescription(
            web.RTCSessionDescriptionInit(
              type: 'answer',
              sdp: reply['sdp'] as String,
            ),
          )
          .toDart;
      await waitFor(
        () => publish.connectionState == 'connected',
        'Browser publisher did not connect',
      );
      await Future<void>.delayed(const Duration(milliseconds: 500));
      await post('native-subscribe', {'kind': kind});
    }
    try {
      await Future.wait([videoFrames.future, audioPackets.future])
          .timeout(const Duration(seconds: 30));
    } catch (error) {
      final stats = <Object?>[];
      for (final peer in peers) {
        final report = await peer.getStats().toDart;
        final values = <Object?>[];
        report.callMethod(
          'forEach'.toJS,
          ((JSAny item) {
            final value = item.dartify() as Map;
            if ([
              'inbound-rtp',
              'outbound-rtp',
              'candidate-pair',
            ].contains(value['type'])) {
              values.add(value);
            }
          }).toJS,
        );
        stats.add(values);
      }
      throw StateError(
        '$error · video=${videoFrames.isCompleted} audio=${audioPackets.isCompleted} · ${jsonEncode(stats)}',
      );
    }
    final until = DateTime.now().add(const Duration(seconds: 20));
    Map<String, dynamic> counts = {};
    while (DateTime.now().isBefore(until)) {
      counts = jsonDecode(
        (await client.get(Uri.parse('$base/counts'))).body,
      ) as Map<String, dynamic>;
      if ((counts['videoFrames'] as num) >= 5 &&
          (counts['audioFrames'] as num) > 4800) {
        break;
      }
      await Future<void>.delayed(const Duration(milliseconds: 200));
    }
    check(
      (counts['videoFrames'] as num) >= 5,
      'JavaFX did not decode browser VP8',
    );
    check(
      (counts['audioFrames'] as num) > 4800,
      'JavaFX did not decode browser Opus',
    );
    return counts;
  } finally {
    painter.cancel();
    oscillator.stop();
    await audioContext.close().toDart;
    for (final peer in peers) {
      peer.close();
    }
    for (final stream in streams) {
      for (final track in stream.getTracks().toDart) {
        track.stop();
      }
    }
    client.close();
  }
}
