import 'package:flutter/foundation.dart';

import '../core/api_client.dart';

class MediaFeed {
  final String id;
  final String participantId;
  final String kind;
  final Object stream;
  final bool local;
  final ValueNotifier<double>? aspectRatio;
  const MediaFeed(
    this.id,
    this.participantId,
    this.kind,
    this.stream, {
    this.local = false,
    this.aspectRatio,
  });
}

abstract class MeetingMedia extends ChangeNotifier {
  List<MediaFeed> get feeds;
  Set<String> get publishing;
  String? get notice;
  JsonMap? get network => null;
  Future<void> toggle(String kind);
  Future<void> roomFocus(bool active) async {}
  Future<void> reconcile(JsonMap sources);
  void visibleVideos(Set<String> visible, String? focus, [String layer = 'low']) {}
  void sourcePolicy(JsonMap body) {}
  void personalRoom(bool enabled, bool paired, bool sharing) {}
  Future<void> directEvent(String type, JsonMap body) async {}
  Future<void> stop(String kind, {bool notifyServer = true});
  Future<void> reset();
  Future<void> enablePlayback();
  Future<List<MediaDevice>> devices() async => [];
  String deviceId(String kind) => '';
  Future<void> selectDevice(String kind, String id) async {}
}

class MediaDevice {
  final String id, kind, label;
  const MediaDevice(this.id, this.kind, this.label);
}

abstract class MediaPreview extends ChangeNotifier {
  MediaFeed? get feed;
  bool get microphone;
  Future<void> toggleCamera();
  Future<void> toggleMicrophone();
  Future<void> close();
}
