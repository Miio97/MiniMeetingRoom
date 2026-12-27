import 'dart:async';
import 'dart:convert';
import 'dart:js_interop';
import 'dart:typed_data';

import 'package:flutter/widgets.dart';
import 'package:material_ui/material_ui.dart' show Theme;
import 'package:flutter/foundation.dart' show setEquals;
import 'package:web/web.dart' as web;

import '../core/api_client.dart';
import '../media/meeting_media.dart';

import '../signaling/signaling_client.dart';

part 'browser_files.dart';

@JS('mmrCatchUp.sync')
external String _replaySync(bool enabled, JSArray<web.MediaStream> streams, double volume);
@JS('mmrCatchUp.play')
external void _playReplay(int time, double speed, double volume, bool trim, String speaker);
void replayPlay(int time, double speed, double volume, bool trim) =>
    _playReplay(time, speed, volume, trim, BrowserVideo.outputId);
@JS('mmrCatchUp.stopPlayer')
external void replayPause();
@JS('mmrCatchUp.reset')
external void _resetReplay();

JsonMap replaySync(MeetingMedia media, bool record, bool listening, double volume) {
  if (media is! BrowserMedia) return {};
  media._listen(record, replay: true);
  media._setPlayback(listening);
  final streams = <web.MediaStream>[];
  if (record) {
    for (final peer in media._subscribers.values) {
      if ((peer.kind == 'AUDIO' || peer.kind == 'SCREEN_AUDIO') && peer.stream != null) {
        streams.add(peer.stream!);
      }
    }
  }
  return jsonDecode(_replaySync(record, streams.toJS, volume)) as JsonMap;
}

void replayReset(MeetingMedia media) {
  if (media is BrowserMedia) {
    media._listen(false, replay: true);
    media._setPlayback(false);
    _resetReplay();
  }
}

@JS('mmrAssistant.notice')
external void assistantNotice(String room, String text, bool mention, bool desktop);
@JS('mmrAssistant.sync')
external String _assistantSync(web.MediaStream? camera, bool face, bool palm,
    bool listen, web.MediaStream? mic, JSArray<web.MediaStream> sources);
@JS('mmrAssistant.startLocal')
external JSPromise<JSBoolean> _startLocalGestures(String id);
@JS('mmrAssistant.stopLocal')
external void stopLocalGestures();
@JS('mmrAssistant.reset')
external void _resetAssistant();
@JS('mmrAssistant.camera')
external void _assistantCamera(web.MediaStream output, web.MediaStream raw);

Future<bool> startLocalGestures(String id) async =>
    (await _startLocalGestures(id).toDart).toDart;

void assistantReset(MeetingMedia media) {
  if (media is BrowserMedia) media._listen(false);
  _resetAssistant();
}

JsonMap assistantSync(MeetingMedia media, bool face, bool palm, bool remote, bool mic) {
  if (media is! BrowserMedia) return {};
  final streams = <web.MediaStream>[];
  if (remote) {
    for (final p in media._subscribers.values) {
      if (p.kind == 'AUDIO' && p.stream != null) streams.add(p.stream!);
    }
  }
  final result = jsonDecode(_assistantSync(
      media._publishers['VIDEO']?.stream, face, palm, remote || mic,
      mic ? media._publishers['AUDIO']?.stream : null, streams.toJS)) as JsonMap;
  media._listen(remote && result['voice'] == 'ready');
  return result;
}

@JS('mmrEffects.camera')
external JSPromise<web.MediaStream> _cameraWithEffects(web.MediaStream stream);
@JS('mmrUsesTurn')
external JSPromise<JSBoolean> _usesTurn(web.RTCPeerConnection peer);
@JS('mmrTurnLimit')
external JSPromise<JSAny?> _turnLimit(web.RTCPeerConnection peer);
@JS('mmrEffects.stop')
external void _stopEffects(web.MediaStream stream);
@JS('mmrEffects.permission')
external void effectPermission(bool allowed, bool leave);
@JS('mmrEffects.mount')
external void _mountStudio(web.HTMLIFrameElement frame, String user, bool meeting, String catalog, JSFunction fetch);
@JS('mmrEffects.refresh')
external void _refreshStudio(web.HTMLIFrameElement frame);
@JS('mmrEffects.unmount')
external void _unmountStudio(web.HTMLIFrameElement frame);

Widget effectStudio(String user, SignalingClient signal, {bool meeting = false}) =>
    _EffectStudio(key: ValueKey(user), user: user, meeting: meeting, signal: signal);

class _EffectStudio extends StatefulWidget {
  final String user;
  final SignalingClient signal;
  final bool meeting;
  const _EffectStudio({super.key, required this.user, required this.meeting, required this.signal});
  @override
  State<_EffectStudio> createState() => _EffectStudioState();
}

class _EffectStudioState extends State<_EffectStudio> {
  web.HTMLIFrameElement? frame;
  StreamSubscription<JsonMap>? updates;

  @override
  void initState() {
    super.initState();
    updates = widget.signal.events.listen((event) {
      if (event['type'] == 'EFFECTS_CHANGED' && mounted && frame != null) {
        _refreshStudio(frame!);
      }
    });
  }

  JSPromise<JSString> _fetch(String method, String body) {
    if (!mounted || (method != 'page' && method != 'image')) {
      return Future<JSString>.error(StateError('Studio unavailable')).toJS;
    }
    return widget.signal
        .request(method == 'page' ? 'EFFECT_PAGE' : 'EFFECT_IMAGE', jsonDecode(body) as JsonMap)
        .then((data) => jsonEncode(data).toJS).toJS;
  }

  bool _dark = false;
  void _syncTheme() {
    frame?.contentDocument?.body?.classList.toggle('dark', _dark);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _dark = Theme.of(context).brightness == Brightness.dark;
    _syncTheme();
  }

