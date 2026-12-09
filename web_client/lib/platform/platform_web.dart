import 'dart:async';
import 'dart:js_interop';
import 'dart:typed_data';

import 'package:flutter/widgets.dart';
import 'package:web/web.dart' as web;

import '../core/api_client.dart';
import '../media/meeting_media.dart';
import '../signaling/signaling_client.dart';

MeetingMedia createMedia(SignalingClient signal, ApiClient api) =>
    BrowserMedia(signal, api);
Widget mediaView(MediaFeed feed) =>
    BrowserVideo(key: ValueKey(feed.id), feed: feed);

String? readPreference(String key) {
  try {
    return web.window.localStorage.getItem('minimeeting-$key');
  } catch (_) {
    return null;
  }
}

void writePreference(String key, String value) {
  try {
    web.window.localStorage.setItem('minimeeting-$key', value);
  } catch (_) {}
}

MediaPreview createPreview() => _BrowserPreview();

class _BrowserPreview extends MediaPreview {
  web.MediaStream? _camera, _mic;
  int _epoch = 0;
  @override
  MediaFeed? get feed => _camera == null
      ? null
      : MediaFeed('preview', 'self', 'VIDEO', _camera!, local: true);
  @override
  bool get microphone => _mic != null;
  @override
  Future<void> toggleCamera() async {
    if (_camera != null) {
      _stop(_camera);
      _camera = null;
    } else {
      final epoch = _epoch;
      final stream = await web.window.navigator.mediaDevices
          .getUserMedia(web.MediaStreamConstraints(video: true.toJS))
          .toDart;
      if (epoch != _epoch) {
        _stop(stream);
        return;
      }
      _camera = stream;
    }
    notifyListeners();
  }

  @override
  Future<void> toggleMicrophone() async {
    if (_mic != null) {
      _stop(_mic);
      _mic = null;
    } else {
      final epoch = _epoch;
      final stream = await web.window.navigator.mediaDevices
          .getUserMedia(web.MediaStreamConstraints(audio: true.toJS))
          .toDart;
      if (epoch != _epoch) {
        _stop(stream);
        return;
      }
      _mic = stream;
    }
    notifyListeners();
  }

  void _stop(web.MediaStream? stream) {
    for (final t in stream?.getTracks().toDart ?? <web.MediaStreamTrack>[]) {
      t.stop();
    }
  }

  @override
  Future<void> close() async {
    _epoch++;
    _stop(_camera);
    _stop(_mic);
    _camera = null;
    _mic = null;
  }
}

class PickedFile {
  final String name;
  final String mimeType;
  final Uint8List bytes;
  PickedFile(this.name, this.mimeType, this.bytes);
}

Future<PickedFile?> pickFile(int maximum) async {
  final result = Completer<PickedFile?>();
  final input = web.HTMLInputElement()..type = 'file';
  input.addEventListener(
    'cancel',
    ((web.Event _) {
      if (!result.isCompleted) result.complete(null);
    }).toJS,
  );
  input.addEventListener(
    'change',
    ((web.Event _) {
      () async {
        try {
          final file = input.files?.item(0);
          if (file == null) {
            result.complete(null);
            return;
          }
          if (file.size > maximum) {
            throw const MeetingException(
              'FILE_TOO_LARGE',
              'Web hỗ trợ tệp tối đa 64 MiB.',
            );
          }
          final bytes = (await file.arrayBuffer().toDart).toDart.asUint8List();
          result.complete(
            PickedFile(
              file.name,
              file.type.isEmpty ? 'application/octet-stream' : file.type,
              bytes,
            ),
          );
        } catch (error, stack) {
          result.completeError(error, stack);
        }
      }();
    }).toJS,
  );
  input.click();
  return result.future;
}

