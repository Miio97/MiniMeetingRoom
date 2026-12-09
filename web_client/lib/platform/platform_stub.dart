import 'dart:typed_data';

import 'package:flutter/widgets.dart';

import '../core/api_client.dart';
import '../media/meeting_media.dart';
import '../signaling/signaling_client.dart';

MeetingMedia createMedia(SignalingClient signal, ApiClient api) =>
    _UnavailableMedia();
Widget mediaView(MediaFeed feed) => const SizedBox();
Future<PickedFile?> pickFile(int maximum) async => null;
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