  @override
  Widget build(BuildContext context) => HtmlElementView.fromTagName(
    tagName: 'iframe',
    onElementCreated: (element) {
      final view = element as web.HTMLIFrameElement;
      frame = view;
      view.style.border = '0';
      view.title = 'Hiệu ứng camera';
      view.onload = ((web.Event _) {
        if (!mounted) return;
        _syncTheme();
        _mountStudio(view, widget.user, widget.meeting, widget.signal.effectCatalog, _fetch.toJS);
      }).toJS;
      view.src = 'effects/studio.html';
    },
  );

  @override
  void dispose() {
    updates?.cancel();
    if (frame != null) _unmountStudio(frame!);
    super.dispose();
  }
}

@JS('mmrCameraPolicy')
external void applyCameraPolicy(int kbps, int fps, int height);
void refreshApplication() => web.window.location.reload();

@JS('mmrInboxSound')
external void playInboxSound();

VoidCallback listenBoardPaste(void Function(PickedFile) paste) {
  final listener = ((web.ClipboardEvent event) {
    final file = event.clipboardData?.files.item(0);
    if (file == null || !file.type.startsWith('image/')) return;
    event.preventDefault();
    paste(PickedFile(file.name, file.type, file));
  }).toJS;
  web.document.addEventListener('paste', listener);
  return () => web.document.removeEventListener('paste', listener);
}

VoidCallback listenNoteDrop(void Function(PickedFile) onDrop) {
  final over = ((web.DragEvent e) {
    if (e.dataTransfer?.types.toDart.any((t) => t.toDart == 'Files') == true) {
      e.preventDefault();
    }
  }).toJS;
  final drop = ((web.DragEvent e) {
    final file = e.dataTransfer?.files.item(0);
    if (file == null) return;
    e.preventDefault();
    onDrop(PickedFile(file.name, file.type, file));
  }).toJS;
  web.document.addEventListener('dragover', over);
  web.document.addEventListener('drop', drop);
  return () {
    web.document.removeEventListener('dragover', over);
    web.document.removeEventListener('drop', drop);
  };
}

MeetingMedia createMedia(SignalingClient signal, ApiClient api) =>
    BrowserMedia(signal, api);
Widget mediaView(MediaFeed feed, {Key? key, String? label}) =>
    BrowserVideo(key: key ?? ObjectKey(feed.stream), feed: feed, label: label);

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
  final web.Blob blob;
  PickedFile(this.name, this.mimeType, this.blob);
  int get size => blob.size;
  Future<Uint8List> read(int at, int length) async =>
      (await blob.slice(at, at + length).arrayBuffer().toDart).toDart
          .asUint8List();
}

Future<PickedFile?> pickFile(int maximum, {String accept = ''}) async {
  final result = Completer<PickedFile?>();
  final input = web.HTMLInputElement()
    ..type = 'file'
    ..accept = accept;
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
            throw MeetingException(
              'FILE_TOO_LARGE',
              'Tệp vượt giới hạn ${maximum ~/ 1048576} MiB.',
            );
          }
          result.complete(
            PickedFile(
              file.name,
              file.type.isEmpty ? 'application/octet-stream' : file.type,
              file,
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
Future<String> gatherOffer(
  web.RTCPeerConnection peer, {
  bool answering = false,
}) async {
  final offer =
      (await (answering ? peer.createAnswer() : peer.createOffer()).toDart)!;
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
      try {
        await ready.future.timeout(const Duration(milliseconds: 3500));
      } on TimeoutException {
        if (!(peer.localDescription?.sdp.contains('a=candidate:') ?? false)) {
          await ready.future.timeout(const Duration(seconds: 6));
        }
      }
    } finally {
      peer.removeEventListener('icegatheringstatechange', listener);
    }
  }
  return peer.localDescription!.sdp;
}

void _releaseStream(String kind, web.MediaStream? stream) {
  if (stream == null) return;
  if (kind == 'VIDEO') _stopEffects(stream);
  for (final track in stream.getTracks().toDart) {
    track.stop();
  }
}

// A permission prompt, effects initialization, or ICE gathering can outlive
// the tab switch. Own any captured tracks even before the offer is accepted.
class _PendingPublisher {
  final String kind;
  web.MediaStream? stream;
  web.RTCPeerConnection? connection;
  _PendingPublisher(this.kind);

  void close() {
    connection?.close();
    _releaseStream(kind, stream);
  }
}

class _Peer {
  final web.RTCPeerConnection connection;
  final String transport;
  final String publication;
  final String participant;
  final String kind;
  web.MediaStream? stream;
  bool get direct => publication.startsWith('d_');
  int waiting = 0;
  bool simulcast = false;
  bool checking = false, limited = false;
  String layer = 'low';
  JSFunction? monitor;
  _Peer(
    this.connection,
    this.transport,
    this.publication,
    this.participant,
    this.kind, [
    this.stream,
  ]);
  void close() {
    monitor?.callAsFunction();
    monitor = null;
    connection.close();
    _releaseStream(kind, stream);
  }