Future<void> saveFile(String name, Uint8List bytes) async {
  final blob = web.Blob(
    [bytes.toJS].toJS,
    web.BlobPropertyBag(type: 'application/octet-stream'),
  );
  final url = web.URL.createObjectURL(blob);
  final anchor = web.HTMLAnchorElement()
    ..href = url
    ..download = name;
  anchor.click();
  Timer(const Duration(seconds: 30), () => web.URL.revokeObjectURL(url));
}

/// The current SFU accepts a complete offer, not trickled ICE candidates.
Future<String> gatherOffer(web.RTCPeerConnection peer) async {
  final offer = (await peer.createOffer().toDart)!;
  await peer
      .setLocalDescription(
        web.RTCLocalSessionDescriptionInit(type: offer.type, sdp: offer.sdp),
      )
      .toDart;
  if (peer.iceGatheringState != 'complete') {
    final ready = Completer<void>();
    final listener = ((web.Event _) {
      if (peer.iceGatheringState == 'complete' && !ready.isCompleted) {
        ready.complete();
      }
    }).toJS;
    peer.addEventListener('icegatheringstatechange', listener);
    try {
      if (peer.iceGatheringState == 'complete') ready.complete();
      await ready.future.timeout(const Duration(seconds: 12));
    } finally {
      peer.removeEventListener('icegatheringstatechange', listener);
    }
  }
  return peer.localDescription!.sdp;
}

class _Peer {
  final web.RTCPeerConnection connection;
  final String transport;
  final String publication;
  final String participant;
  final String kind;
  web.MediaStream? stream;
  _Peer(
    this.connection,
    this.transport,
    this.publication,
    this.participant,
    this.kind, [
    this.stream,
  ]);
  void close() {
    connection.close();
    for (final track
        in stream?.getTracks().toDart ?? <web.MediaStreamTrack>[]) {
      track.stop();
    }
  }
}

class BrowserMedia extends MeetingMedia {
  final SignalingClient signal;
  final ApiClient api;
  final Map<String, _Peer> _publishers = {};
  final Map<String, _Peer> _subscribers = {};
  final Map<String, MediaFeed> _feeds = {};
  final Set<String> _toggling = {};
  final Map<String, String> _devices = {};
  @override
  String deviceId(String kind) => _devices[kind] ?? '';
  @override
  Future<List<MediaDevice>> devices() async {
    final list =
        (await web.window.navigator.mediaDevices.enumerateDevices().toDart)
            .toDart;
    return [
      for (final d in list)
        MediaDevice(
          d.deviceId,
          d.kind,
          d.label.isEmpty ? '${d.kind} ${list.indexOf(d) + 1}' : d.label,
        ),
    ];
  }

  @override
  Future<void> selectDevice(String kind, String id) async {
    final old = _devices[kind];
    _devices[kind] = id;
    try {
      if (kind == 'OUTPUT') {
        // Probe before saving a preference, even if no remote media is mounted yet.
        await web.HTMLVideoElement().setSinkId(id).toDart;
        final elements = web.document.querySelectorAll(
          'video[data-meeting-media]',
        );
        for (var i = 0; i < elements.length; i++) {
          final element = elements.item(i) as web.HTMLVideoElement;
          if (!element.muted) await element.setSinkId(id).toDart;
        }
        BrowserVideo.outputId = id;
      }
      if (_publishers.containsKey(kind)) {
        await stop(kind);
        await toggle(kind);
      }
    } catch (failure) {
      if (old == null) {
        _devices.remove(kind);
      } else {
        _devices[kind] = old;
      }
      if (failure is MeetingException) rethrow;
      throw MeetingException(
        'DEVICE_SELECTION_FAILED',
        kind == 'OUTPUT'
            ? 'Trình duyệt chưa cho phép chọn loa này. Hãy kiểm tra quyền âm thanh hoặc dùng loa mặc định.'
            : 'Không chuyển được thiết bị. Hãy kiểm tra quyền truy cập rồi thử lại.',
      );
    }
  }

