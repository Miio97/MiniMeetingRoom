part of 'app_controller.dart';

String assistantWords(String s) {
  var text = s.toLowerCase();
  const accents = {
    'a': 'áàảãạăắằẳẵặâấầẩẫậ',
    'e': 'éèẻẽẹêếềểễệ',
    'i': 'íìỉĩị',
    'o': 'óòỏõọôốồổỗộơớờởỡợ',
    'u': 'úùủũụưứừửữự',
    'y': 'ýỳỷỹỵ',
    'd': 'đ',
  };
  for (final item in accents.entries) {
    text = text.replaceAll(RegExp('[${item.value}]'), item.key);
  }
  return text
      .replaceAll(RegExp(r'[\u0300-\u036f]'), '')
      .replaceAll(RegExp('[^a-z0-9]+'), ' ')
      .trim();
}

bool assistantName(String text, String names) {
  final line = ' ${assistantWords(text)} ';
  return names
      .split(RegExp('[,;]'))
      .map(assistantWords)
      .any((s) => s.length >= 2 && line.contains(' $s '));
}

bool assistantQuestion(String text) {
  final line = text.replaceAll(RegExp(r'https?://\S+'), '');
  return line.contains('?') ||
      line.contains('？') ||
      RegExp(
        r'^((cho (minh|em|toi) hoi|tai sao|vi sao|lam sao|bao gio|khi nao|ai biet|co ai)( .*|)|.* (khong|chua|duoc khong|the nao|bao nhieu|o dau|la gi|nao nhi|la ai)( a| vay| nhi)?)$',
      ).hasMatch(assistantWords(line));
}

bool assistantShare(String text, bool own) {
  final line = assistantWords(text);
  if (!own &&
      RegExp(r'(da|dang) (share|chia se) (screen|man hinh)').hasMatch(line)) {
    return false;
  }
  return RegExp(
    own
        ? r'nhin (len |vao )?man hinh|thay man hinh.*(khong|chua)|(toi|minh) (se )?(share|chia se) man hinh'
        : r'(chua|khong) (nhin )?thay (duoc )?man hinh|chua (bat )?(share|chia se)|(share|chia se) (screen|man hinh)|bat chia se',
  ).hasMatch(line);
}

class AssistantVision {
  int? _absent, _raised, _lowered, _last;
  bool _automatic = false, _blocked = false;
  void manual() {
    _automatic = false;
    _blocked = true;
  }

  void keep() => _absent = null;
  int countdown(int time, int seconds) {
    if (_absent == null || _last == null || time - _last! > 1000) return 0;
    final ms = _absent! + seconds * 1000 - time;
    return ms > 5000 ? 0 : math.max(1, (ms / 1000).ceil());
  }

  String? observe(
    int t, {
    required bool face,
    required bool palm,
    required int seconds,
    required bool gestures,
    required bool up,
  }) {
    if (_last != null && t <= _last!) return null;
    if (_last != null && t - _last! > 1000) _absent = _raised = _lowered = null;
    _last = t;
    if (face || seconds == 0) {
      _absent = null;
    } else {
      _absent ??= t;
      if (t - _absent! >= seconds * 1000) {
        keep();
        return 'stop';
      }
    }
    if (!gestures) {
      manual();
      _lowered = _raised = null;
      return null;
    }
    if (_automatic && !up) manual();
    if (palm) {
      _lowered = null;
      _raised ??= t;
      if (!up && !_blocked && t - _raised! >= 1000) {
        _automatic = _blocked = true;
        return 'raise';
      }
    } else {
      _raised = null;
      _lowered ??= t;
      if (t - _lowered! >= 500) _blocked = false;
      if (_automatic && up && t - _lowered! >= 5000) {
        _automatic = false;
        return 'lower';
      }
    }
    return null;
  }
}

class MeetingAssistant {
  MeetingAssistant(this.app);
  final AppController app;
  final questions = <int, JsonMap>{};
  final _seen = <int>{};
  final _clock = Stopwatch()..start();
  int get _now => _clock.elapsedMilliseconds;
  int quietUntil = 0, secondsLeft = 0;
  bool get quiet => _now < quietUntil;
  bool get showQuestions =>
      option('questions') && !quiet && questions.isNotEmpty;
  String _key(String k) => "assistant-${app.user?['id']}-$k";
  bool option(String key) =>
      (readPreference(_key(key)) ??
          (const ['voice', 'privacy', 'gestures'].contains(key)
              ? 'false'
              : 'true')) ==
      'true';
  String get aliases => readPreference(_key('aliases')) ?? '';
  int get seconds =>
      (int.tryParse(readPreference(_key('seconds')) ?? '') ?? 10).clamp(6, 120);
  void save(String key, Object value) {
    writePreference(_key(key), value.toString());
    if (key == 'gestures' && value == false) stopLocal();
    if (key == 'voice' && value == false) _sync();
    app._notify();
  }

  AssistantVision vision = AssistantVision();
  bool local = false, opening = false, _handPending = false;
  String? prompt;
  int? mentionId;
  String voice = '';
  int _nameAfter = 0, _shareAfter = 0, _until = 0;
  Timer? _timer;
  int _epoch = 0;
  bool get sharing => app.media.publishing.contains('SCREEN');
  void start() {
    if (_timer != null) return;
    _timer = Timer.periodic(const Duration(milliseconds: 250), (_) => _sync());
  }

  void detach() {
    _epoch++;
    if (_timer != null) {
      _timer!.cancel();
      _timer = null;
      assistantReset(app.media);
    }
    opening = local = _handPending = false;
    voice = '';
    secondsLeft = 0;
    vision = AssistantVision();
  }