  // Direct peers share one SDP offer for the lifetime of a publication.
  // Recreating a receiver would send a second answer to a stable peer.
  void receiving(bool enabled) {
    for (final track in stream?.getTracks().toDart ?? <web.MediaStreamTrack>[]) {
      track.enabled = enabled;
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

  Set<String>? _visible;
  String? _focus;
  String _galleryLayer = 'low';
  @override
  void visibleVideos(
    Set<String> visible,
    String? focus, [
    String layer = 'low',
  ]) {
    if (_galleryLayer == layer &&
        _focus == focus &&
        setEquals(_visible ?? {}, visible)) {
      return;
    }
    _visible = Set.of(visible);
    _focus = focus;
    _galleryLayer = layer;
    if (_desiredSources != null) unawaited(_reconcile(_desiredSources!));
  }

  JsonMap _layerPolicy = {};
  @override
  void sourcePolicy(JsonMap body) {
    _layerPolicy = body;
    final demands = body['demands'] as JsonMap? ?? {};
    for (final kind in ['VIDEO', 'SCREEN']) {
      final peer = _publishers[kind];
      if (peer?.simulcast == true && demands[kind] is List) {
        unawaited(
          _setDemand(
            peer!.connection,
            (demands[kind] as List)
                .cast<String>()
                .map((s) => s.toJS)
                .toList()
                .toJS,
          ).toDart.catchError((Object _) => null),
        );
      }
    }
  }

  JsonMap? _latest;
  JSFunction? _stopAutoVideo;
  JsonMap? _network;
  @override
  JsonMap? get network => _network;
  JsonMap? _desiredSources;
  Timer? _subscriptionRetry;
  int _retryAttempt = 0;
  int? _reconciling;
  int _epoch = 0;
  String? _notice;
  bool _disposed = false;
  BrowserMedia(this.signal, this.api);
  bool _personal = false, _paired = false, _sharing = false;
  bool _turn = false, _failed = false;
  Timer? _watchdog;
  final _earlyAnswers = <String, String>{};

  @override
  void personalRoom(bool enabled, bool paired, bool sharing) {
    _personal = enabled;
    _paired = paired;
    _sharing = sharing;
    _limitCamera();
  }

  void _limitCamera() {
    final camera = _publishers['VIDEO'];
    if (_personal && camera != null && !camera.simulcast) {
      _cameraLimit(
        camera.connection,
        !_sharing
            ? 2
            : camera.direct
            ? 1
            : 0,
      );
    }
  }

  void _watch(_Peer peer) {
    if (!peer.direct) return;
    _failed = false;
    final early = _earlyAnswers.remove(peer.publication);
    if (early != null) unawaited(_answer(peer, early));
    _watchdog ??= Timer.periodic(const Duration(seconds: 1), (_) {
      for (final sender in _publishers.values.where((p) => p.direct)) {
        if (!_paired || sender.connection.connectionState == 'connected') {
          sender.waiting = 0;
          if (_paired && !sender.checking && !sender.limited &&
              (_turn || _watchdog!.tick % 3 == 0)) {
            unawaited(_checkTurn(sender));
          }
        } else if (++sender.waiting >= 15) {
          sender.waiting = 0;
          unawaited(_reportFailure());
          return;
        }
      }
    });
  }

  Future<void> _answer(_Peer sender, String sdp) async {
    if (sender.connection.signalingState != 'have-local-offer') return;
    try {
      await sender.connection
          .setRemoteDescription(
            web.RTCSessionDescriptionInit(type: 'answer', sdp: sdp),
          )
          .toDart;
      sender.waiting = 0;
    } catch (_) {
      if (_publishers[sender.kind] == sender) await _reportFailure();
    }
  }

  Future<void> _checkTurn(_Peer sender) async {
    sender.checking = true;
    try {
      if (!_turn) {
        final relay = (await _usesTurn(sender.connection).toDart).toDart;
        if (!relay || _turn || _publishers[sender.kind] != sender) return;
        await signal.request('DIRECT_TURN', {});
        if (_publishers[sender.kind] != sender) return;
        _turn = true;
      }
      await _turnLimit(sender.connection).toDart;
      sender.limited = true;
    } catch (_) {
      // ICE may change while querying stats. Retry on the next sample.
    } finally {
      sender.checking = false;
    }
  }

  Future<void> _reportFailure() async {
    if (!_personal || !signal.connected || _failed || !_paired) return;
    _failed = true;
    final epoch = _epoch;
    try {
      await signal.request('DIRECT_FAILED', {});
    } catch (_) {
      if (epoch == _epoch) _failed = false;
    }
  }

  @override
  Future<void> directEvent(String type, JsonMap body) async {
    if (!_personal) return;
    if (type == 'DIRECT_ANSWER') {
      final id = body['publication'] as String;
      final publisher = _publishers.values
          .where((p) => p.publication == id)
          .firstOrNull;
      if (publisher != null) {
        await _answer(publisher, body['sdp'] as String);
      } else if (_earlyAnswers.length < 8) {
        _earlyAnswers[id] = body['sdp'] as String;
      }
      return;
    }
    if (type == 'DIRECT_TURN' || type == 'DIRECT_FAILED') {
      if (type == 'DIRECT_TURN') {
        _turn = true;
        _notice = 'Đang truyền qua TURN. Chất lượng camera sẽ giảm để tiết kiệm băng thông.';
      } else {
        _failed = true;
        _notice = 'Không thể kết nối âm thanh hoặc hình ảnh. Hãy rời phòng rồi vào lại để thử lại.';
      }
      notifyListeners();
      return;
    }
    if (type != 'DIRECT_RESET') return;
    _earlyAnswers.clear();
    _turn = _failed = false;
    _watchdog?.cancel();
    _watchdog = null;
    // Reuse the original tracks, especially the user-authorized display stream.
    final epoch = _epoch;
    for (final kind in ['AUDIO', 'VIDEO', 'SCREEN']) {
      if (_epoch != epoch) return;
      final old = _publishers[kind];
      if (old == null || !old.direct || old.stream == null) continue;
      final stream = old.stream!;
      _publishers.remove(kind);
      old.stream = null;
      old.close();
      if (kind == 'VIDEO') _stopAutoVideo?.callAsFunction();
      if (kind == 'SCREEN') _publishers.remove('SCREEN_AUDIO')?.close();
      try {
        await _publish(kind, stream);
      } catch (_) {
        _feeds.remove('local-$kind');
        _notice = 'Không thể tạo lại kết nối trực tiếp. Hãy thử bật lại thiết bị.';
        notifyListeners();
      }
    }
  }

  @override
  List<MediaFeed> get feeds => List.unmodifiable(_feeds.values.where((f) =>
      (_foreground && !_listeningBack) || (f.kind != 'AUDIO' && f.kind != 'SCREEN_AUDIO')));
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
    _closePending();
    _stopAutoVideo?.callAsFunction();
    _stopAutoVideo = null;
    _watchdog?.cancel();
    _epoch++;
    _visible = null;
    _focus = null;
    _subscriptionRetry?.cancel();
    for (final peer in [..._publishers.values, ..._subscribers.values]) {
      peer.close();
    }
    _publishers.clear();
    _subscribers.clear();
    _feeds.clear();
    super.dispose();
  }

  Future<JsonMap>? _ice;
  DateTime _iceUntil = DateTime.fromMillisecondsSinceEpoch(0);

  Future<web.RTCPeerConnection> _createPeer() async {
    if (_ice == null || DateTime.now().isAfter(_iceUntil)) {
      _iceUntil = DateTime.now().add(const Duration(minutes: 45));
      _ice = api.request('ice');
    }
    final pending = _ice!;
    late JsonMap config;
    try {
      config = await pending;
    } catch (_) {
      if (_ice == pending) _ice = null;
      rethrow;
    }
    return web.RTCPeerConnection(
      ({
            'iceServers': config['iceServers'],
            'bundlePolicy': 'max-bundle',
          }.jsify()!
          as web.RTCConfiguration),
    );
  }

  bool _foreground = true;
  bool _backgroundSpeech = false, _replay = false, _listeningBack = false;
  bool _keep(String kind) => (kind == 'AUDIO' && (_backgroundSpeech || _replay)) ||
      (kind == 'SCREEN_AUDIO' && _replay);

  void _setPlayback(bool listening) {
    if (_listeningBack == listening) return;
    _listeningBack = listening;
    if (listening) {
      _resumeKinds.remove('AUDIO');
      _opening.remove('AUDIO')?.close();
    }
    _muteLiveElements();
  }

  // A hidden tab may not get a Flutter frame to dispose the audio widgets.
  void _muteLiveElements() {
    final elements = web.document.querySelectorAll('video[data-meeting-audio]');
    for (int i = 0; i < elements.length; i++) {
      final element = elements.item(i) as web.HTMLVideoElement;
      element.muted = !_foreground || _listeningBack;
    }
  }

  void _listen(bool enabled, {bool replay = false}) {
    if ((replay ? _replay : _backgroundSpeech) == enabled || _disposed) return;
    if (replay) {
      _replay = enabled;
    } else {
      _backgroundSpeech = enabled;
    }
    if (_foreground) return;
    if (!_personal) _focusEpoch++;
    for (final entry in _subscribers.entries.toList()) {
      final p = entry.value;
      if (p.kind != 'AUDIO' && p.kind != 'SCREEN_AUDIO') continue;
      p.receiving(_keep(p.kind));
      if (!_keep(p.kind) && !p.direct) {
        _subscribers.remove(entry.key);
        _feeds.remove(entry.key);
        p.close();
        _unsubscribe(p.kind, [p.transport]);
      }
    }
    if ((_backgroundSpeech || _replay) && _desiredSources != null) unawaited(_reconcile(_desiredSources!));
  }
  int _focusEpoch = 0;
  final _resumeKinds = <String>{};
  final _opening = <String, _PendingPublisher>{};
  _Peer? _pendingReceiver;

  void _closePending() {
    for (final pending in _opening.values) {
      pending.close();
    }
    _opening.clear();
    _pendingReceiver?.close();
    _pendingReceiver = null;
  }

  void _unsubscribe(String kind, List<String> transports) {
    if (!signal.connected) return;
    unawaited(
      signal
          .request('${kind}_UNSUBSCRIBE', {'transports': transports})
          .catchError((Object _) => <String, dynamic>{}),
    );
  }

  @override
  Future<void> roomFocus(bool active) async {
    if (_disposed || _foreground == active) return;
    if (!active) closeScreenScan();
    _foreground = active;
    _muteLiveElements();
    final focus = ++_focusEpoch;
    final epoch = _epoch;
    final pending = _pendingReceiver;
    if (pending != null) {
      if (pending.direct) {
        pending.receiving(active || _keep(pending.kind));
      } else if (!active) {
        pending.close();
        _feeds.remove('${pending.kind}-${pending.participant}');
      }
    }
    for (final peer in _subscribers.values.where((p) => p.direct)) {
      peer.receiving(active || _keep(peer.kind));
    }
    if (!active) {
      // Detach capture synchronously before any signaling awaits. Screen share
      // and its system-audio track remain owned by their original room.
      for (final kind in ['AUDIO', 'VIDEO']) {
        _opening.remove(kind)?.close();
      }
      _resumeKinds
        ..clear()
        ..addAll(_publishers.keys.where((k) => k == 'AUDIO' || k == 'VIDEO'));
      final stops = [for (final kind in _resumeKinds.toList()) stop(kind)];
      _subscriptionRetry?.cancel();
      final retired = <String, List<String>>{};
      _subscribers.removeWhere((key, peer) {
        if (peer.direct || _keep(peer.kind)) return false;
        peer.close();
        _feeds.remove(key);
        (retired[peer.kind] ??= []).add(peer.transport);
        return true;
      });
      retired.forEach(_unsubscribe);
      notifyListeners();
      if ((_backgroundSpeech || _replay) && _desiredSources != null) unawaited(_reconcile(_desiredSources!));
      await Future.wait(stops);
    } else {
      if (_desiredSources != null) unawaited(_reconcile(_desiredSources!));
      for (final kind in _resumeKinds.toList()) {
        if (focus != _focusEpoch || epoch != _epoch || !signal.connected) break;
        // The host can revoke one device while the other is starting.
        if (_resumeKinds.remove(kind) && !_publishers.containsKey(kind)) {
          await toggle(kind);
        }
      }
    }
  }

  @override
  Future<void> toggle(String kind) async {
    if (_disposed || !_foreground || (kind == 'AUDIO' && _listeningBack) || !_toggling.add(kind)) return;
    try {
      if (kind == 'VIDEO') stopLocalGestures();
      if (_publishers.containsKey(kind)) {
        await stop(kind);
        return;
      }
      await _publish(kind, null);
    } finally {
      _toggling.remove(kind);
    }
  }

  Future<void> _publish(String kind, web.MediaStream? retained) async {
    final epoch = _epoch;
    final focus = _focusEpoch;
    if (_disposed || (kind == 'AUDIO' && _listeningBack) ||
        (!_foreground && (kind != 'SCREEN' || retained == null))) {
      _releaseStream(kind, retained);
      return;
    }
    final pending = _PendingPublisher(kind);
    _opening[kind] = pending;
    bool cancelled() => epoch != _epoch || _opening[kind] != pending ||
        (kind != 'SCREEN' && focus != _focusEpoch);
    web.MediaStream? stream;
    web.RTCPeerConnection? peer;
    bool attempted = false, simulcast = false;
    try {
      // Capture immediately after the click, preserving getDisplayMedia user activation.
      stream =
          retained ??
          (kind == 'SCREEN'
              ? await web.window.navigator.mediaDevices
                    .getDisplayMedia(
                      web.DisplayMediaStreamOptions(
                        video: {
                          'width': {'ideal': 1920, 'max': 1920},
                          'height': {'ideal': 1080, 'max': 1080},
                          'frameRate': {'ideal': 24, 'max': 24},
                        }.jsify()!,
                        audio: true.toJS,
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
                                'width': {'ideal': 1280},
                                'height': {'ideal': 720},
                                'frameRate': {'ideal': 24, 'max': 30},
                              }.jsify()!
                            : false.toJS,
                      ),
                    )
                    .toDart);
      pending.stream = stream;
      if (cancelled()) throw const MeetingException('MEDIA_CLOSED');
      if (kind == 'VIDEO' && retained == null) {
        final rawCamera = stream;
        stream = await _cameraWithEffects(stream).toDart;
        _assistantCamera(stream, rawCamera);
        pending.stream = stream;
      }
      if (cancelled()) throw const MeetingException('MEDIA_CLOSED');
      peer = await _createPeer();
      pending.connection = peer;
      if (cancelled()) throw const MeetingException('MEDIA_CLOSED');
      for (final track
          in (kind == 'SCREEN' ? stream.getVideoTracks() : stream.getTracks())
              .toDart) {
        if (kind == 'AUDIO' || _personal) {
          peer.addTrack(track, stream);
        } else {
          simulcast = _addVideo(peer, track, stream, kind == 'SCREEN');
        }
      }
      final id = newId();
      final sdp = await gatherOffer(peer);
      if (cancelled()) throw const MeetingException('MEDIA_CLOSED');
      attempted = true;
      final answer = await signal.request('${kind}_PUBLISH', {
        'sdp': sdp,
        if (simulcast) 'simulcast': true,
        if (_personal) 'direct': true,
      }, id: id);
      if (cancelled()) throw const MeetingException('MEDIA_CLOSED');
      if (answer['direct'] != true) {
        await peer
            .setRemoteDescription(
              web.RTCSessionDescriptionInit(
                type: 'answer',
                sdp: answer['sdp'] as String,
              ),
            )
            .toDart;
      }
      if (cancelled()) throw const MeetingException('MEDIA_CLOSED');
      final transport = answer['transport'] as String? ?? id;
      final owned = _Peer(peer, transport, transport, 'self', kind, stream);
      owned.simulcast = simulcast;
      _publishers[kind] = owned;
      _watch(owned);
      _limitCamera();
      sourcePolicy(_layerPolicy);
      if (kind == 'AUDIO') {
        owned.monitor = _speech(
          peer,
          ((JSNumber level) => signal
                  .request('SPEECH_STATE', {'level': level.toDartDouble})
                  .then((_) => null)
                  .toJS)
              .toJS,
        );
      }
      if (kind == 'SCREEN') {
        owned.monitor = _autoVideo(peer, ((JSString _) {}).toJS, true);
      }
      if (kind == 'VIDEO') {
        _stopAutoVideo = _autoVideo(
          peer,
          ((JSString stats) {
            if (epoch == _epoch) {
              _network = jsonDecode(stats.toDart) as JsonMap;
              notifyListeners();
            }
          }).toJS,
          false,
        );
      }
      _notice = null;
      if (kind == 'SCREEN' && stream.getAudioTracks().toDart.isNotEmpty) {
        try {
          await _shareAudio(stream, owned, epoch);
        } catch (_) {
          if (_publishers[kind] == owned) {
            _notice = 'Đang chia sẻ hình. Chưa kết nối được âm thanh màn hình.';
          }
        }
        if (cancelled() || _publishers[kind] != owned) return;
      }
      peer.onconnectionstatechange = ((web.Event _) {
        if (owned.connection.connectionState == 'failed' &&
            _publishers[kind] == owned &&
            !owned.direct) {
          _notice =
              'Luồng gửi bị gián đoạn. Hãy bật lại thiết bị để thử kết nối.';
          unawaited(stop(kind).catchError((Object _) {}));
        }
      }).toJS;
      if (kind != 'AUDIO' && kind != 'SCREEN_AUDIO') {
        _feeds['local-$kind'] = MediaFeed(
          'local-$kind',
          'self',
          kind,
          stream,
          local: true,
          aspectRatio: kind == 'SCREEN' ? ValueNotifier(16 / 9) : null,
        );
      }
      for (final track in stream.getTracks().toDart) {
        track.onended = ((web.Event _) {
          if (_publishers[kind] == owned) {
            unawaited(stop(kind).catchError((Object _) {}));
          }
        }).toJS;
      }
      notifyListeners();
    } catch (error) {
      pending.close();
      if (peer != null && _publishers[kind]?.connection == peer) {
        _publishers.remove(kind)?.close();
        _feeds.remove('local-$kind');
      }
      if (attempted && signal.connected && epoch == _epoch &&
          !_publishers.containsKey(kind) &&
          (_opening[kind] == pending || !_opening.containsKey(kind))) {
        try {
          await signal.request('${kind}_STOP', {});
        } catch (_) {}
      }
      if (!cancelled()) throw MeetingException('MEDIA_FAILED', _captureError(error));
    } finally {
      if (_opening[kind] == pending) _opening.remove(kind);
    }
  }