  JsonMap? _latest;
  bool _reconciling = false;
  int _epoch = 0;
  String? _notice;
  bool _disposed = false;
  BrowserMedia(this.signal, this.api);
  @override
  List<MediaFeed> get feeds => List.unmodifiable(_feeds.values);
  @override
  Set<String> get publishing => Set.unmodifiable(_publishers.keys);
  @override
  String? get notice => _notice;
  @override
  void notifyListeners() {
    if (!_disposed) super.notifyListeners();
  }

  @override
  void dispose() {
    _disposed = true;
    _epoch++;
    for (final peer in [..._publishers.values, ..._subscribers.values]) {
      peer.close();
    }
    _publishers.clear();
    _subscribers.clear();
    _feeds.clear();
    super.dispose();
  }

  Future<web.RTCPeerConnection> _createPeer() async {
    final config = await api.request('ice');
    return web.RTCPeerConnection(
      ({
            'iceServers': config['iceServers'],
            'bundlePolicy': 'max-bundle',
          }.jsify()!
          as web.RTCConfiguration),
    );
  }

  @override
  Future<void> toggle(String kind) async {
    if (!_toggling.add(kind)) return;
    try {
      if (_publishers.containsKey(kind)) {
        await stop(kind);
        return;
      }
      final epoch = _epoch;
      web.MediaStream? stream;
      web.RTCPeerConnection? peer;
      bool attempted = false;
      try {
        // Capture immediately after the click, preserving getDisplayMedia user activation.
        stream = kind == 'SCREEN'
            ? await web.window.navigator.mediaDevices
                  .getDisplayMedia(
                    web.DisplayMediaStreamOptions(
                      video: true.toJS,
                      audio: false.toJS,
                    ),
                  )
                  .toDart
            : await web.window.navigator.mediaDevices
                  .getUserMedia(
                    web.MediaStreamConstraints(
                      audio: kind == 'AUDIO'
                          ? {
                              if (deviceId('AUDIO').isNotEmpty)
                                'deviceId': {'exact': deviceId('AUDIO')},
                              'echoCancellation': true,
                              'noiseSuppression': true,
                            }.jsify()!
                          : false.toJS,
                      video: kind == 'VIDEO'
                          ? {
                              if (deviceId('VIDEO').isNotEmpty)
                                'deviceId': {'exact': deviceId('VIDEO')},
                              'width': {'ideal': 640},
                              'height': {'ideal': 360},
                              'frameRate': {'ideal': 24, 'max': 30},
                            }.jsify()!
                          : false.toJS,
                    ),
                  )
                  .toDart;
        if (epoch != _epoch) throw const MeetingException('MEDIA_CLOSED');
        peer = await _createPeer();
        for (final track in stream.getTracks().toDart) {
          peer.addTrack(track, stream);
        }
        final id = newId();
        final sdp = await gatherOffer(peer);
        if (epoch != _epoch) throw const MeetingException('MEDIA_CLOSED');
        attempted = true;
        final answer = await signal.request('${kind}_PUBLISH', {
          'sdp': sdp,
        }, id: id);
        if (epoch != _epoch) throw const MeetingException('MEDIA_CLOSED');
        await peer
            .setRemoteDescription(
              web.RTCSessionDescriptionInit(
                type: 'answer',
                sdp: answer['sdp'] as String,
              ),
            )
            .toDart;
        final owned = _Peer(peer, id, id, 'self', kind, stream);
        _publishers[kind] = owned;
        peer.onconnectionstatechange = ((web.Event _) {
          if (owned.connection.connectionState == 'failed' &&
              _publishers[kind] == owned) {
            _notice =
                'Luồng gửi bị gián đoạn. Hãy bật lại thiết bị để thử kết nối.';
            unawaited(stop(kind).catchError((Object _) {}));
          }
        }).toJS;
        if (kind != 'AUDIO') {
          _feeds['local-$kind'] = MediaFeed(
            'local-$kind',
            'self',
            kind,
            stream,
            local: true,
          );
        }
        for (final track in stream.getTracks().toDart) {
          track.onended = ((web.Event _) {
            if (_publishers[kind] == owned) {
              unawaited(stop(kind).catchError((Object _) {}));
            }
          }).toJS;
        }
        _notice = null;
        notifyListeners();
      } catch (error) {
        peer?.close();
        for (final track
            in stream?.getTracks().toDart ?? <web.MediaStreamTrack>[]) {
          track.stop();
        }
        if (attempted && signal.connected && epoch == _epoch) {
          try {
            await signal.request('${kind}_STOP', {});
          } catch (_) {}
        }
        throw MeetingException('MEDIA_FAILED', _captureError(error));
      }
    } finally {
      _toggling.remove(kind);
    }
  }

