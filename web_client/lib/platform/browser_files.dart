part of 'platform_web.dart';

@JS('mmrCameraLimit')
external void _cameraLimit(web.RTCPeerConnection peer, int limit);
@JS('mmrAutoVideo')
external JSFunction _autoVideo(
  web.RTCPeerConnection peer,
  JSFunction report, [
  bool screen,
]);
@JS('mmrAddVideo')
external bool _addVideo(
  web.RTCPeerConnection peer,
  web.MediaStreamTrack track,
  web.MediaStream stream,
  bool screen,
);
@JS('mmrSetDemand')
external JSPromise<JSAny?> _setDemand(
  web.RTCPeerConnection peer,
  JSArray<JSString> layers,
);
@JS('mmrSpeech')
external JSFunction _speech(web.RTCPeerConnection peer, JSFunction send);
@JS('mmrReceiveQuality')
external JSFunction _receiveQuality(
  web.RTCPeerConnection peer,
  String ceiling,
  JSFunction choose, [
  bool screen,
]);

@JS('mmrCache')
external JSPromise<JSString?> _cache(JSString key, JSString? value);
Future<String?> diskCache(String key, [String? value]) async =>
    (await _cache(key.toJS, value?.toJS).toDart)?.toDart;

@JS('mmrPartial')
external JSPromise<_Partial> _openPart(JSString key);

extension type _Partial(JSObject _) implements JSObject {
  external int get size;
  external JSPromise<JSArrayBuffer> read(int at, int length);
  external JSPromise<JSAny?> write(int at, JSUint8Array bytes);
  external JSPromise<JSAny?> reset();
  external JSPromise<JSAny?> save(String name);
  external void close();
}

class PartialFile {
  final _Partial _handle;
  PartialFile._(this._handle);
  static Future<PartialFile> open(String key) async {
    try {
      return PartialFile._(await _openPart(key.toJS).toDart);
    } catch (_) {
      throw const MeetingException(
        'LOCAL_FILE_UNAVAILABLE',
        'Không mở được vùng lưu tệp tải dở. Kiểm tra dung lượng và quyền lưu trữ của trình duyệt.',
      );
    }
  }

  int get size => _handle.size;
  Future<Uint8List> read(int at, int length) async =>
      (await _handle.read(at, length).toDart).toDart.asUint8List();
  Future<void> write(int at, Uint8List data) async {
    await _handle.write(at, data.toJS).toDart;
  }

  Future<void> reset() async {
    await _handle.reset().toDart;
  }

  Future<void> save(String name) async {
    await _handle.save(name).toDart;
  }

  void close() => _handle.close();
}

@JS('mmrUpload')
external JSPromise<JSArrayBuffer> _upload(
  String url,
  JSObject headers,
  web.Blob file,
  JSArray<JSUint8Array> frames,
  int offset,
);
Future<Uint8List> uploadFileFrames(
  ApiClient api,
  PickedFile file,
  List<Uint8List> frames,
  int offset,
) async {
  final response = await _upload(
    api.base.resolve('/api/v1/transfers').toString(),
    {
          ...api.headers,
          'Content-Type': 'application/vnd.minimeeting.transfer',
        }.jsify()
        as JSObject,
    file.blob,
    frames.map((f) => f.toJS).toList().toJS,
    offset,
  ).toDart;
  return response.toDart.asUint8List();
}

@JS('mmrPeers')
external _Peers _peers(JSFunction send, JSFunction ice);

extension type _Peers(JSObject _) implements JSObject {
  external void add(String id, web.Blob file);
  external void remove(String id);
  external void retain(JSArray<JSString> members);
  external JSPromise<JSAny?> event(String type, JSObject body);
  external JSPromise<JSAny?> receive(
    int fileId,
    int size,
    int offset,
    JSFunction write,
  );
  external void close();
}

class DirectFiles {
  final SignalingClient signal;
  final ApiClient api;
  _Peers? _active;
  DirectFiles(this.signal, this.api);
  _Peers get _current => _active ??= _peers(
    ((JSString type, JSObject body) => signal
            .request(
              type.toDart,
              (body.dartify() as Map).cast<String, dynamic>(),
            )
            .then((v) => v.jsify())
            .toJS)
        .toJS,
    (() => api
            .request('ice')
            .then((v) => (v['iceServers'] as List).jsify()!)
            .toJS)
        .toJS,
  );
  void add(String id, PickedFile file) => _current.add(id, file.blob);
  void remove(String id) => _active?.remove(id);
  void retain(Iterable<String> ids) =>
      _active?.retain(ids.map((s) => s.toJS).toList().toJS);
  Future<void> event(String type, JsonMap body) async {
    await _active?.event(type, body.jsify() as JSObject).toDart;
  }

  Future<void> receive(
    int id,
    int size,
    int offset,
    Future<void> Function(Uint8List) write,
  ) async {
    try {
      await _current
          .receive(
            id,
            size,
            offset,
            ((JSUint8Array data) => write(data.toDart).toJS).toJS,
          )
          .toDart;
    } catch (failure) {
      if (!failure.toString().contains('P2P_UNAVAILABLE')) {
        throw const MeetingException('TRANSFER_FAILED', 'Không thể nhận tệp. Kiểm tra dung lượng máy và thử lại.');
      }
      throw const MeetingException('P2P_UNAVAILABLE', 'Không kết nối được với người gửi.');
    }
  }

  void close() {
    _active?.close();
    _active = null;
  }
}
