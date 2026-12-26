import 'dart:typed_data';

import 'package:flutter/widgets.dart';

import '../core/api_client.dart';
import '../media/meeting_media.dart';

import '../signaling/signaling_client.dart';

VoidCallback listenBoardPaste(void Function(PickedFile) paste) => () {};

MeetingMedia createMedia(SignalingClient signal, ApiClient api) =>
    _UnavailableMedia();
Widget mediaView(MediaFeed feed, {Key? key, String? label}) => const SizedBox();
bool openScreenScan(MediaFeed feed, bool dark) => false;
void closeScreenScan() {}
Widget effectStudio(String user, SignalingClient signal, {bool meeting = false}) => const SizedBox();
void effectPermission(bool allowed, bool leave) {}
void applyCameraPolicy(int kbps, int fps, int height) {}
void refreshApplication() {}

void playInboxSound() {}

Future<PickedFile?> pickFile(int maximum, {String accept = ''}) async => null;
Future<void> saveFile(String name, Uint8List bytes) async {}

final _preferences = <String, String>{};
String? readPreference(String key) => _preferences[key];
void writePreference(String key, String value) {
  _preferences[key] = value;
}

MediaPreview createPreview() => _EmptyPreview();

class _EmptyPreview extends MediaPreview {
  @override
  MediaFeed? get feed => null;
  @override
  bool get microphone => false;
  @override
  Future<void> toggleCamera() async {}
  @override
  Future<void> toggleMicrophone() async {}
  @override
  Future<void> close() async {}
}

class PickedFile {
  final String name;
  final String mimeType;
  final Uint8List bytes;
  PickedFile(this.name, this.mimeType, this.bytes);
  int get size => bytes.length;
  Future<Uint8List> read(int at, int length) async =>
      Uint8List.sublistView(bytes, at, at + length);
}

final _cache = <String, String>{};
Future<String?> diskCache(String key, [String? value]) async {
  if (value != null) _cache[key] = value;
  return _cache[key];
}

class PartialFile {
  static Future<PartialFile> open(String key) async =>
      throw UnsupportedError('browser');
  int get size => 0;
  Future<Uint8List> read(int at, int length) async =>
      throw UnsupportedError('browser');
  Future<void> write(int at, Uint8List data) async =>
      throw UnsupportedError('browser');
  Future<void> reset() async {}
  Future<void> save(String name) async => throw UnsupportedError('browser');
  void close() {}
}

Future<Uint8List> uploadFileFrames(
  ApiClient api,
  PickedFile file,
  List<Uint8List> frames,
  int offset,
) async => throw UnsupportedError('browser');

class DirectFiles {
  DirectFiles(SignalingClient signal, ApiClient api);
  void close() {}
  void retain(Iterable<String> ids) {}
  void add(String id, PickedFile file) => throw UnsupportedError('browser');
  void remove(String id) {}
  Future<void> event(String type, JsonMap body) async {}
  Future<void> receive(
    int id,
    int size,
    int offset,
    Future<void> Function(Uint8List) write,
  ) async => throw UnsupportedError('browser');
}

class _UnavailableMedia extends MeetingMedia {
  @override
  List<MediaFeed> get feeds => [];
  @override
  Set<String> get publishing => {};
  @override
  String? get notice => null;
  @override
  Future<void> toggle(String kind) async =>
      throw const MeetingException('WEB_ONLY');
  @override
  Future<void> reconcile(JsonMap sources) async {}
  @override
  Future<void> stop(String kind, {bool notifyServer = true}) async {}
  @override
  Future<void> reset() async {}
  @override
  Future<void> enablePlayback() async {}
}

Widget localVideo(PickedFile file) => const SizedBox();
Future<bool> requestNotices() async => false;
void desktopNotice(String title, String detail) {}
void prepareAssistantVoice() {}
void assistantNotice(String room, String text, bool mention, bool desktop) {}
JsonMap assistantSync(MeetingMedia media, bool face, bool palm, bool remote, bool mic) => {};
Future<bool> startLocalGestures(String id) async => false;
void stopLocalGestures() {}
void assistantReset(MeetingMedia media) {}
JsonMap replaySync(MeetingMedia media, bool record, bool listening, double volume) => {};
void replayPlay(int time, double speed, double volume, bool trim) {}
void replayPause() {}
void replayReset(MeetingMedia media) {}

VoidCallback listenNoteDrop(void Function(PickedFile) onDrop) => () {};

bool get meetingFullscreen => false;

JsonMap? takeRoomLaunch() => null;
void Function(JsonMap)? get openBrowserRoom => null;
void bindBrowserRoom(Future<void> Function(bool) focus) {}
void setRoomTabName(String? code) {}