  String _captureError(Object error) {
    final text = error.toString();
    if (text.contains('NotAllowed') || text.contains('Permission')) {
      return 'Quyền truy cập bị từ chối. Hãy cho phép trong cài đặt trình duyệt rồi thử lại.';
    }
    if (text.contains('NotFound')) return 'Không tìm thấy camera hoặc micro.';
    if (text.contains('NotReadable')) {
      return 'Thiết bị đang bận hoặc không thể mở.';
    }
    if (text.contains('TypeError') || text.contains('NotSupported')) {
      return 'Trình duyệt chưa hỗ trợ tính năng này. Hãy dùng HTTPS và trình duyệt máy tính để chia sẻ màn hình.';
    }
    return 'Không thể thiết lập media. Kiểm tra thiết bị, kết nối và cấu hình ICE rồi thử lại.';
  }

  @override
  Future<void> stop(String kind, {bool notifyServer = true}) async {
    _publishers.remove(kind)?.close();
    _feeds.remove('local-$kind');
    notifyListeners();
    if (notifyServer && signal.connected) {
      await signal.request('${kind}_STOP', {});
    }
  }

  @override
  Future<void> reconcile(JsonMap sources) async {
    _latest = sources;
    if (_reconciling) return;
    _reconciling = true;
    final epoch = _epoch;
    try {
      while (_latest != null && epoch == _epoch) {
        final latest = _latest!;
        _latest = null;
        final wanted =
            <String, ({String participant, String publication, String kind})>{};
        for (final kind in ['AUDIO', 'SCREEN', 'VIDEO']) {
          final entries = (latest[kind] as JsonMap? ?? {}).entries;
          for (final entry in (kind == 'VIDEO' ? entries.take(6) : entries)) {
            wanted['$kind-${entry.key}'] = (
              participant: entry.key,
              publication: entry.value as String,
              kind: kind,
            );
          }
        }
        for (final key in _subscribers.keys.toList()) {
          if (_subscribers[key]!.publication == wanted[key]?.publication) {
            continue;
          }
          final old = _subscribers.remove(key)!;
          old.close();
          _feeds.remove(key);
          try {
            await signal.request('${old.kind}_UNSUBSCRIBE', {
              'transports': [old.transport],
            });
          } catch (_) {}
        }
        for (final entry in wanted.entries) {
          if (_subscribers.containsKey(entry.key) || epoch != _epoch) continue;
          final target = entry.value;
          web.RTCPeerConnection? peer;
          final id = newId();
          try {
            peer = await _createPeer();
            if (epoch != _epoch) {
              peer.close();
              break;
            }
            peer.addTransceiver(
              (target.kind == 'AUDIO' ? 'audio' : 'video').toJS,
              web.RTCRtpTransceiverInit(direction: 'recvonly'),
            );
            final owned = _Peer(
              peer,
              id,
              target.publication,
              target.participant,
              target.kind,
            );
            peer.onconnectionstatechange = ((web.Event _) {
              if (owned.connection.connectionState == 'failed' &&
                  _subscribers[entry.key] == owned) {
                _subscribers.remove(entry.key);
                _feeds.remove(entry.key);
                owned.close();
                _notice = 'Một luồng nhận bị gián đoạn. Đang thử kết nối lại.';
                notifyListeners();
                if (signal.connected) {
                  unawaited(
                    signal
                        .request('${target.kind}_UNSUBSCRIBE', {
                          'transports': [id],
                        })
                        .catchError((Object _) => <String, dynamic>{}),
                  );
                }
              }
            }).toJS;
            peer.ontrack = ((web.RTCTrackEvent event) {
              if (epoch != _epoch) {
                event.track.stop();
                return;
              }
              final stream = web.MediaStream([event.track].toJS);
              owned.stream = stream;
              _feeds[entry.key] = MediaFeed(
                entry.key,
                target.participant,
                target.kind,
                stream,
              );
              notifyListeners();
            }).toJS;
            final sdp = await gatherOffer(peer);
            if (epoch != _epoch) {
              peer.close();
              break;
            }
            final answer = await signal.request('${target.kind}_SUBSCRIBE', {
              'source': target.participant,
              'publication': target.publication,
              'sdp': sdp,
            }, id: id);
            if (epoch != _epoch) {
              peer.close();
              break;
            }
            await peer
                .setRemoteDescription(
                  web.RTCSessionDescriptionInit(
                    type: 'answer',
                    sdp: answer['sdp'] as String,
                  ),
                )
                .toDart;
            _subscribers[entry.key] = owned;
          } catch (_) {
            peer?.close();
            _feeds.remove(entry.key);
            if (epoch == _epoch && signal.connected) {
              try {
                await signal.request('${target.kind}_UNSUBSCRIBE', {
                  'transports': [id],
                });
              } catch (_) {}
            }
            _notice = 'Một luồng media chưa kết nối được. Đang chờ cập nhật để thử lại.';
          }
        }
        notifyListeners();
      }
    } finally {
      _reconciling = false;
    }
  }

