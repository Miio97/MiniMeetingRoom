import 'package:flutter/foundation.dart';

import '../core/api_client.dart';

typedef ScreenInkRequest = Future<JsonMap> Function(JsonMap body);

/// The screen feed is a separate, read-only annotation surface on Web.
class ScreenInk extends ValueNotifier<List<JsonMap>> {
  ScreenInk() : super(const []);
  final _queued = <int, (String, JsonMap)>{};
  int _revision = 0, _generation = 0, _seenRevision = 0;
  bool _loading = false;

  void reset() {
    _generation++;
    _revision = _seenRevision = 0;
    _loading = false;
    _queued.clear();
    value = const [];
  }

  @override
  void dispose() {
    _generation++;
    super.dispose();
  }

  void event(String type, JsonMap body, ScreenInkRequest request) {
    final revision = body['screenRevision'];
    if (body['layer'] != 'screen' ||
        revision is! int ||
        revision <= _revision ||
        !const {
          'SCREEN_ANNOTATION_STROKE',
          'SCREEN_ANNOTATION_UNDONE',
          'SCREEN_ANNOTATION_CLEARED',
        }.contains(type)) {
      return;
    }
    if (revision > _seenRevision) _seenRevision = revision;
    // Clear supersedes all older ink, including any lost chunks.
    if (type == 'SCREEN_ANNOTATION_CLEARED') {
      value = const [];
      _revision = revision;
      _queued.removeWhere((r, _) => r <= revision);
    } else {
      if (_queued.length >= 512) _queued.clear();
      _queued[revision] = (type, body);
    }
    _drain();
    if (_seenRevision > _revision) sync(request);
  }

  void _drain() {
    final next = [...value];
    var changed = false;
    while (true) {
      final event = _queued.remove(_revision + 1);
      if (event == null) break;
      final (type, body) = event;
      final i = next.indexWhere((ink) => ink['id'] == body['id']);
      if (type == 'SCREEN_ANNOTATION_STROKE') {
        if (i < 0) {
          next.add(body);
        } else {
          next[i] = {
            ...next[i],
            'pts': [...next[i]['pts'] as List, ...body['pts'] as List],
          };
        }
      } else if (i >= 0) {
        next.removeAt(i);
      }
      _revision++;
      changed = true;
    }
    if (changed) value = List.unmodifiable(next);
  }

  Future<void> sync(ScreenInkRequest request) async {
    if (_loading) return;
    final generation = _generation;
    _loading = true;
    try {
      for (var retry = 0; retry < 3; retry++) {
        final next = <JsonMap>[];
        int? revision;
        var after = 0;
        while (true) {
          final page = await request({
            'screenOnly': true,
            'includeBoard': false,
            'after': after,
          });
          if (generation != _generation) return;
          final rev = page['screenRevision'];
          if (rev is! int) return; // Server predates screen annotations.
          revision ??= rev;
          if (rev != revision || rev < _revision) break;
          final strokes = page['strokes'];
          if (strokes is! List) return;
          next.addAll(strokes.whereType<JsonMap>());
          if (page['done'] != false) {
            _revision = rev;
            _queued.removeWhere((r, _) => r <= rev);
            value = List.unmodifiable(next);
            _drain();
            if (_seenRevision <= _revision) return;
            break;
          }
          final cursor = page['next'];
          if (cursor is! int || cursor <= after) return;
          after = cursor;
        }
      }
    } on MeetingException {
      // Viewing the video still works on an older or reconnecting server.
    } finally {
      if (generation == _generation) _loading = false;
    }
  }
}