  Future<void> _shareAudio(
    web.MediaStream stream,
    _Peer screen,
    int epoch,
  ) async {
    final peer = await _createPeer(), id = newId();
    try {
      for (final track in stream.getAudioTracks().toDart) {
        peer.addTrack(track, stream);
      }
      final sdp = await gatherOffer(peer);
      if (epoch != _epoch) throw const MeetingException('MEDIA_CLOSED');
      final answer = await signal.request('SCREEN_AUDIO_PUBLISH', {
        'sdp': sdp,
        'publication': screen.publication,
        if (screen.direct) 'direct': true,
      }, id: id);
      if (answer['direct'] != true) {
        await peer
            .setRemoteDescription(
              web.RTCSessionDescriptionInit(
                type: 'answer',
                sdp: answer['sdp'] as String,
              ),
            )
            .toDart;
      }
      if (epoch != _epoch || _publishers['SCREEN'] != screen) {
        throw const MeetingException('MEDIA_CLOSED');
      }
      final transport = answer['transport'] as String? ?? id;
      final audio = _Peer(peer, transport, transport, 'self', 'SCREEN_AUDIO');
      _publishers['SCREEN_AUDIO'] = audio;
      _watch(audio);
    } catch (_) {
      peer.close();
      rethrow;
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
    if (!notifyServer) _resumeKinds.remove(kind);
    _opening.remove(kind)?.close();
    if (kind == 'VIDEO') {
      _stopAutoVideo?.callAsFunction();
      _stopAutoVideo = null;
      _network = null;
    }
    _publishers.remove(kind)?.close();
    _feeds.remove('local-$kind');
    notifyListeners();
    if (kind == 'SCREEN') {
      await stop('SCREEN_AUDIO', notifyServer: notifyServer);
    }
    if (notifyServer && signal.connected) {
      await signal.request('${kind}_STOP', {});
    }
  }

  @override
  Future<void> reconcile(JsonMap sources) async {
    _desiredSources = sources;
    _subscriptionRetry?.cancel();
    _retryAttempt = 0;
    await _reconcile(sources);
  }

  void _retrySubscriptions(int epoch) {
    if (epoch != _epoch ||
        (!_foreground && !_personal && !_backgroundSpeech && !_replay) ||
        !signal.connected ||
        _subscriptionRetry?.isActive == true) {
      return;
    }
    final seconds = 1 << _retryAttempt.clamp(0, 5);
    _retryAttempt++;
    _subscriptionRetry = Timer(Duration(seconds: seconds), () {
      if (epoch == _epoch && signal.connected && _desiredSources != null) {
        unawaited(_reconcile(_desiredSources!));
      }
    });
  }

  Future<void> _reconcile(JsonMap sources) async {
    // Keep only the latest SFU snapshot while hidden. Direct calls must still
    // answer new offers so the sending peer does not report an ICE failure.
    if (_disposed || (!_foreground && !_personal && !_backgroundSpeech && !_replay)) return;
    _latest = sources;
    // A slow ICE offer from the last visit must not block the current visit.
    // A personal call has a single continuous negotiation across visits.
    final cycle = _personal ? -1 : _focusEpoch;
    if (_reconciling == cycle) return;
    _reconciling = cycle;
    final epoch = _epoch;
    bool current() => epoch == _epoch && (cycle == -1 || cycle == _focusEpoch);
    try {
      while (_latest != null && current()) {
        final focus = _focusEpoch;
        final latest = _latest!;
        _latest = null;
        final wanted =
            <String, ({String participant, String publication, String kind})>{};
        for (final kind in ['AUDIO', 'SCREEN_AUDIO', 'SCREEN', 'VIDEO']) {
          if (!_foreground && !_personal && !_keep(kind)) continue;
          final entries = (latest[kind] as JsonMap? ?? {}).entries;
          for (final entry
              in (kind == 'VIDEO'
                  ? entries
                        .where(
                          (e) => _visible == null || _visible!.contains(e.key),
                        )
                        .take(_visible == null ? 6 : 12)
                  : entries)) {
            wanted['$kind-${entry.key}'] = (
              participant: entry.key,
              publication: entry.value as String,
              kind: kind,
            );
          }
        }
        for (final key in _subscribers.keys.toList()) {
          if (!_subscribers.containsKey(key)) continue;
          if (_subscribers[key]!.publication == wanted[key]?.publication) {
            final peer = _subscribers[key]!;
            if (peer.direct) continue;
            final high = peer.kind == 'SCREEN' || peer.participant == _focus;
            final layer = high ? 'high' : _galleryLayer;
            if (!['AUDIO', 'SCREEN_AUDIO'].contains(peer.kind) &&
                peer.layer != layer) {
              peer.monitor?.callAsFunction();
              peer.monitor = null;
              try {
                await signal.request('${peer.kind}_LAYER', {
                  'transport': peer.transport,
                  'layer': layer,
                });
              } catch (_) {
                if (!current()) break;
                _retrySubscriptions(epoch);
                continue;
              }
              if (epoch != _epoch || focus != _focusEpoch) break;
              peer.layer = layer;
              peer.monitor = _receiveQuality(
                peer.connection,
                layer,
                ((JSString selected) => signal
                        .request('${peer.kind}_LAYER', {
                          'transport': peer.transport,
                          'layer': selected.toDart,
                        })
                        .then((_) => null)
                        .toJS)
                    .toJS,
                peer.kind == 'SCREEN',
              );
            }
            continue;
          }
          final old = _subscribers.remove(key)!;
          old.close();
          _feeds.remove(key);
          if (!old.direct) _unsubscribe(old.kind, [old.transport]);
        }
        for (final entry in wanted.entries) {
          if (!current()) break;
          if (_subscribers.containsKey(entry.key)) continue;
          final target = entry.value;
          final direct = target.publication.startsWith('d_');
          bool stale() => epoch != _epoch ||
              (!direct && (focus != _focusEpoch ||
                  (!_foreground && !_keep(target.kind))));
          if (stale()) break;
          final layer = target.kind == 'VIDEO' && target.participant != _focus
              ? _galleryLayer
              : 'high';
          web.RTCPeerConnection? peer;
          final id = newId();
          bool attempted = false;
          try {
            peer = await _createPeer();
            if (stale()) {
              peer.close();
              break;
            }
            if (!direct) {
              peer.addTransceiver(
                (['AUDIO', 'SCREEN_AUDIO'].contains(target.kind)
                        ? 'audio'
                        : 'video')
                    .toJS,
                web.RTCRtpTransceiverInit(direction: 'recvonly'),
              );
            }
            final owned = _Peer(
              peer,
              id,
              target.publication,
              target.participant,
              target.kind,
            );
            _pendingReceiver = owned;
            peer.onconnectionstatechange = ((web.Event _) {
              if (owned.connection.connectionState == 'failed' &&
                  _subscribers[entry.key] == owned) {
                _subscribers.remove(entry.key);
                _feeds.remove(entry.key);
                owned.close();
                _notice = 'Một luồng nhận bị gián đoạn. Đang thử kết nối lại.';
                _retrySubscriptions(epoch);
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
              if (stale() || (_pendingReceiver != owned && _subscribers[entry.key] != owned)) {
                event.track.stop();
                return;
              }
              event.track.enabled = _foreground || _keep(target.kind);
              final stream = web.MediaStream([event.track].toJS);
              owned.stream = stream;
              _feeds[entry.key] = MediaFeed(
                entry.key,
                target.participant,
                target.kind,
                stream,
                aspectRatio: target.kind == 'SCREEN'
                    ? ValueNotifier(16 / 9)
                    : null,
              );
              notifyListeners();
            }).toJS;
            final sdp = direct ? 'direct' : await gatherOffer(peer);
            if (stale()) {
              peer.close();
              break;
            }
            attempted = true;
            final answer = await signal.request('${target.kind}_SUBSCRIBE', {
              'source': target.participant,
              'publication': target.publication,
              'layer': layer,
              'sdp': sdp,
            }, id: id);
            if (stale()) throw const MeetingException('MEDIA_CLOSED');
            await peer
                .setRemoteDescription(
                  web.RTCSessionDescriptionInit(
                    type: direct ? 'offer' : 'answer',
                    sdp: answer['sdp'] as String,
                  ),
                )
                .toDart;
            if (stale()) throw const MeetingException('MEDIA_CLOSED');
            if (direct) {
              final response = await gatherOffer(peer, answering: true);
              if (epoch != _epoch) {
                owned.close();
                break;
              }
              await signal.request('DIRECT_ANSWER', {
                'publication': target.publication,
                'sdp': response,
              });
              if (epoch != _epoch) {
                owned.close();
                break;
              }
            }
            owned.layer = layer;
            if (!direct &&
                target.kind != 'AUDIO' &&
                target.kind != 'SCREEN_AUDIO') {
              owned.monitor = _receiveQuality(
                peer,
                layer,
                ((JSString selected) => signal
                        .request('${target.kind}_LAYER', {
                          'transport': id,
                          'layer': selected.toDart,
                        })
                        .then((_) => null)
                        .toJS)
                    .toJS,
                target.kind == 'SCREEN',
              );
            }
            _subscribers[entry.key] = owned;
          } catch (failure) {
            peer?.close();
            if (epoch != _epoch) break;
            if (attempted && !direct) _unsubscribe(target.kind, [id]);
            if (stale()) break;
            _feeds.remove(entry.key);
            if (failure is! MeetingException ||
                const {
                  'MEDIA_BUSY',
                  'ICE_TIMEOUT',
                  'REQUEST_TIMEOUT',
                  'SERVER_BUSY',
                  'SERVER_ERROR',
                  'ENGINE_CHANGED',
                  'SOURCE_UNAVAILABLE',
                  'MEDIA_CONTROL_FAILED',
                }.contains(failure.code)) {
              _retrySubscriptions(epoch);
            }
            _notice = 'Một luồng media chưa kết nối được. Đang chờ cập nhật để thử lại.';
          } finally {
            if (_pendingReceiver?.connection == peer) _pendingReceiver = null;
          }
        }
        if (current()) notifyListeners();
      }
    } finally {
      if (epoch == _epoch && _reconciling == cycle) _reconciling = null;
    }
  }

  @override
  Future<void> reset() async {
    if (_foreground) closeScreenScan();
    _stopAutoVideo?.callAsFunction();
    _stopAutoVideo = null;
    _network = null;
    _watchdog?.cancel();
    _watchdog = null;
    _earlyAnswers.clear();
    _personal = _turn = _failed = _sharing = _paired = false;
    _ice = null;
    _layerPolicy = {};
    _visible = null;
    _focus = null;
    _epoch++;
    _resumeKinds.clear();
    _closePending();
    _subscriptionRetry?.cancel();
    _desiredSources = null;
    _reconciling = null;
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

@JS('mmrScan')
external JSObject? get _scanner;
@JS('mmrScan.open')
external bool _scanFrame(web.HTMLVideoElement element, bool dark, bool local);
@JS('mmrScan.reset')
external void _resetScan();

web.HTMLVideoElement? _sharedVideo;

bool openScreenScan(MediaFeed feed, bool dark) {
  final video = _sharedVideo;
  return feed.kind == 'SCREEN' &&
      video != null &&
      video.srcObject == feed.stream &&
      _scanner != null &&
      _scanFrame(video, dark, feed.local);
}

void closeScreenScan() {
  if (_scanner != null) _resetScan();
}

class BrowserVideo extends StatefulWidget {
  static String outputId = '';
  final MediaFeed feed;
  final String? label;
  const BrowserVideo({super.key, required this.feed, this.label});
  @override
  State<BrowserVideo> createState() => _BrowserVideoState();
}

class _BrowserVideoState extends State<BrowserVideo> {
  web.HTMLVideoElement? element;
  bool _playing = false;

  bool get _remoteScreen => !widget.feed.local && widget.feed.kind == 'SCREEN';

  @override
  void didUpdateWidget(covariant BrowserVideo oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (element != null &&
        (oldWidget.feed != widget.feed || oldWidget.label != widget.label)) {
      _bind(element!);
    }
  }

  void _bind(web.HTMLVideoElement video) {
    video.autoplay = true;
    final remoteAudio = !widget.feed.local &&
        (widget.feed.kind == 'AUDIO' || widget.feed.kind == 'SCREEN_AUDIO');
    if (remoteAudio) {
      video.setAttribute('data-meeting-audio', '');
    } else {
      video.removeAttribute('data-meeting-audio');
    }
    // System audio is played by SCREEN_AUDIO, independently of the display.
    video.muted = widget.feed.local ||
        _remoteScreen ||
        (remoteAudio && web.document.hidden);
    video.setAttribute('playsinline', '');
    video.setAttribute('data-meeting-media', widget.feed.id);
    video.setAttribute('data-meeting-local', widget.feed.local.toString());

    video.style.width = '100%';
    video.style.height = '100%';
    video.style.objectFit = widget.feed.kind == 'SCREEN' ? 'contain' : 'cover';
    video.style.pointerEvents = 'none';
    video.onresize = ((web.Event _) {
      if (mounted && video.videoHeight > 0 && video.videoWidth > 0) {
        widget.feed.aspectRatio?.value = video.videoWidth / video.videoHeight;
      }
    }).toJS;
    // Personal rooms render a second, smaller preview of the same stream.
    if (widget.feed.kind == 'SCREEN' &&
        widget.key == const ValueKey('main-screen-video')) {
      if (_sharedVideo != video || video.srcObject != widget.feed.stream) {
        closeScreenScan();
      }
      _sharedVideo = video;
    } else if (_sharedVideo == video) {
      closeScreenScan();
      _sharedVideo = null;
    }
    _playing = false;
    video.onplaying = ((web.Event _) {
      if (mounted && _remoteScreen && !_playing &&
          video.srcObject == widget.feed.stream) {
        setState(() => _playing = true);
      }
    }).toJS;
    video.srcObject = widget.feed.stream as web.MediaStream;
    if (remoteAudio && BrowserVideo.outputId.isNotEmpty) {
      video
          .setSinkId(BrowserVideo.outputId)
          .toDart
          .catchError((Object _) => null);
    }
    video.play().toDart.catchError((Object _) => null);
  }

  @override
  Widget build(BuildContext context) {
    final view = HtmlElementView.fromTagName(
      tagName: 'video',
      onElementCreated: (Object value) {
        element = value as web.HTMLVideoElement;
        _bind(element!);
      },
    );
    if (widget.feed.kind != 'SCREEN') return view;
    return Stack(fit: StackFit.expand, children: [
      view,
      if (_remoteScreen && !_playing)
        GestureDetector(
          onTap: () => element?.play().toDart.catchError((Object _) => null),
          child: const ColoredBox(
            color: Color(0xff102b24),
            child: Center(
              child: Text('Đang nhận màn hình… Nhấn để thử phát lại.',
                  textAlign: TextAlign.center,
                  style: TextStyle(color: Color(0xffffffff), fontSize: 14)),
            ),
          ),
        ),
    ]);
  }
  @override
  void dispose() {
    if (_sharedVideo != null && _sharedVideo == element) {
      closeScreenScan();
      _sharedVideo = null;
    }
    element?.onplaying = null;
    element?.pause();
    element?.srcObject = null;
    super.dispose();
  }
}

Widget localVideo(PickedFile file) => _LocalVideo(file, key: ObjectKey(file));

class _LocalVideo extends StatefulWidget {
  final PickedFile file;
  const _LocalVideo(this.file, {super.key});
  @override
  State<_LocalVideo> createState() => _LocalVideoState();
}

class _LocalVideoState extends State<_LocalVideo> {
  late final url = web.URL.createObjectURL(widget.file.blob);
  web.HTMLVideoElement? video;
  bool failed = false;
  @override
  Widget build(BuildContext context) => failed
      ? const Center(child: Text('Trình duyệt không hỗ trợ video này.'))
      : HtmlElementView.fromTagName(
          tagName: 'video',
          onElementCreated: (element) {
            final v = video = element as web.HTMLVideoElement;
            v.controls = true;
            v.preload = 'metadata';
            v.style.width = '100%';
            v.style.height = '100%';
            v.style.backgroundColor = 'black';
            v.addEventListener(
              'error',
              ((web.Event e) {
                if (mounted) setState(() => failed = true);
              }).toJS,
            );
            v.src = url;
          },
        );
  @override
  void dispose() {
    video?.pause();
    video?.removeAttribute('src');
    web.URL.revokeObjectURL(url);
    super.dispose();
  }
}

Future<bool> requestNotices() async {
  try {
    return (await web.Notification.requestPermission().toDart).toDart ==
        'granted';
  } catch (_) {
    return false;
  }
}

void desktopNotice(String title, String detail) {
  try {
    if (web.document.hidden && web.Notification.permission == 'granted') {
      web.Notification(title, web.NotificationOptions(body: detail));
    }
  } catch (_) {}
}

bool get meetingFullscreen => web.document.fullscreenElement != null ||
    web.window.matchMedia('(display-mode: fullscreen)').matches;

const _launchKey = 'minimeeting-room-launch';

JsonMap? takeRoomLaunch() {
  try {
    final storage = web.window.sessionStorage;
    final raw = storage.getItem(_launchKey);
    if (raw == null) return null;
    storage.removeItem(_launchKey);
    return jsonDecode(raw) as JsonMap;
  } catch (_) {
    return null;
  }
}

void openBrowserRoom(JsonMap request) {
  final code = request['code'];
  final target = code == null ? '_blank' : 'minimeeting-room-$code';
  final child = web.window.open('', target);
  if (child == null) {
    throw const MeetingException('POPUP_BLOCKED',
        'Hãy cho phép MiniMeeting mở tab mới rồi thử lại.');
  }
  if (child.location.href != 'about:blank') {
    child.focus();
    return;
  }
  try {
    // Only the new tab receives the one-shot request. Keep PINs out of URLs.
    child.sessionStorage.setItem(_launchKey, jsonEncode(request));
    child.location.replace('${Uri.base.origin}${Uri.base.path}');
  } catch (_) {
    child.close();
    throw const MeetingException('TAB_FAILED', 'Không thể mở phòng trong tab mới.');
  }
}

void setRoomTabName(String? code) {
  web.window.name = code == null ? '' : 'minimeeting-room-$code';
}

void bindBrowserRoom(Future<void> Function(bool) focus) {
  void update() => unawaited(focus(!web.document.hidden));
  web.document.addEventListener('visibilitychange', update.toJS);
  if (web.document.hidden) update();
}