  void leave() {
    detach();
    questions.clear();
    _seen.clear();
    quietUntil = _nameAfter = _shareAfter = 0;
    prompt = mentionId = null;
  }

  void dismiss() {
    prompt = null;
    app._notify();
  }

  void answer(int id, [int minutes = 0]) {
    questions.remove(id);
    if (minutes != 0) {
      quietUntil = minutes < 0 ? 1 << 50 : _now + minutes * 60000;
    }
    app._notify();
  }

  void focus(bool visible) {
    if (!visible) {
      stopLocal();
      if (sharing && option('switch')) {
        _notice('active', 'Bạn vẫn đang chia sẻ màn hình.');
      }
    } else if (prompt == 'active') {
      _until = _now + 12000;
    }
  }

  void _notice(String kind, String detail) {
    prompt = kind;
    _until = _now + 12000;
    assistantNotice(
      app.room?['name'] ?? 'MiniMeeting',
      detail,
      kind == 'name',
      readPreference('desktop-notices') == 'true',
    );
    app._notify();
  }

  void chat(JsonMap message) {
    final id = message['id'] as int;
    if ((message['userId'] as int? ?? 0) <= 0 || id <= 0 || !_seen.add(id)) {
      return;
    }
    if (_seen.length > 1024) _seen.remove(_seen.first);
    final text = message['content'] as String? ?? '';
    if (option('questions') && assistantQuestion(text)) {
      questions[id] = message;
      app.catchUp.mark('Câu hỏi');
      if (questions.length > 50) questions.remove(questions.keys.first);
    }
    _text(false, text, id);
  }

  void _text(bool own, String text, [int? id]) {
    if (!own &&
        option('names') &&
        _now >= _nameAfter &&
        assistantName(
          text,
          "${app.user?['displayName'] ?? ''},${app.user?['username'] ?? ''},$aliases",
        )) {
      _nameAfter = _now + 15000;
      app.catchUp.mark('Gọi tên');
      mentionId = id;
      _notice('name', 'Có người gọi tên bạn.');
      if (option('sound')) unawaited(SystemSound.play(SystemSoundType.alert));
    }
    if (option('share') &&
        !sharing &&
        _now >= _shareAfter &&
        assistantShare(text, own)) {
      _shareAfter = _now + 30000;
      _notice('missing', 'Bạn chưa chia sẻ màn hình.');
    }
  }

  Future<void> startLocal() async {
    if (opening ||
        local ||
        !app.roomForeground ||
        app.room == null ||
        !option('gestures') ||
        app.media.publishing.contains('VIDEO')) {
      return;
    }
    final generation = _epoch;
    opening = true;
    app._notify();
    try {
      final started = await startLocalGestures(app.media.deviceId('VIDEO'));
      if (generation == _epoch && opening) local = started;
    } catch (_) {
      if (generation == _epoch) app.warning('Không mở được camera cử chỉ.');
    } finally {
      if (generation == _epoch) {
        opening = false;
        app._notify();
      }
    }
  }

  void stopLocal() {
    stopLocalGestures();
    local = opening = false;
    app._notify();
  }

  Future<void> _hand(bool up) async {
    final generation = _epoch;
    _handPending = true;
    try {
      await app.signal.request('HAND_SET', {'raised': up});
    } catch (_) {
      if (generation == _epoch) vision.manual();
    } finally {
      if (generation == _epoch) _handPending = false;
    }
  }

  void _sync() {
    if (_timer == null || app.room == null || app.disposed) return;
    app.catchUp.tick();
    final before = (local, secondsLeft, voice, prompt, quietUntil);
    if (!quiet) quietUntil = 0;
    if ((prompt == 'active' && !sharing) ||
        (prompt == 'missing' && sharing) ||
        (app.roomForeground && _now >= _until)) {
      prompt = null;
    }
    final privacy = option('privacy'), gestures = option('gestures');
    final listen = option('voice') && !app.recovering;
    final result = assistantSync(
      app.media,
      privacy,
      gestures,
      listen && option('names'),
      listen && option('share') && app.roomForeground,
    );
    voice = result['voice'] ?? '';
    local = result['local'] == true;
    if (result['error'] case final String error when error.isNotEmpty) {
      app.warning(error);
    }
    for (final line in result['lines'] as List? ?? []) {
      _text(line['own'] == true, line['text']);
    }
    final frame = result['frame'] as JsonMap?;
    if (frame == null || (!local && !app.media.publishing.contains('VIDEO'))) {
      secondsLeft = 0;
      vision = AssistantVision();
    } else if (!_handPending && !app.recovering) {
      final seconds = privacy ? this.seconds : 0;
      final command = vision.observe(
        frame['time'],
        face: frame['present'],
        palm: frame['palm'],
        seconds: seconds,
        gestures: gestures,
        up: app.raisedHands.contains(app.self),
      );
      secondsLeft = vision.countdown(result['now'], seconds);
      if (command == 'stop') {
        if (local) {
          stopLocal();
        } else {
          unawaited(
            app.media.stop('VIDEO').catchError((Object _) {
              if (_timer != null) {
                app.warning('Hãy kiểm tra lại trạng thái camera.');
              }
            }),
          );
        }
        app.warning('Đã tắt camera khi bạn vắng mặt.');
      } else if (command != null) {
        unawaited(_hand(command == 'raise'));
      }
    }
    if (before != (local, secondsLeft, voice, prompt, quietUntil)) {
      app._notify();
    }
  }
}
