part of 'app_controller.dart';

/// One account and one room per browser tab. Only preferences cross tab boundaries.
class CatchUp {
  CatchUp(this.app);
  final AppController app;
  final _tab = newId();
  final marks = <({int time, String label})>[];
  int first = -1, end = -1, cursor = -1, _time = 0, _missed = -1;
  int _epoch = 0, _generation = 0, _pressureUntil = 0;
  bool _verified = false, _permitted = false, _capturing = false;
  bool manual = false, returning = false, listening = false, paused = false;
  bool trim = false, gap = false, suspended = false, failed = false;
  double speed = 1.5, volume = 1;
  String get _prefix => "catch-up-${app.user?['id']}";
  bool get automatic => readPreference('$_prefix-auto') == 'true';
  bool get priority => readPreference('$_prefix-priority') == _tab;
  bool get allowed => _verified && _permitted && !app.recovering;
  bool get available => allowed && first >= 0 && end > first;
  bool get capturing => _capturing;
  bool get showBar =>
      allowed && app.roomForeground && (manual || returning || listening);
  int get start => math.max(first, _missed);
  int get lag => math.max(
    0,
    end -
        (listening
            ? cursor
            : returning
            ? start
            : first),
  );

  Future<void> grant(bool value) async {
    if (!app.host || app.recovering || !app.signal.connected) return;
    final epoch = app._roomEpoch;
    final reply = await app.signal.request('RECORDING_CATCHUP', {
      'allowed': value,
    });
    if (app._current(epoch)) app._applyRecording(reply);
  }

  void policy(JsonMap value) {
    final epoch = (value['catchUpEpoch'] as num?)?.toInt() ?? 0;
    final enabled = value['catchUp'] == true && epoch.isOdd;
    if (epoch != _epoch || !enabled && _permitted) clear(notify: false);
    if (enabled != _permitted && app.roomForeground) {
      app.info = enabled
          ? 'Phòng cho phép lưu tạm 10 phút âm thanh trên máy cá nhân.'
          : 'Đã tắt quyền nghe bù và xóa âm thanh tạm.';
    }
    _epoch = epoch;
    _permitted = enabled;
    _verified = true;
    if (allowed && !app.roomForeground && automatic && _missed < 0) {
      focus(false);
    }
  }

  void lost() {
    _verified = false;
    if (listening) {
      _missed = cursor;
      returning = true;
      replayPause();
    }
    if (_capturing || first >= 0) gap = true;
    listening = paused = _capturing = false;
    if (_permitted) replaySync(app.media, false, false, volume);
  }

  void reconnected() {
    if (!_verified) {
      final epoch = app._roomEpoch;
      app._background(
        app.signal.request('RECORDING_SYNC', {}).then((value) {
          if (app._current(epoch) && !app.recovering) {
            app._applyRecording(value);
          }
        }),
      );
    } else {
      tick();
    }
  }

  void focus(bool active) {
    if (!allowed) return;
    if (!active) {
      if (listening) replayPause();
      _missed = listening ? cursor : (automatic || manual ? 0 : -1);
      listening = returning = paused = false;
    } else if (_missed >= 0 && (_capturing || end > _missed)) {
      returning = true;
    }
    tick();
    app._notify();
  }

  void setAuto(bool value) {
    writePreference('$_prefix-auto', value.toString());
    tick();
    app._notify();
  }

  void prioritize(bool value) {
    writePreference('$_prefix-priority', value ? _tab : '');
    app._notify();
  }

  void toggle() {
    if (!allowed) return;
    failed = false;
    manual = !manual;
    if (!manual) {
      live();
    } else {
      tick();
      app._notify();
    }
  }

  void mark(String label) {
    if (!_capturing || !allowed) return;
    if (marks.length >= 256) marks.removeAt(0);
    marks.add((time: _time, label: label));
  }