  @override
  Future<void> reset() async {
    _epoch++;
    _latest = null;
    for (final peer in [..._publishers.values, ..._subscribers.values]) {
      peer.close();
    }
    _publishers.clear();
    _subscribers.clear();
    _feeds.clear();
    _notice = null;
    notifyListeners();
  }

  @override
  Future<void> enablePlayback() async {
    final elements = web.document.querySelectorAll('video[data-meeting-media]');
    for (var i = 0; i < elements.length; i++) {
      try {
        await (elements.item(i) as web.HTMLVideoElement).play().toDart;
      } catch (_) {}
    }
  }
}

class BrowserVideo extends StatefulWidget {
  static String outputId = '';
  final MediaFeed feed;
  const BrowserVideo({super.key, required this.feed});
  @override
  State<BrowserVideo> createState() => _BrowserVideoState();
}

class _BrowserVideoState extends State<BrowserVideo> {
  web.HTMLVideoElement? element;
  @override
  Widget build(BuildContext context) => HtmlElementView.fromTagName(
    tagName: 'video',
    onElementCreated: (Object value) {
      final video = value as web.HTMLVideoElement;
      element = video;
      video.autoplay = true;
      video.muted = widget.feed.local;
      video.setAttribute('playsinline', '');
      video.setAttribute('data-meeting-media', widget.feed.id);
      video.style.width = '100%';
      video.style.height = '100%';
      video.style.objectFit = widget.feed.kind == 'SCREEN'
          ? 'contain'
          : 'cover';
      video.style.pointerEvents = 'none';
      video.srcObject = widget.feed.stream as web.MediaStream;
      if (!widget.feed.local && BrowserVideo.outputId.isNotEmpty) {
        video
            .setSinkId(BrowserVideo.outputId)
            .toDart
            .catchError((Object _) => null);
      }
      video.play().toDart.catchError((Object _) => null);
    },
  );
  @override
  void dispose() {
    element?.pause();
    element?.srcObject = null;
    super.dispose();
  }
}