  Future<void> listen(Future<bool> Function() confirm, {int? from}) async {
    if (!available || !app.roomForeground) return;
    final generation = _generation;
    bool current() =>
        generation == _generation && available && app.roomForeground;
    if (app.media.publishing.contains('AUDIO')) {
      if (!await confirm() || !current()) return;
      await app.media.stop('AUDIO');
    }
    if (!current() || app.media.publishing.contains('AUDIO')) return;
    returning = false;
    listening = true;
    replaySync(app.media, true, true, volume);
    seek(from ?? start);
  }

  void seek(int position) {
    if (!listening || !available) return;
    cursor = position.clamp(first, math.max(first, end - 1));
    paused = false;
    replayPlay(cursor, speed, volume, trim);
    app._notify();
  }

  void pause() {
    if (paused) return seek(cursor);
    replayPause();
    paused = true;
    app._notify();
  }

  void live() {
    if (listening) replayPause();
    listening = paused = returning = false;
    _missed = -1;
    tick();
    app._notify();
  }

  // Called by the meeting's existing 250 ms clock, including when the assistant is off.
  void tick() {
    if (!allowed) return;
    final wanted =
        manual || returning || listening || (!app.roomForeground && automatic);
    final before = (first, end, cursor ~/ 1000, gap, suspended, _capturing);
    final stats = app.media.network;
    final wall = DateTime.now().millisecondsSinceEpoch;
    if ((stats?['rttMs'] as num? ?? 0) > 400 ||
        (stats?['lossPct'] as num? ?? 0) > 5) {
      if (_pressureUntil < wall + 5000) {
        _pressureUntil = wall + 10000;
        if (app.roomForeground) {
          writePreference('$_prefix-congested', _pressureUntil.toString());
        }
      }
    }
    if (!wanted && !_capturing && first < 0 && _time > 0) return;
    if (wanted && !app.roomForeground && wall >= _pressureUntil) {
      final until =
          int.tryParse(readPreference('$_prefix-congested') ?? '') ?? 0;
      if (until > wall && until <= wall + 10000) _pressureUntil = until;
    }
    _capturing =
        wanted &&
        !failed &&
        (app.roomForeground || priority || wall >= _pressureUntil);
    final state = replaySync(app.media, _capturing, listening, volume);
    _time = state['now'] as int? ?? _time;
    if (!app.roomForeground && _missed == 0) _missed = _time;
    first = state['first'] as int? ?? -1;
    end = state['end'] as int? ?? -1;
    suspended = state['suspended'] == true;
    if (state['pressure'] == true || state['batteryLow'] == true) {
      _pressureUntil = wall + 10000;
    }
    gap |= suspended || state['gap'] == true || (wanted && !_capturing);
    if (listening && first > cursor + 1000) {
      gap = true;
      if (!paused) seek(first);
    }
    marks.removeWhere((m) => m.time < math.max(first, _time - 600000));
    final error = state['problem'] as String? ?? '';
    if (error.isNotEmpty) {
      failed = true;
      manual = false;
      app.warning(error);
      live();
      return;
    }
    if (listening && !available) {
      live();
      return;
    }
    if (listening && !paused) {
      cursor = state['cursor'] as int? ?? cursor;
      if (state['caught'] == true || state['playing'] != true || !available) {
        live();
        return;
      }
    }
    if (listening && cursor < first) cursor = first;
    if (before != (first, end, cursor ~/ 1000, gap, suspended, _capturing)) {
      app._notify();
    }
  }

  void clear({bool notify = true}) {
    _generation++;
    replayReset(app.media);
    first = end = cursor = _missed = -1;
    _time = _pressureUntil = 0;
    _capturing = manual = returning = listening = paused = gap = suspended =
        failed = false;
    marks.clear();
    if (notify) app._notify();
  }

  void leave() {
    clear(notify: false);
    _permitted = _verified = false;
    _epoch = 0;
    trim = false;
    speed = 1.5;
    volume = 1;
  }
}
