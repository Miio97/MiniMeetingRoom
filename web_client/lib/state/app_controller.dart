import 'dart:async';
import 'dart:convert';
import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart' show SystemSound, SystemSoundType;
import 'package:http/http.dart' as http;
import 'package:web_socket_channel/web_socket_channel.dart';

import '../core/api_client.dart';
import '../files/file_service.dart';
import '../media/meeting_media.dart';

import '../platform/platform.dart';
import '../signaling/signaling_client.dart';
import 'room_delta.dart';
import 'screen_ink.dart';
import 'lobby_cache.dart';

part 'meeting_assistant.dart';
part 'catch_up.dart';

class MeetingReaction {
  final int id;
  final String name;
  final String kind;
  final String emoji;
  final double x;
  const MeetingReaction({
    required this.id,
    required this.name,
    required this.kind,
    required this.emoji,
    required this.x,
  });
}

class AppController extends ChangeNotifier {
  final ApiClient api;
  bool roomForeground = true;
  late final assistant = MeetingAssistant(this);
  late final catchUp = CatchUp(this);
  void Function(JsonMap)? openRoomTab;

  Future<void> launchRoom(JsonMap request) async {
    final open = openRoomTab;
    if (open != null) {
      open({...request, 'account': user!['id']});
      return;
    }
    await enterRoom(request);
  }

  Future<void> enterRoom(JsonMap request) async {
    if (user == null || (request.containsKey('account') && request['account'] != user!['id'])) {
      throw const MeetingException('SESSION_INVALID', 'Vui lòng đăng nhập lại để vào phòng.');
    }
    startMic = request['mic'] == true;
    startCamera = request['camera'] == true;
    final pin = request['pin'] as String? ?? '';
    switch (request['action']) {
      case 'create':
        await createRoom(request['name'] as String, pin,
            roomType: request['roomType'] as String, emails: request['emails'] as String);
      case 'schedule':
        await openSchedule(request['code'] as String, pin);
      case 'reopen':
        await reopenRoom(request['code'] as String);
      case 'join':
        await joinRoom(request['code'] as String, pin,
            invitationId: request['invitationId'] as String?);
      default:
        throw const MeetingException('INVALID_ROOM_ACTION');
    }
  }

  Future<void> focusRoom(bool active) async {
    roomForeground = active;
    if (room != null) {
      assistant.focus(active);
      catchUp.focus(active);
    }
    if (active && room != null) _updateEffects();
    await media.roomFocus(active);
    if (active && boardOpen) _notify();
  }

  final SignalingClient signal;
  late final MeetingMedia media;

  JsonMap recording = {};

  List<String> recordingIds(String field) =>
      (recording[field] as List? ?? []).cast<String>();

  Future<void> setRecordingPermission(String participant, bool allowed) async {
    if (!host || participant == self || recovering || !signal.connected) return;
    final epoch = _roomEpoch;
    final result = await signal.request('RECORDING_PERMISSION', {
      'targetParticipantId': participant,
      'allowed': allowed,
    });
    if (_current(epoch)) _applyRecording(result);
  }

  Future<void> setAllRecordingPermissions(bool allowed) async {
    final epoch = _roomEpoch;
    final targets = participants
        .map((p) => p['participantId'] as String)
        .where((id) => id != self)
        .toList();
    for (final id in targets) {
      if (!_current(epoch) || !host || recovering || !signal.connected) return;
      if (participants.any((p) => p['participantId'] == id) &&
          (recordingIds('allowed').contains(id) != allowed ||
              recordingIds('requested').contains(id))) {
        try {
          await setRecordingPermission(id, allowed);
        } on MeetingException catch (failure) {
          // A participant can leave while the host is updating the room.
          if (failure.code != 'PARTICIPANT_NOT_FOUND') rethrow;
        }
      }
    }
  }

  void _applyRecording(JsonMap value) {
    if ((value['revision'] as num? ?? -1) <
        (recording['revision'] as num? ?? -1)) {
      return;
    }
    recording = value;
    catchUp.policy(value);
    _notify();
  }

  late final FileService files;
  late final DirectFiles directFiles;
  List<JsonMap> directOffers = [];
  int _fileListRequest = 0, _fileVersion = -1, _fileChanges = 0;
  Map<String, JsonMap> _fileMetadata = {};
  void _showFiles() {
    roomFiles = _fileMetadata.values
        .where((f) => f['transport'] == 'server')
        .toList();
    directOffers = _fileMetadata.values
        .where((f) => f['transport'] == 'rtc')
        .map((f) => {...f, 'rtc': true})
        .toList();
    _notify();
  }

  Future<void> _fileDelta(JsonMap body) async {
    _fileChanges++;
    final version = body['version'] as int;
    if (version <= _fileVersion) return;
    if (body['baseVersion'] != _fileVersion) {
      await refreshFiles();
      return;
    }
    for (final key in body['removed'] as List) {
      _fileMetadata.remove(key);
    }
    for (final value in body['added'] as List) {
      final file = value as JsonMap;
      _fileMetadata["${file['transport']}:${file['id']}"] = file;
    }
    _fileVersion = version;
    _showFiles();
  }

  StreamSubscription<JsonMap>? _events;
  JsonMap? config, user, room, admission;
  JsonMap? meetingStage;
  JsonMap? game;
  bool gamePending = false;
  int? _gameClockOffset;
  int get gameSession => game?['session'] as int? ?? 0;
  int get gameNow =>
      DateTime.now().millisecondsSinceEpoch + (_gameClockOffset ?? 0);

  void _applyGame(JsonMap data, {int? sent}) {
    if ((data['revision'] as int) < (game?['revision'] as int? ?? 0)) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (sent != null || _gameClockOffset == null) {
      _gameClockOffset =
          (data['serverTime'] as int) - ((sent ?? now) + now) ~/ 2;
    }
    game = data;
  }

  Future<void> gameCommand(String type, [JsonMap config = const {}]) async {
    if (gamePending || recovering || !host) return;
    final epoch = _roomEpoch;
    gamePending = true;
    error = null;
    _notify();
    try {
      final reply = await signal.request(type, {
        ...config,
        'revision': game?['revision'] ?? 0,
      });
      if (_current(epoch)) _applyGame(reply);
    } catch (failure) {
      if (_current(epoch)) error = describe(failure);
    } finally {
      if (_current(epoch)) {
        gamePending = false;
        _notify();
      }
    }
  }

  String meetingLayout = 'right';
  void setMeetingLayout(String value) {
    if (!['left', 'right', 'top', 'bottom', 'float'].contains(value)) return;
    meetingLayout = value;
    _applyViewport();
    _notify();
  }

  String get roomType => room?['roomType'] as String? ?? 'MEETING';
  bool get sharing =>
      meetingStage?['sharing'] == true ||
      participants.any((p) => p['mediaState']?['sharePublishing'] == true);
  bool get gallery =>
      !sharing && (roomType == 'PERSONAL' || roomType == 'SOCIAL');
  String? self, pendingRoom;
  List<JsonMap> catalog = [], messages = [], roomFiles = [];
  final _backupFiles = <String, PickedFile>{};
  final _backingUp = <String>{};
  final _attemptedBackups = <String>{};
  final _failedBackups = <int>{};
  int get maxWebFileBytes => math.min(
    (config?['maxWebFileBytes'] as int?) ?? FileService.maximum,
    FileService.maximum,
  );
  bool busy = false, recovering = false, waiting = false, disposed = false;
  int _roomEpoch = 0, _roomGap = -1, _mediaRevision = -1;
  bool catalogLoaded = false, catalogLoading = false, catalogFailed = false;
  bool _refreshing = false, _loadingHistory = false;
  bool hasOlderMessages = false;
  List<JsonMap>? _joiningDeltas;
  int _recoveryEpoch = 0;
  Timer? _admissionTimer;
  Timer? _mediaRetry;
  String? error, _info;
  String? get info => _info;
  bool noticeSuccess = false, noticeWarning = false;
  set info(String? text) {
    _info = text;
    noticeSuccess = noticeWarning = false;
  }

  void success(String text) {
    info = text;
    noticeSuccess = true;
  }

  void warning(String text) {
    info = text;
    noticeWarning = true;
  }

  JsonMap application = {};
  String get applicationName {
    final name = application['name'] as String? ?? '';
    return name.isEmpty ? 'MiniMeeting' : name;
  }

  Future<void> syncApplication([JsonMap? update]) async {
    final owner = api.token;
    try {
      final settings = update ?? await signal.request('APP_PROFILE', {});
      if (owner != api.token || owner == null) return;
      final refreshFiles = settings['FILE_BACKUP'] != application['FILE_BACKUP'] ||
          settings['FILE_MB'] != application['FILE_MB'];
      signal.fileBackup = signal.serverFiles && settings['FILE_BACKUP'] == 1;
      application = settings;
      if (settings['maintenance'] == true) {
        info = settings['notice'] as String?;
      }
      if (room == null) {
        if (readPreference('darkMode') == null &&
            const ['LIGHT', 'DARK'].contains(settings['theme'])) {
          darkMode = settings['theme'] == 'DARK';
        }
        applyCameraPolicy(settings['KBPS'] as int? ?? 2500,
            settings['FPS'] as int? ?? 30, settings['HEIGHT'] as int? ?? 720);
      }
      _notify();
      if (refreshFiles) {
        final updated = await api.request('config');
        if (owner != api.token || !identical(application, settings)) return;
        config = updated;
        _notify();
      }
    } catch (_) {
      // Older backend versions do not offer application settings.
    }
  }

  bool darkMode = readPreference('darkMode') == 'true';
  bool startMic = false, startCamera = false;
  List<JsonMap> meetingHistory = [];
  JsonMap? lastMeeting;
  LobbyCache? _lobbyCache;
  JsonMap? schedule;
  int _scheduleRequest = 0;
  String? _bookingKey, _bookingId;
  Future<void> _restoreLobby() async {
    final cache = LobbyCache(api.base, user!['id']);
    _lobbyCache = cache;
    final saved = await cache.read('rooms', const Duration(minutes: 5));
    if (identical(cache, _lobbyCache) && saved?['rooms'] is List) {
      catalog = (saved!['rooms'] as List).whereType<JsonMap>().toList();
      _notify();
    }
  }

  String _scheduleDay() => DateTime.now()
      .toUtc()
      .add(const Duration(hours: 7))
      .toIso8601String()
      .substring(0, 10);
  Future<JsonMap> readSchedule({String? day}) =>
      signal.request('SCHEDULE_VIEW', {'date': ?day});

  Future<void> loadSchedule({String? day, bool refresh = false}) async {
    final cache = _lobbyCache;
    final request = ++_scheduleRequest;
    final date = day ?? _scheduleDay();
    final cached = await cache?.read('schedule', const Duration(minutes: 1));
    if (request != _scheduleRequest || cache != _lobbyCache) return;
    if (cached?['date'] == date) {
      schedule = cached;
      _notify();
      if (!refresh) return;
    }
    final data = await readSchedule(day: day);
    if (request != _scheduleRequest || cache != _lobbyCache) return;
    schedule = data;
    await cache?.save('schedule', data);
    _notify();
  }

  // Keep per-account colors when connecting to a server without migration 012.
  final _typeCache = <String, String?>{};
  String _typeKey(String code) => "room-type-${user?['id']}-$code";
  String? roomTypeOf(JsonMap entry) {
    if (entry['roomType'] is String) return entry['roomType'];
    final code = entry['joinCode'] ?? entry['code'];
    if (code is! String || user == null) return null;
    final key = _typeKey(code);
    return _typeCache.putIfAbsent(key, () => readPreference(key));
  }

  void _rememberType(Object? owner, Object? code, String type) {
    if (owner == null ||
        owner != user?['id'] ||
        code is! String ||
        code.isEmpty) {
      return;
    }
    final key = _typeKey(code);
    _typeCache[key] = type;
    writePreference(key, type);
  }

  Future<void> bookSchedule(
    String title,
    String start, {
    String roomType = 'MEETING',
    bool requirePin = true,
  }) async {
    final owner = user?['id'];
    final key = jsonEncode([title, start, roomType, requirePin]);
    if (_bookingKey != key) {
      _bookingKey = key;
      _bookingId = newId();
    }
    final result = await signal.request('SCHEDULE_BOOK', {
      'roomType': roomType,
      'title': title,
      'startsAt': start,
      'requirePin': requirePin,
    }, id: _bookingId);
    _rememberType(owner, result['meeting']?['joinCode'], roomType);
    _bookingKey = null;
    _bookingId = null;
    await _lobbyCache?.save('schedule', null);
    await loadSchedule(day: schedule?['date'] as String?, refresh: true);
  }

  Future<void> changeSchedule(
    String code, {
    String? title,
    String? start,
    String? roomType,
  }) async {
    final owner = user?['id'];
    final cancel = title == null;
    await signal.request(cancel ? 'SCHEDULE_CANCEL' : 'SCHEDULE_EDIT', {
      'joinCode': code,
      if (!cancel) ...{
        'title': title,
        'startsAt': start,
        'roomType': ?roomType,
      },
    });
    if (!cancel && roomType != null) {
      _rememberType(owner, code, roomType);
    }
    await _lobbyCache?.save('schedule', null);
    await loadSchedule(day: schedule?['date'] as String?, refresh: true);
  }

  Future<void> resetSchedulePin(String code) async {
    await signal.request('RESET_SCHEDULE_PIN', {'joinCode': code});
    await _lobbyCache?.save('schedule', null);
    await loadSchedule(day: schedule?['date'] as String?, refresh: true);
  }

  Future<String> viewRoomPin(String code) async {
    final response = await signal.request('VIEW_ROOM_PIN', {'joinCode': code});
    return response['pin'] as String;
  }

  Future<void> openSchedule(String code, String pin) async {
    final opened = await signal.request('SCHEDULE_OPEN', {
      'joinCode': code,
      'pin': pin,
    });
    await _lobbyCache?.save('schedule', null);
    pendingRoom = (opened['room'] as JsonMap)['roomId'] as String;
    signal.roomId = pendingRoom;
    await _joinRequest('JOIN_ROOM', {
      'joinCode': code,
      'pin': pin,
      'mic': false,
      'camera': false,
      ..._boardView,
    });
  }

  Set<int> cleaningRooms = {};
  void _forgetLobby() {
    cleaningRooms = {};
    inboxItems = [];
    unread = 0;
    moreInbox = false;
    inboxFailed = false;
    _bookingId = _bookingKey = null;
    _inboxRevision++;
    _selfVersion = null;
    avatars.clear();
    _avatarLoads.clear();
    _lobbyCache = null;
    _scheduleRequest++;
    catalogLoaded = catalogLoading = catalogFailed = false;
    catalog = [];
    schedule = null;
    _bookingKey = null;
    _bookingId = null;
  }

  final screenInk = ScreenInk();
  Future<JsonMap> _requestScreenInk(JsonMap body) =>
      signal.request('INTERACTION_SYNC', body);

  DateTime? joinedAt;
  List<String> raisedHands = [];
  List<JsonMap> strokes = [];
  JsonMap boardPermission = {'open': true, 'editors': <String>[]};
  JsonMap document = {'title': 'Tài liệu cuộc họp', 'text': '', 'revision': 0};
  JsonMap? documentDraft;
  Timer? _notesTimer;
  bool savingNotes = false, noteConflict = false;
  String? noteError;

  void editNotes(String title, String text, int revision) {
    documentDraft = {'title': title, 'text': text, 'revision': revision};
    noteError = null;
    _notesTimer?.cancel();
    if (!noteConflict && signal.roomId != null) {
      _notesTimer = Timer(const Duration(milliseconds: 900), saveNotes);
    }
  }

  void discardNotes() {
    _notesTimer?.cancel();
    documentDraft = null;
    noteError = null;
    noteConflict = false;
  }

  Future<void> saveNotes() async {
    final draft = documentDraft, epoch = _roomEpoch;
    if (draft == null || savingNotes || noteConflict) return;
    _notesTimer?.cancel();
    savingNotes = true;
    noteError = null;
    _notify();
    try {
      final saved = await saveDocument(
        draft['title'],
        draft['text'],
        draft['revision'],
      );
      if (epoch != _roomEpoch || documentDraft == null) return;
      if (identical(draft, documentDraft)) {
        discardNotes();
      } else if (draft['text'] == saved['text'] &&
          draft['title'] == saved['title']) {
        editNotes(
          documentDraft!['title'],
          documentDraft!['text'],
          saved['revision'],
        );
      } else {
        noteConflict = true;
      }
    } catch (e) {
      if (epoch != _roomEpoch) return;
      noteConflict = e is MeetingException && e.code == 'DOCUMENT_CONFLICT';
      if (!noteConflict) {
        noteError = 'Chưa lưu được. Bản nháp vẫn còn, hãy thử lại.';
      }
    } finally {
      if (epoch == _roomEpoch) {
        savingNotes = false;
        _notify();
      }
    }
  }

  void _updateNotes(JsonMap result) {
    if ((result['revision'] as int? ?? -1) >=
        (document['revision'] as int? ?? 0)) {
      document = result;
    }
  }

  static const reactionEmojis = {
    'LIKE': '👍',
    'CLAP': '👏',
    'HEART': '❤',
    'LAUGH': '😂',
    'WOW': '😮',
    'PARTY': '🎉',
    'HAND': '✋',
  };
  final List<MeetingReaction> reactions = [];
  final Map<int, Timer> _reactionTimers = {};
  final _reactionRng = math.Random();
  int _nextReactionId = 0;
  String? get reaction => reactions.isEmpty
      ? null
      : '${reactions.last.name}  ${reactions.last.emoji}';
  final boardCursor = ValueNotifier<JsonMap?>(null);
  int get boardRevision => _boardRevision;
  bool boardOpen = false, _loadingBoard = false;
  int _boardEpoch = 0, _boardRevision = -1, _boardNotice = -1;
  int _pendingBoardActions = 0;
  int _handUpdates = 0, _permissionUpdates = 0;
  final _boardEvents = <int, (String, JsonMap)>{};
  bool get canDraw =>
      host ||
      boardPermission['open'] == true ||
      (boardPermission['editors'] as List? ?? []).contains(self);
  void toggleTheme() {
    darkMode = !darkMode;
    writePreference('darkMode', '$darkMode');
    _notify();
  }

  void dismissEnded() {
    lastMeeting = null;
    _notify();
  }

  void forgetMeeting(String code) {
    meetingHistory.removeWhere((r) => r['code'] == code);
    _saveHistory();
    _notify();
  }

  void clearMeetingHistory() {
    meetingHistory = [];
    _saveHistory();
    _notify();
  }

  void _saveHistory() {
    if (user != null) {
      writePreference('history-${user!['id']}', jsonEncode(meetingHistory));
    }
  }

  void _loadHistory() {
    try {
      meetingHistory = (jsonDecode(
        readPreference('history-${user!['id']}') ?? '[]',
      ) as List).cast<JsonMap>();
    } catch (_) {
      meetingHistory = [];
    }
  }

  bool _current(int epoch) => !disposed && room != null && epoch == _roomEpoch;

  Future<void> syncInteractions() async {
    final sent = DateTime.now().millisecondsSinceEpoch;
    final epoch = _roomEpoch,
        hands = _handUpdates,
        permissions = _permissionUpdates;
    final data = await signal.request('INTERACTION_SYNC', {
      'includeBoard': false,
    });
    if (!_current(epoch)) return;
    if (data['game'] case final JsonMap state) _applyGame(state, sent: sent);
    if (data['recording'] != null) {
      _applyRecording(data['recording'] as JsonMap);
    }
    if (_handUpdates == hands) {
      raisedHands = (data['hands'] as List).cast<String>();
    }
    if (_permissionUpdates == permissions) {
      boardPermission = data['wb'] as JsonMap;
    }
    _notify();
  }

  Future<void> setBoardOpen(bool open) async {
    if (open == boardOpen) return;
    boardOpen = open;
    _resetBoard();
    if (open) {
      await _loadBoard();
    } else if (room != null && signal.connected && !disposed) {
      await signal.request('INTERACTION_SYNC', {
        'includeBoard': false,
        'boardOnly': true,
        ..._boardView,
      });
    }
  }

  JsonMap get _boardView => {
    'watchBoard': boardOpen,
    'boardViewVersion': _boardEpoch,
  };

  void boardVisible(bool visible) => _background(setBoardOpen(visible));

  void _resetBoard() {
    _boardEpoch++;
    _boardRevision = -1;
    _loadingBoard = false;
    _pendingBoardActions = 0;
    _boardEvents.clear();
    strokes = [];
  }

  Future<void> _loadBoard() async {
    if (!boardOpen || room == null || _loadingBoard) return;
    final epoch = _boardEpoch;
    _loadingBoard = true;
    try {
      for (var attempt = 0; attempt < 3; attempt++) {
        final next = <JsonMap>[];
        var after = 0;
        int? revision;
        while (true) {
          final result = await signal.request('INTERACTION_SYNC', {
            'after': after,
            'boardOnly': true,
            if (after == 0) ..._boardView,
          });
          if (disposed || epoch != _boardEpoch) return;
          revision ??= result['boardRevision'] as int;
          if (revision != result['boardRevision']) break;
          next.addAll((result['strokes'] as List).cast<JsonMap>());
          if (result['done'] != false) {
            strokes = next;
            _boardRevision = revision;
            _boardEvents.removeWhere((r, _) => r <= _boardRevision);
            _drainBoardEvents();
            if (_boardEvents.isEmpty && _boardRevision >= _boardNotice) return;
            break;
          }
          final cursor = result['next'] as int;
          if (cursor <= after) {
            throw const MeetingException('INVALID_BOARD_PAGE');
          }
          after = cursor;
        }
      }
      throw const MeetingException(
        'BOARD_CHANGED',
        'Bảng đang thay đổi. Hãy mở lại để tải bản mới nhất.',
      );
    } finally {
      if (epoch == _boardEpoch) {
        _loadingBoard = false;
        _boardEvents.clear();
        _notify();
      }
    }
  }

  Future<void> _boardEvent(String type, JsonMap body) async {
    if (body['layer'] != null && body['layer'] != 'board') return;
    final revision = body['boardRevision'] as int;
    if (!boardOpen || type == 'WB_CHANGED') {
      if (revision > _boardNotice) _boardNotice = revision;
      if (boardOpen && revision > _boardRevision) await _loadBoard();
      return;
    }
    if (revision <= _boardRevision) return;
    _boardEvents[revision] = (type, body);
    if (_loadingBoard) return;
    _drainBoardEvents();
    if (roomForeground) _notify();
    if (_boardEvents.isNotEmpty && _pendingBoardActions == 0) {
      await _loadBoard();
    }
  }

  void _drainBoardEvents() {
    while (true) {
      final event = _boardEvents.remove(_boardRevision + 1);
      if (event == null) return;
      _applyBoardEvent(event.$1, event.$2);
    }
  }

  void _applyBoardEvent(String type, JsonMap body) {
    final index = strokes.indexWhere((s) => s['id'] == body['id']);
    switch (type) {
      case 'WB_STROKE':
        if (index < 0) {
          strokes.add(body);
        } else {
          strokes[index] = {
            ...strokes[index],
            'pts': [...strokes[index]['pts'], ...body['pts']],
          };
        }
      case 'WB_TEXT_UPDATED':
        if (index >= 0) {
          final x = body['x'] as num, y = body['y'] as num;
          strokes[index] = {
            ...strokes[index],
            'text': body['text'],
            'pts': [
              x,
              y,
              if (body['w'] != null) ...[x + body['w'], y + body['h']],
            ],
          };
        }
      case 'WB_UNDONE':
        if (index >= 0) strokes.removeAt(index);
      case 'WB_CLEARED':
        strokes.clear();
    }
    if (body['layer'] != 'screen') {
      _boardRevision = body['boardRevision'] as int;
    }
  }

  Future<void> setHand() async {
    assistant.vision.manual();
    await signal.request('HAND_SET', {'raised': !raisedHands.contains(self)});
  }

  void _clearReactions() {
    for (final timer in _reactionTimers.values) {
      timer.cancel();
    }
    _reactionTimers.clear();
    reactions.clear();
  }

  void _showReaction(String kind, String? participant) {
    if (reactions.length >= 30) return;
    final name = participant == self
        ? 'Bạn'
        : participants
                  .where((p) => p['participantId'] == participant)
                  .firstOrNull?['displayName'] ??
              'Thành viên';
    final id = ++_nextReactionId;
    final emoji = reactionEmojis[kind] ?? '👍';
    reactions.add(
      MeetingReaction(
        id: id,
        name: name,
        kind: kind,
        emoji: emoji,
        x: 0.1 + 0.8 * _reactionRng.nextDouble(),
      ),
    );
    _reactionTimers[id] = Timer(const Duration(milliseconds: 2600), () {
      _reactionTimers.remove(id);
      reactions.removeWhere((r) => r.id == id);
      _notify();
    });
    _notify();
  }

  Future<void> sendReaction(String kind) async {
    await signal.request('REACTION_SEND', {'kind': kind});
    _showReaction(kind, self);
  }

  Future<void> screenAction(String action, [JsonMap body = const {}]) async {
    final epoch = _roomEpoch;
    final result = await signal.request(action, {
      'layer': 'screen',
      ...body,
      if (action == 'WB_STROKE') 'returnChange': true,
    });
    if (!_current(epoch) || result['changed'] == false || result['id'] == '') {
      return;
    }
    await _boardEvent(
      switch (action) {
        'WB_UNDO' => 'WB_UNDONE',
        'WB_CLEAR' => 'WB_CLEARED',
        _ => action,
      },
      {
        'layer': 'screen',
        if (action == 'WB_STROKE') 'pts': body['pts'],
        ...result,
      },
    );
  }

  String? lastBoardUndo;
  Future<void> boardAction(String action, [JsonMap body = const {}]) async {
    final epoch = _boardEpoch;
    if (action == 'WB_UNDO') lastBoardUndo = null;
    _pendingBoardActions++;
    try {
      final change = await signal.request(action, {
        'layer': 'board',
        ...body,
        if (action == 'WB_STROKE') 'returnChange': true,
      });
      if (epoch != _boardEpoch ||
          !boardOpen ||
          action == 'WB_PERMISSION' ||
          change['changed'] == false ||
          (action == 'WB_UNDO' && change['id'] == '')) {
        return;
      }
      if (action == 'WB_UNDO') lastBoardUndo = change['id'] as String?;
      if (change['boardRevision'] == null) {
        await _loadBoard(); // Compatibility with a server returning an empty acknowledgement.
        return;
      }
      await _boardEvent(switch (action) {
        'WB_UNDO' || 'WB_ERASE' => 'WB_UNDONE',
        'WB_CLEAR' => 'WB_CLEARED',
        'WB_TEXT_UPDATE' => 'WB_TEXT_UPDATED',
        _ => action,
      }, action == 'WB_STROKE' ? {'pts': body['pts'], ...change} : change);
    } on MeetingException catch (failure) {
      if (failure.code == 'REQUEST_TIMEOUT' &&
          epoch == _boardEpoch &&
          boardOpen) {
        await _loadBoard();
      }
      rethrow;
    } finally {
      if (epoch == _boardEpoch &&
          --_pendingBoardActions == 0 &&
          _boardEvents.isNotEmpty) {
        await _loadBoard();
      }
    }
  }

  Future<void> loadDocument() async {
    final expected = signal.roomId;
    final result = await signal.request('DOC_GET', {});
    if (expected == signal.roomId && room != null) _updateNotes(result);
    _notify();
  }

  Future<JsonMap> saveDocument(String title, String text, int revision) async {
    final epoch = _roomEpoch;
    final result = await signal.request('DOC_SAVE', {
      'format': 1,
      'title': title,
      'text': text,
      'revision': revision,
    });
    if (epoch != _roomEpoch) return result;
    _updateNotes(result);
    _notify();
    if (result['accepted'] == false) {
      throw const MeetingException(
        'DOCUMENT_CONFLICT',
        'Tài liệu vừa được người khác cập nhật. Bản nháp của bạn vẫn được giữ; hãy tải bản mới trước khi lưu.',
      );
    }
    return result;
  }

  AppController(
    this.api, {
    SignalingClient? signaling,
    MeetingMedia? meetingMedia,
  }) : signal = signaling ?? SignalingClient() {
    media = meetingMedia ?? createMedia(signal, api);
    files = FileService(api);
    directFiles = DirectFiles(signal, api);
    media.addListener(_notify);

    signal.onDisconnected = () {
      if (roomForeground) effectPermission(false, false);
      if (!disposed && user != null) unawaited(_recover());
    };
    _events = signal.events.listen((message) {
      unawaited(
        _event(message).catchError((Object failure) {
          error = describe(failure);
          _notify();
        }),
      );
    });
  }
  int get sideCount => switch (roomType) {
    'MEETING' => switch (meetingLayout) {
      'top' || 'bottom' => 5,
      'float' => 1,
      _ => 3,
    },
    'PERSONAL' => 2,
    'SOCIAL' =>
      sharing
          ? 5
          : participants.length > 12
          ? 11
          : 12,
    'CLASSROOM' => 3,
    'WEBINAR' => 5,
    _ => 1,
  };
  String? get focusedParticipant =>
      meetingStage?['primary'] as String? ??
      room?['hostParticipantId'] as String?;
  List<JsonMap> get stageMembers {
    final order = (meetingStage?['order'] as List? ?? []).cast<String>();
    final ranked = List<JsonMap>.of(participants);
    ranked.sort((a, b) {
      int index(JsonMap p) {
        final n = order.indexOf(p['participantId']);
        return n < 0 ? 1000 + participants.indexOf(p) : n;
      }

      return index(a).compareTo(index(b));
    });
    if (gallery) {
      final seats = ranked.take(sideCount).toSet();
      return participants.where(seats.contains).toList();
    }
    return ranked
        .where((p) => sharing || p['participantId'] != focusedParticipant)
        .take(sideCount)
        .toList();
  }

  void _applyViewport() {
    media.personalRoom(
      roomType == 'PERSONAL',
      participants.length == 2,
      sharing,
    );
    final members = stageMembers;
    final focus = sharing || gallery ? null : focusedParticipant;
    media.visibleVideos(
      {?focus, for (final p in members) p['participantId'] as String},
      focus,
      !gallery
          ? 'low'
          : members.length <= 2
          ? 'high'
          : members.length <= 6
          ? 'mid'
          : 'low',
    );
  }

  void _stageUpdate(JsonMap data) {
    if ((data['revision'] as int? ?? 0) <
        (meetingStage?['revision'] as int? ?? -1)) {
      return;
    }
    meetingStage = data;
    _applyViewport();
    _notify();
  }

  Future<void> _watchStage() async {
    final epoch = _roomEpoch;
    final data = await signal.request('STAGE_WATCH', {});
    if (_current(epoch)) _stageUpdate(data);
  }

  bool get host => room != null && room!['hostParticipantId'] == self;
  void _updateEffects() {
    if (!roomForeground) return;
    effectPermission(
      signal.connected &&
          participants.any(
            (p) =>
                p['participantId'] == self &&
                (host || p['stickersAllowed'] == true),
          ),
      false,
    );
  }
  List<JsonMap> get participants =>
      (room?['participants'] as List? ?? []).cast<JsonMap>();
  int? get databaseRoom =>
      (room?['collaborationRoom'] as JsonMap?)?['id'] as int?;
  JsonMap? get admissionState => admission?['state'] as JsonMap?;
  void _notify() {
    if (!disposed) notifyListeners();
  }

  void clearError() {
    error = null;
    _notify();
  }

  void clearInfo() {
    info = null;
    _notify();
  }

  // Whiteboard edits must not disable the meeting controls.
  Future<void> performBoardEdit(Future<void> Function() action) async {
    final epoch = _boardEpoch;
    try {
      await action();
    } catch (failure) {
      if (epoch == _boardEpoch && boardOpen) {
        error = describe(failure);
        _notify();
      }
    }
  }

  Future<void> perform(Future<void> Function() action) async {
    if (busy) return;
    busy = true;
    error = null;
    info = null;
    _notify();
    try {
      await action();
    } catch (failure) {
      error = describe(failure);
    } finally {
      busy = false;
      _notify();
    }
  }

  Future<void> initialize() async {
    final saved = readPreference(_sessionKey);
    if (saved != null && saved.isNotEmpty) {
      config = await api.request('config');
      api.token = saved;
      try {
        await account('RESUME_SESSION', {});
      } on MeetingException catch (failure) {
        if ([
          'SESSION_INVALID',
          'SESSION_EXPIRED',
          'AUTH_REQUIRED',
        ].contains(failure.code)) {
          _forgetSession();
          user = null;
          _notify();
          return;
        }
        rethrow;
      }
      if (user == null) throw const MeetingException('SESSION_INVALID');
      _loadHistory();
      await _restoreLobby();
      await connect();
    } else {
      unawaited(_prefetchConfig());
    }
    _notify();
  }

  // Signing in only needs /auth. A slow public config fetch must not disable the form.
  Future<void> _prefetchConfig() async {
    try {
      final settings = await api.request('config');
      if (!disposed) config ??= settings;
    } catch (_) {
      // connect() will fetch the config if it is still missing after sign-in.
    }
  }

  String get _sessionKey => 'session-${api.base.origin}';
  void _forgetSession() {
    application = {};
    writePreference(_sessionKey, '');
    api.token = null;
  }

  Future<JsonMap> account(String action, JsonMap body) async {
    final result = await api.request(
      'auth',
      body: {
        'action': action,
        ...body,
        'clientInfo': 'MiniMeeting Flutter Web',
      },
    );
    if (result['user'] != null &&
        (action == 'LOGIN' ||
            action == 'RESUME_SESSION' ||
            api.token != null)) {
      user = result['user'] as JsonMap;
    }
    _notify();
    return result;
  }

  Future<void> login(String username, String password) async {
    final result = await account('LOGIN', {
      'username': username,
      'password': password,
    });
    api.token = result['token'] as String;
    writePreference(_sessionKey, api.token!);
    _forgetLobby();
    _loadHistory();
    await _restoreLobby();
    lastMeeting = null;
    await connect();
  }

  Future<void> connect() async {
    config ??= await api.request('config');
    final override = const String.fromEnvironment('SIGNALING_URL');
    final uri = Uri.parse(
      override.isEmpty ? config!['signalingUrl'] as String : override,
    );
    if (uri.scheme != 'wss') throw const MeetingException('WSS_REQUIRED');
    await signal.connect(uri, api.token!);
    unawaited(syncApplication());
    await watchCatalog();
    unawaited(syncInbox());
    _notify();
    prepareAssistantVoice();
  }

  Future<void> watchCatalog() async {
    catalogLoading = true;
    catalogFailed = false;
    _notify();
    try {
      final result = await signal.request('ROOM_CATALOG_WATCH', {
        'limit': 50,
        'recent': true,
      });
      _applyCatalog(result);
      catalogLoaded = true;
    } catch (_) {
      catalogFailed = true;
      rethrow;
    } finally {
      catalogLoading = false;
      _notify();
    }
  }

  void _applyCatalog(JsonMap body) {
    final previewIds = <int>{};
    final next = <int, JsonMap>{
      if (body['snapshot'] != true)
        for (final room in catalog) room['id'] as int: room,
    };
    for (final item in (body['rooms'] as List? ?? []).cast<JsonMap>()) {
      next[item['id'] as int] = item;
      // A cached preview can appear before the catalog grants avatar access.
      // Revalidate on first connection and explicit refresh, once per account.
      if (body['snapshot'] == true) {
        for (final member
            in (item['participants'] as List? ?? []).whereType<JsonMap>()) {
          final id = member['userId'] as int?;
          if (id != null && id != user?['id']) previewIds.add(id);
        }
      }
    }
    for (final id in [
      ...(body['removed'] as List? ?? []),
      ...(body['evicted'] as List? ?? []),
    ]) {
      next.remove(id);
    }
    cleaningRooms = (body['cleaning'] as List? ?? []).cast<int>().toSet();
    catalog = next.values.toList();
    for (final id in previewIds) {
      _avatarLoads.remove(id);
      unawaited(loadAvatar(id));
    }
    unawaited(_lobbyCache?.save('rooms', {'rooms': catalog}));
    _notify();
  }

  List<JsonMap> inboxItems = [];
  int unread = 0, _inboxRevision = 0;
  bool moreInbox = false, inboxFailed = false;
  Future<void> syncInbox({bool older = false}) async {
    final revision = ++_inboxRevision;
    try {
      final page = await signal.request('INBOX_SYNC', {
        if (older && inboxItems.isNotEmpty) 'before': inboxItems.last['id'],
      });
      if (revision != _inboxRevision) return;
      final items = (page['items'] as List).cast<JsonMap>();
      inboxItems = older ? [...inboxItems, ...items] : items;
      unread = page['unread'] as int;
      final id = user?['id'] as int?;
      final version = page['avatarVersion'] as String?;
      if (id != null && version != null && version != _selfVersion) {
        _selfVersion = version;
        _avatarLoads.remove(id);
        unawaited(loadAvatar(id));
      }
      moreInbox = page['more'] == true;
      inboxFailed = false;
    } catch (_) {
      if (revision == _inboxRevision) inboxFailed = true;
    }
    _notify();
  }

  Future<void> updateInbox({int? id, bool delete = false}) async {
    await signal.request(delete ? 'INBOX_DELETE' : 'INBOX_READ', {
      if (id == null) 'all': true else 'id': id,
    });
  }

  String? _selfVersion;
  final avatars = <int, Uint8List?>{};
  final _avatarLoads = <int, Future<void>>{};
  int? personId(JsonMap person) {
    if (person['participantId'] == self) return user?['id'] as int?;
    final index = participants.indexOf(person);
    final identities = room?['collaborationRoom']?['participants'] as List?;
    return index >= 0 && identities != null && index < identities.length
        ? identities[index]['userId'] as int?
        : null;
  }

  Future<void> loadAvatar(int id) => _avatarLoads.putIfAbsent(id, () async {
    final cache = _lobbyCache;
    if (cache == null || api.token == null) return;
    try {
      final own = user?['id'] == id;
      final expected = _selfVersion;
      final saved = await cache.read('avatar/$id', const Duration(days: 30));
      if (cache != _lobbyCache || own && expected != _selfVersion) return;
      if (own && expected == '') {
        await _cacheAvatar(id, {'version': ''});
        return;
      }
      if (cache != _lobbyCache) return;
      if (saved?['image'] is String) {
        avatars[id] = base64Decode(saved!['image']);
        _notify();
      }
      if (own && (expected == null || saved?['version'] == expected)) return;
      final data = await api.avatar(
        'get',
        target: id,
        version: saved?['version'] ?? '',
      );
      if (cache != _lobbyCache) return;
      if (own && expected != _selfVersion) return;
      if (data['version'] != saved?['version']) {
        await _cacheAvatar(id, data);
      }
    } catch (_) {
      // An unavailable image should not block joining.
    } finally {
      if (cache == _lobbyCache) avatars.putIfAbsent(id, () => null);
    }
  });

  Future<void> _cacheAvatar(int id, JsonMap data) async {
    avatars[id] = data['image'] == null ? null : base64Decode(data['image']);
    _notify();
    await _lobbyCache?.save('avatar/$id', data);
  }

  Future<void> setAvatar(Uint8List? bytes) async {
    final id = user!['id'] as int;
    await _avatarLoads[id];
    final data = await api.avatar(
      bytes == null ? 'delete' : 'upload',
      image: bytes,
    );
    if (user?['id'] == id) {
      _selfVersion = data['version'];
      await _cacheAvatar(id, data);
    }
  }

  Future<void> invite(String emails) async {
    final result = await signal.request('INVITE_MEMBERS', {
      'emails': emails.trim(),
    });
    info =
        'Đã mời ${result['sent']} người. Bỏ qua ${result['skipped']} địa chỉ.';
    _notify();
  }

  Future<void> createRoom(
    String name,
    String pin, {
    String roomType = 'MEETING',
    String emails = '',
  }) async {
    final owner = user?['id'];
    final result = await api.request(
      'rooms',
      requestId: newId(),
      body: {
        'name': name,
        'pin': pin,
        'locked': false,
        'roomType': roomType,
      },
    );
    final created = result['room'] as JsonMap;
    _rememberType(owner, created['joinCode'], roomType);
    await joinRoom(created['joinCode'] as String, pin);
    if (emails.trim().isNotEmpty) {
      try {
        await invite(emails);
      } catch (_) {
        warning('Đã tạo phòng. Hãy thử mời lại trong mục Thành viên.');
      }
    }
  }

  Future<void> reopenRoom(String code) async {
    if (!signal.connected) await connect();
    final JsonMap preview;
    try {
      final result = await signal.request('REOPEN_ROOM', {'joinCode': code});
      preview = result['room'] as JsonMap;
    } on MeetingException catch (failure) {
      // The catalog may lag behind a successful reopen on another device.
      if (failure.code != 'ROOM_ALREADY_ACTIVE') rethrow;
      final result = await signal.request('LOOKUP_ROOM', {
        'joinCode': code,
        'pin': '',
      });
      await _joinPreview(result['preview'] as JsonMap, code, '');
      return;
    }
    await _joinPreview(preview, preview['joinCode'] as String, '');
  }

  Future<void> joinRoom(String code, String pin, {String? invitationId}) async {
    if (!signal.connected) await connect();
    final result = await api.request(
      'rooms',
      body: {
        'action': 'LOOKUP_ROOM',
        'joinCode': code,
        'pin': pin,
        'invitationId': ?invitationId,
      },
    );
    await _joinPreview(result['preview'] as JsonMap, code, pin, invitationId);
  }

  Future<void> _joinPreview(
    JsonMap preview,
    String code,
    String pin, [
    String? invitationId,
  ]) async {
    pendingRoom = preview['roomId'] as String;
    signal.roomId = pendingRoom;
    try {
      await _joinRequest('JOIN_ROOM', {
        ..._boardView,
        'invitationId': ?invitationId,
        'joinCode': code,
        'pin': pin,
        'mic': false,
        'camera': false,
      });
    } on MeetingException catch (failure) {
      if (failure.code != 'APPROVAL_PENDING') {
        pendingRoom = null;
        signal.roomId = null;
        rethrow;
      }
      waiting = true;
      _admissionTimer?.cancel();
      _admissionTimer = Timer(const Duration(minutes: 5), () {
        if (waiting) unawaited(_clearRoom());
      });
      unawaited(_checkAdmission());
      info = 'Đang chờ chủ phòng duyệt. Bạn có thể hủy yêu cầu.';
      _notify();
    }
  }

  bool _checkingAdmission = false, _admissionAgain = false;
  Future<void> _checkAdmission() async {
    _admissionAgain = true;
    if (_checkingAdmission || !waiting || !signal.connected) return;
    _checkingAdmission = true;
    _admissionAgain = false;
    try {
      await _joinRequest('ADMISSION_STATUS', {});
    } on MeetingException catch (failure) {
      if (failure.code != 'APPROVAL_PENDING') {
        error = describe(failure);
        await _clearRoom();
      }
    } finally {
      _checkingAdmission = false;
      if (_admissionAgain && waiting) unawaited(_checkAdmission());
      _notify();
    }
  }

  Future<void> _joinRequest(String type, JsonMap body) async {
    final early = <JsonMap>[];
    _joiningDeltas = early;
    final JsonMap result;
    try {
      result = await signal.request(type, body);
      if (!identical(_joiningDeltas, early) || disposed) return;
    } finally {
      if (identical(_joiningDeltas, early)) _joiningDeltas = null;
    }
    final joined = result['join'] as JsonMap;
    final resumed = room != null;
    _resetRoomSync();
    final epoch = _roomEpoch;
    room = joined['room'] as JsonMap;
    _applyViewport();
    if (!resumed) joinedAt = DateTime.now();
    lastMeeting = null;
    self = joined['selfParticipantId'] as String;
    _updateEffects();
    signal.roomId = room!['roomId'] as String;
    pendingRoom = null;
    waiting = false;
    _admissionTimer?.cancel();
    messages = [];
    unreadChat = 0;
    incomingChat = null;
    roomFiles = [];
    admission = null;
    for (final change in early) {
      await _roomUpdate(change, fetchAdmission: false);
      if (!_current(epoch)) return;
    }
    _notify();
    await Future.wait(
      [
        refreshHistory(),
        refreshAdmission(),
        refreshFiles(),
        _watchStage(),
        _watchMedia(),
        syncInteractions(),
        screenInk.sync(_requestScreenInk),
        if (boardOpen) _loadBoard(),
      ].map(
        (work) => work.catchError((Object failure) {
          if (_current(epoch)) error = describe(failure);
        }),
      ),
    );
    if (!_current(epoch)) return;
    _notify();
    if (!resumed && roomForeground) {
      for (final kind in [if (startMic) 'AUDIO', if (startCamera) 'VIDEO']) {
        try {
          await media.toggle(kind);
        } catch (failure) {
          error = describe(failure);
        }
      }
    }
  }

  void _resetRoomSync() {
    screenInk.reset();
    gamePending = false;
    _fileVersion = -1;
    _fileChanges++;
    _fileMetadata = {};
    _joiningDeltas = null;
    directFiles.close();
    _backupFiles.clear();
    _backingUp.clear();
    _attemptedBackups.clear();
    _failedBackups.clear();
    directOffers = [];
    meetingStage = null;
    _roomEpoch++;
    _roomGap = -1;
    _refreshing = false;
    _mediaRetry?.cancel();
    _mediaRevision = -1;
    _loadingHistory = false;
    hasOlderMessages = false;
    _boardNotice = -1;
    _resetBoard();
  }

  Future<void> _watchMedia([int attempt = 0]) async {
    final epoch = _roomEpoch;
    try {
      final state = await signal.request('MEDIA_WATCH', {});
      if (_current(epoch)) _mediaSources(state);
    } on MeetingException catch (failure) {
      if (!_current(epoch) || !signal.connected || _mediaRevision >= 0) return;
      if (!const {
        'SERVER_BUSY',
        'REQUEST_TIMEOUT',
        'RATE_LIMIT',
        'ENGINE_UNAVAILABLE',
        'MEDIA_NOT_READY',
        'SERVICE_UNAVAILABLE',
        'MEDIA_BUSY',
        'MEDIA_CONTROL_FAILED',
        'ENGINE_CHANGED',
        'SERVER_ERROR',
      }.contains(failure.code)) {
        rethrow;
      }
      final delay = 1 << attempt.clamp(0, 5);
      _mediaRetry = Timer(Duration(seconds: delay), () {
        if (_current(epoch) && signal.connected) {
          _background(_watchMedia(attempt + 1));
        }
      });
    }
  }

  void _mediaSources(JsonMap state) {
    if (state['generation'] != signal.serverGeneration ||
        state['snapshot'] != true) {
      return;
    }
    final revision = state['revision'] as int;
    if (revision <= _mediaRevision) return;
    _mediaRetry?.cancel();
    _mediaRevision = revision;
    media.sourcePolicy(state);
    _background(media.reconcile(state['sources'] as JsonMap));
  }

  void _background(Future<void> work) {
    final epoch = _roomEpoch;
    unawaited(
      work.catchError((Object failure) {
        if (_current(epoch)) {
          error = describe(failure);
          _notify();
        }
      }),
    );
  }

  Future<void> _roomUpdate(JsonMap body, {bool fetchAdmission = true}) async {
    if (room == null) return;
    final before = room!['revision'] as int;
    final wasHost = host;
    final snapshot = body['room'] as JsonMap?,
        delta = body['delta'] as JsonMap?;
    final revision = (snapshot ?? delta ?? body)['revision'] as int?;
    if (revision == null || revision <= before) return;
    if (snapshot != null) {
      room = snapshot;
    } else if (delta != null && revision == before + 1) {
      room = applyRoomDelta(room!, delta);
      if (delta['removed'] != null) {
        raisedHands = raisedHands.where((p) => p != delta['removed']).toList();
      }
    } else {
      if (revision > _roomGap) _roomGap = revision;
      if (_refreshing) return;
      _refreshing = true;
      final epoch = _roomEpoch;
      try {
        while (_current(epoch) && (room!['revision'] as int) < _roomGap) {
          final state = await signal.request('GET_ROOM', {});
          if (!_current(epoch)) return;
          await _roomUpdate(state, fetchAdmission: fetchAdmission);
        }
      } finally {
        if (_current(epoch)) _refreshing = false;
      }
      return;
    }
    _updateEffects();
    _applyViewport();
    directFiles.retain(
      participants
          .where((p) => p['mediaState']?['disconnected'] != true)
          .map((p) => p['participantId'] as String),
    );
    if (!host) admission = null;

    _notify();
    if (!wasHost && host && fetchAdmission) await refreshAdmission();
  }

  Future<void> roomCommand(String type, JsonMap body) async {
    final epoch = _roomEpoch;
    final update = await signal.request(type, {
      ...body,
      'sinceRevision': room!['revision'],
    });
    if (_current(epoch)) await _roomUpdate(update);
  }

  static const _chatPage = 50, _chatLimit = 500;
  Future<void> refreshHistory({bool older = false}) async {
    if (room == null || _loadingHistory || (older && !hasOlderMessages)) return;
    _loadingHistory = true;
    final epoch = _roomEpoch;
    try {
      final result = await signal.request('CHAT_HISTORY', {
        'limit': _chatPage,
        if (older && messages.isNotEmpty) 'beforeId': messages.first['id'],
      });
      if (!_current(epoch)) return;
      final page = (result['messages'] as List).cast<JsonMap>();
      final byId = {
        for (final m in [...page, ...messages]) m['id'] as int: m,
      };
      final ids = byId.keys.toList()..sort();
      messages = ids
          .skip((ids.length - _chatLimit).clamp(0, ids.length))
          .map((id) => byId[id]!)
          .toList();
      hasOlderMessages =
          page.length == _chatPage && messages.length < _chatLimit;
    } catch (_) {
      if (_current(epoch)) hasOlderMessages = true;
      rethrow;
    } finally {
      if (_current(epoch)) {
        _loadingHistory = false;
        _notify();
      }
    }
  }

  void loadOlderMessages() => _background(refreshHistory(older: true));

  int unreadChat = 0;
  JsonMap? incomingChat;
  DateTime? chatNoticeUntil;
  void readChat() {
    if (unreadChat == 0) return;
    unreadChat = 0;
    incomingChat = null;
    _notify();
  }

  void _chatMessage(JsonMap message, {bool live = false}) {
    final id = message['id'] as int;
    if (messages.isEmpty || id > (messages.last['id'] as int)) {
      messages.add(message);
    } else {
      final index = messages.indexWhere((m) => (m['id'] as int) >= id);
      if (messages[index]['id'] == id) return;
      messages.insert(index, message);
    }
    if (live &&
        (user == null || message['userId'] != user?['id']) &&
        !recovering) {
      assistant.chat(message);
      unreadChat++;
      incomingChat = message;
      if (readPreference('chat-notices') != 'false') {
        chatNoticeUntil = DateTime.now().add(const Duration(seconds: 4));
        if (readPreference('desktop-notices') == 'true') {
          desktopNotice('MiniMeeting', 'Có tin nhắn mới trong phòng.');
        }
      } else {
        chatNoticeUntil = null;
        incomingChat = null;
      }
    }
    if (messages.length > _chatLimit) messages.removeAt(0);
    if (messages.length == _chatLimit) hasOlderMessages = false;
    _notify();
  }

  Future<void> sendChat(String content, {String? nonce}) async {
    final epoch = _roomEpoch;
    final id = nonce ?? newId();
    JsonMap ack;
    try {
      ack = await signal.request('CHAT_SEND', {
        'content': content,
        'clientMessageId': id,
      }, id: id);
    } on MeetingException catch (failure) {
      if (!_current(epoch) ||
          !signal.connected ||
          !const {
            'REQUEST_TIMEOUT',
            'CHAT_OUTCOME_UNKNOWN',
            'CONNECTION_CLOSED',
          }.contains(failure.code)) {
        rethrow;
      }
      final result = await signal.request('CHAT_STATUS', {
        'clientMessageIds': [id],
      });
      final found = (result['messages'] as List).cast<JsonMap>();
      if (found.isEmpty) rethrow;
      ack = found.single;
    }
    if (_current(epoch)) {
      _chatMessage({
        ...ack,
        'content': content.trim(),
        'userId': user?['id'],
        'displayName': user?['displayName'],
      });
    }
  }

  void _admissionUpdate(JsonMap state) {
    if (!host ||
        (state['version'] as int) <= (admission?['version'] as int? ?? -1)) {
      return;
    }
    admission = state;
    _notify();
  }

  Future<void> refreshAdmission() async {
    if (!host) return;
    final epoch = _roomEpoch;
    final result = await signal.request('GET_ADMISSION_VIEW', {});
    if (_current(epoch)) _admissionUpdate(result['admission'] as JsonMap);
  }

  Future<void> control(String action, {int target = 0, bool? approval}) async {
    await api.request(
      'room-control',
      body: {
        'action': action,
        'roomId': databaseRoom,
        'ticket': self,
        'target': target,
        'approval': ?approval,
        'omitMembers': true,
      },
    );
  }

  Future<void> lockRoom() =>
      roomCommand('SET_LOCKED', {'locked': room!['locked'] != true});

  Future<void> kick(String participant) =>
      roomCommand('KICK', {'targetParticipantId': participant});

  Future<void> refreshFiles() async {
    if (databaseRoom == null) return;
    final request = ++_fileListRequest, epoch = _roomEpoch;
    for (var attempt = 0; attempt < 3; attempt++) {
      final changes = _fileChanges;
      final entries = <String, JsonMap>{};
      var offset = 0, version = -1;
      try {
        while (true) {
          final page = await signal.request('FILES_WATCH', {
            'offset': offset,
            if (version >= 0) 'version': version,
          });
          if (!_current(epoch) || request != _fileListRequest) return;
          version = page['version'] as int;
          for (final value in page['files'] as List) {
            final file = value as JsonMap;
            entries["${file['transport']}:${file['id']}"] = file;
          }
          if (page['more'] != true) break;
          final next = page['next'] as int;
          if (next <= offset) throw const MeetingException('INVALID_FILE_PAGE');
          offset = next;
        }
      } on MeetingException catch (failure) {
        if (failure.code == 'FILE_VERSION_GAP') continue;
        rethrow;
      }
      if (changes != _fileChanges) continue;
      _fileMetadata = entries;
      _fileVersion = version;
      _showFiles();
      return;
    }
    throw const MeetingException('FILE_VERSION_GAP');
  }

  Future<void> sendFile(Future<bool?> Function(String) confirmBackup) async {
    final epoch = _roomEpoch;
    final file = await pickFile(maxWebFileBytes);
    if (file == null || !_current(epoch)) return;
    final storedLimit = config?['maxWebStoredFileBytes'] as int? ?? 0;
    final backup = signal.fileBackup && file.size <= storedLimit
        ? await confirmBackup(file.name)
        : false;
    if (backup == null || !_current(epoch)) return;
    final checksum = await fileHash(file.size, file.read);
    if (!_current(epoch)) return;
    final id = newId();
    directFiles.add(id, file);
    if (backup) _backupFiles[id] = file;
    try {
      await signal.request('P2P_RTC_SHARE', {
        'shareId': id,
        if (backup) 'backup': true,
        'name': file.name,
        'mimeType': file.mimeType,
        'sizeBytes': file.size,
        'checksum': checksum,
      });
      // The versioned room event installs the new offer.
    } catch (_) {
      _backupFiles.remove(id);
      directFiles.remove(id);
      if (_current(epoch)) {
        await signal.request('P2P_RTC_UNSHARE', {'shareId': id});
      }
      rethrow;
    }
  }

  Future<void> _uploadBackup(JsonMap body) async {
    final epoch = _roomEpoch;
    final id = body['shareId'] as String;
    final file = _backupFiles[id];
    final room = signal.roomId;
    if (room == null || databaseRoom == null || file == null || !_backingUp.add(id)) return;
    info = 'Đang lưu tạm ${file.name} cho phòng.';
    _notify();
    try {
      final retry = !_attemptedBackups.add(id);
      await files.upload(
        databaseRoom!, room, file,
        transferId: id,
        resume: retry,
        batches: config?['webUploadBatches'] == true,
        current: () => _current(epoch),
      );
      if (!_current(epoch)) return;
      _backupFiles.remove(id);
      success('Đã lưu tạm ${file.name} đến khi đóng phòng.');
    } catch (failure) {
      if (!_current(epoch)) return;
      if (failure is MeetingException && failure.code == 'TRANSFER_NOT_FOUND') {
        _attemptedBackups.remove(id);
      }
      error = describe(failure);
      try {
        await signal.request('P2P_RTC_BACKUP_FAILED', {'fileId': body['fileId']});
      } catch (_) {}
    } finally {
      _backingUp.remove(id);
      if (_current(epoch)) _notify();
    }
  }

  Future<JsonMap> _awaitBackup(JsonMap file, int epoch) async {
    final id = file['id'] as int;
    const unavailable = MeetingException(
      'P2P_UNAVAILABLE', 'Không kết nối được với người gửi và chưa có bản lưu tạm.',
    );
    if (!_current(epoch) || !signal.serverFiles) throw unavailable;
    _failedBackups.remove(id);
    try {
      await signal.request('P2P_RTC_BACKUP', {'fileId': id});
    } catch (_) {
      throw unavailable;
    }
    info = 'Đang chờ người gửi lưu tạm tệp lên máy chủ.';
    _notify();
    final elapsed = Stopwatch()..start();
    while (_current(epoch) && elapsed.elapsed < const Duration(minutes: 30) &&
        !_failedBackups.contains(id)) {
      for (final copy in roomFiles) {
        if (copy['roomId'] == file['roomId'] && copy['userId'] == file['userId'] &&
            copy['originalName'] == file['originalName'] && copy['sizeBytes'] == file['sizeBytes'] &&
            copy['checksum'] == file['checksum']) {
          return copy;
        }
      }
      if (!directOffers.any((item) => item['id'] == id)) break;
      await Future<void>.delayed(const Duration(milliseconds: 500));
    }
    throw unavailable;
  }

  Future<void> downloadFile(JsonMap file) async {
    final epoch = _roomEpoch;
    if ((file['sizeBytes'] as int) > maxWebFileBytes) {
      throw MeetingException('FILE_TOO_LARGE', 'Tệp vượt giới hạn ${maxWebFileBytes ~/ 1048576} MiB.');
    }
    await files.downloadToDisk(
      '${user!['id']}',
      file,
      directFiles,
      () => _current(epoch),
      backup: () => _awaitBackup(file, epoch),
    );
    success('Đã xác minh SHA-256 và gửi tệp tới trình duyệt.');
  }

  Future<void> leave({bool closeRoom = false, String? successor}) async {
    await signal.request('LEAVE_ROOM', {
      if (host) 'closeRoom': closeRoom,
      'successorParticipantId': ?successor,
    });
    await _clearRoom();
    await watchCatalog();
  }

  Future<void> _clearRoom() async {
    assistant.leave();
    catchUp.leave();
    if (roomForeground) effectPermission(false, true);
    game = null;
    _gameClockOffset = null;
    recording = {};
    boardOpen = false;
    _resetRoomSync();
    _admissionTimer?.cancel();
    _mediaRetry?.cancel();
    if (room != null && joinedAt != null) {
      final ended = DateTime.now();
      lastMeeting = {
        'name': room!['name'],
        'code': room!['joinCode'],
        'roomType': ?roomTypeOf(room!),
        'startedAt': joinedAt!.toIso8601String(),
        'endedAt': ended.toIso8601String(),
        'duration': ended.difference(joinedAt!).inSeconds,
        'people': participants.length,
        'participants': participants
            .take(12)
            .map(
              (p) => <String, dynamic>{
                'userId': ?personId(p),
                'displayName': p['displayName'] as String? ?? 'Thành viên',
              },
            )
            .toList(),
        'host': host,
      };
      if (!disposed && user != null) {
        // A different browser tab may have updated or cleared local history.
        if (openRoomTab != null) _loadHistory();
        meetingHistory.insert(0, lastMeeting!);
        if (meetingHistory.length > 100) meetingHistory.removeLast();
        _saveHistory();
      }
    }
    joinedAt = null;
    raisedHands = [];
    strokes = [];
    document = {'title': 'Tài liệu cuộc họp', 'text': '', 'revision': 0};
    discardNotes();
    savingNotes = false;
    boardPermission = {'open': true, 'editors': <String>[]};
    _clearReactions();
    room = null;
    if (user != null && application.isNotEmpty) {
      await syncApplication(application);
    }
    self = null;
    pendingRoom = null;
    waiting = false;
    admission = null;
    signal.roomId = null;
    messages = [];
    unreadChat = 0;
    incomingChat = null;
    roomFiles = [];
    await media.reset();
    _notify();
  }

  Future<void> logout() async {
    await account('LOGOUT', {});
    _recoveryEpoch++;
    recovering = false;
    _forgetLobby();
    user = null;
    _forgetSession();
    await signal.disconnect();
    await _clearRoom();
    _notify();
  }

  Future<void> _event(JsonMap message) async {
    final type = message['type'] as String, body = message['body'] as JsonMap;
    if (type == 'EFFECTS_CHANGED') return;
    if (type == 'APP_CHANGED') {
      await syncApplication(body);
      return;
    }
    if (type == 'INBOX_CHANGED') {
      if (body['detail'] is String) {
        info = body['detail'] as String;
        playInboxSound();
      }
      await syncInbox();
      return;
    }
    if (type == 'ROOM_CATALOG_CHANGED') {
      _applyCatalog(body);
      return;
    }
    if (message['roomId'] != signal.roomId) return;
    if (type == 'ROOM_CLOSED' || type == 'ROOM_LEFT') {
      final reason = body['reason'] as String? ?? type;
      await _clearRoom();
      switch (reason) {
        case 'TU_ROI' || 'SELF' || 'USER_LEFT':
          break;
        case 'PHONG_DONG' || 'ROOM_CLOSED':
          info = 'Cuộc họp đã kết thúc.';
        case 'DEVICE_REPLACED':
          warning('Phiên họp đã chuyển sang thiết bị khác.');
        case 'KICKED' || 'BI_MOI_RA' || 'REMOVED':
          warning('Chủ phòng đã mời bạn ra khỏi phòng.');
        case 'MAT_KET_NOI':
          warning('Bạn đã rời phòng do mất kết nối.');
        default:
          warning('Phiên tham gia phòng đã kết thúc.');
      }
      _notify();
      return;
    }
    if (_joiningDeltas != null && body['delta'] != null) {
      _joiningDeltas!.add(body);
      return;
    }
    if (type == 'ADMISSION_DECISION') {
      await signal.request('ADMISSION_ACK', {'decisionId': body['decisionId']});
      await _checkAdmission();
      return;
    }
    if (room == null) return;
    if (type == 'RECORDING_CHANGED') {
      _applyRecording(body);
      return;
    }
    if (type == 'MEETING_STAGE') {
      _stageUpdate(body);
      return;
    }
    if (type == 'GAME_CHANGED') {
      _applyGame(body);
      _notify();
      return;
    }
    if (type == 'HAND_CHANGED') {
      _handUpdates++;
      raisedHands = (body['raised'] as List? ?? []).cast<String>();
      _notify();
      return;
    }
    if (type == 'REACTION') {
      _showReaction(body['kind'] as String, body['participantId'] as String?);
      return;
    }
    if (type == 'WB_PERMISSION') {
      _permissionUpdates++;
      boardPermission = body;
      _notify();
      return;
    }
    if (type.startsWith('SCREEN_ANNOTATION_')) {
      if (message['roomId'] == signal.roomId) {
        screenInk.event(type, body, _requestScreenInk);
      }
      return;
    }
    if (type == 'WB_CURSOR') {
      if (boardOpen && roomForeground && message['roomId'] == signal.roomId) {
        boardCursor.value = body;
      }
      return;
    }
    if (type.startsWith('WB_')) {
      await _boardEvent(type, body);
      return;
    }
    if (type == 'DOC_CHANGED') {
      _updateNotes(body);
      _notify();
      return;
    }
    if (type.startsWith('DIRECT_')) {
      await media.directEvent(type, body);
      return;
    }
    if (type == 'MEDIA_SOURCES') {
      _mediaSources(body);
      return;
    }
    if (type == 'P2P_RTC_BACKUP' || type == 'P2P_RTC_BACKUP_FAILED') {
      if (message['roomId'] != signal.roomId) return;
      if (type == 'P2P_RTC_BACKUP_FAILED') {
        _failedBackups.add(body['fileId'] as int);
      } else {
        unawaited(_uploadBackup(body));
      }
      return;
    }
    if (type == 'P2P_RTC_OFFER' || type == 'P2P_RTC_ANSWER') {
      await directFiles.event(type, body);
      return;
    }
    if (type == 'FILES_DELTA') {
      await _fileDelta(body);
      return;
    }
    if (type == 'FILES_RESYNC') {
      await refreshFiles();
      return;
    }
    if (type == 'P2P_FILES_CHANGED') {
      await refreshFiles();
      return;
    }
    if (type == 'ADMISSION_CHANGED') {
      _admissionUpdate(body['admission'] as JsonMap);
      return;
    }
    if (type == 'CHAT_MESSAGE') {
      _chatMessage(body, live: true);
      return;
    }
    final epoch = _roomEpoch;
    if (type == 'PUBLISH_STOPPED' && body['participantId'] == self) {
      await media.stop(body['kind'] as String, notifyServer: false);
      warning('Chủ phòng đã tắt một thiết bị của bạn.');
    }
    if (_current(epoch) && body['delta'] != null) await _roomUpdate(body);
  }

  Future<void> _recover() async {
    if (recovering || disposed || api.token == null) return;
    recovering = true;
    catchUp.lost();

    final epoch = ++_recoveryEpoch;
    final previousRoom = signal.roomId, previousSelf = self;
    final wasWaiting = waiting;
    _resetRoomSync();
    await media.reset();
    warning(
      'Mất kết nối. Đang thử lại trong tối đa 2 phút. Khi kết nối lại, hãy bật lại camera và micro.',
    );
    _notify();
    final deadline = DateTime.now().add(const Duration(minutes: 2));
    var attempt = 0;
    while (!disposed &&
        epoch == _recoveryEpoch &&
        DateTime.now().isBefore(deadline)) {
      await Future<void>.delayed(Duration(seconds: (++attempt).clamp(1, 8)));
      if (disposed || epoch != _recoveryEpoch) break;
      try {
        await connect();
        if (previousRoom != null && previousSelf != null) {
          signal.roomId = previousRoom;
          await _joinRequest('RESUME_ROOM', {
            'participantId': previousSelf,
            ..._boardView,
          });
        } else if (wasWaiting) {
          signal.roomId = previousRoom;
          await _checkAdmission();
        }
        recovering = false;
        if (room != null) catchUp.reconnected();
        success('Đã kết nối lại. Bật camera/micro khi bạn sẵn sàng.');
        _notify();
        return;
      } on MeetingException catch (failure) {
        if ([
          'SESSION_INVALID',
          'SESSION_EXPIRED',
          'DEVICE_REPLACED',
        ].contains(failure.code)) {
          _forgetLobby();
          user = null;
          _forgetSession();
          await signal.disconnect();
          await _clearRoom();
          break;
        }
        if (signal.connected &&
            previousRoom != null &&
            ![
              'SERVER_BUSY',
              'DATABASE_UNAVAILABLE',
              'REQUEST_TIMEOUT',
              'SERVICE_UNAVAILABLE',
            ].contains(failure.code)) {
          await _clearRoom();
          error = describe(failure);
          recovering = false;
          _notify();
          return;
        }
      } catch (_) {}
    }
    if (!disposed && epoch == _recoveryEpoch) {
      recovering = false;
      await _clearRoom();
      error = 'Chưa thể kết nối lại. Vui lòng thử kết nối từ sảnh.';
      _notify();
    }
  }

  String describe(Object failure) {
    if (failure is MeetingException) {
      if (failure.message.isNotEmpty &&
          !RegExp(r'^[A-Z][A-Z0-9_]+$').hasMatch(failure.message.trim())) {
        return failure.message;
      }
      return const {
            'SCHEDULE_TIME_CONFLICT': 'Bạn đã có lịch hẹn vào giờ bắt đầu này.',
            'SCHEDULE_SLOT_UNAVAILABLE':
                'Hãy chọn giờ bắt đầu cách hiện tại ít nhất 15 phút.',
            'SCHEDULE_EMAIL_REQUIRED': 'Hãy xác thực email trước khi đặt lịch.',
            'SCHEDULE_TOO_EARLY': 'Phòng chỉ mở từ giờ bắt đầu đã đặt.',
            'SCHEDULE_EXPIRED': 'Đã quá thời hạn thao tác với lịch hẹn này.',
            'SCHEDULE_ALREADY_OPENED': 'Phòng đã mở. Hãy xem Phòng gần đây.',
            'SCHEDULE_SCHEMA_REQUIRED':
                'Máy chủ chưa cập nhật cơ sở dữ liệu lịch hẹn.',
            'SCHEDULE_NOT_FOUND': 'Không tìm thấy lịch hẹn của bạn.',
            'APPROVAL_PENDING': 'Đang chờ chủ phòng duyệt.',
            'MAINTENANCE': 'Hệ thống đang bảo trì. Vui lòng thử lại sau.',
            'SERVER_CAPACITY': 'Đã đạt giới hạn số phòng đang mở.',
            'SFU_UNAVAILABLE':
                'Hiện không có SFU nhận phòng mới. Bạn có thể tạo phòng Cá nhân.',
            'SFU_DRAINING':
                'Máy chủ của phòng đang tạm ngừng nhận thêm người.',
            'BACKEND_DRAINING':
                'Máy chủ đang tạm ngừng mở phòng và nhận người mới.',
            'ROOM_CLEANING':
                'Máy chủ đang dọn dữ liệu phòng cũ. Vui lòng thử lại sau.',
            'ROOM_CLEANUP_OWNER_REQUIRED':
                'Cần quản trị viên xác nhận máy chủ quản lý phòng cũ.',
            'ROOM_NOT_FOUND': 'Không tìm thấy phòng này trên máy chủ.',
            'HISTORY_UNAVAILABLE':
                'Máy chủ đang cập nhật lịch sử. Vui lòng thử lại sau.',
            'ROOM_LOCKED': 'Phòng đang bị khóa.',
            'ROOM_FULL': 'Phòng đã đủ người.',
            'INVALID_AVATAR': 'Chọn ảnh JPEG hoặc PNG hợp lệ, tối đa 5 MB và 32 triệu điểm ảnh.',
            'INVITATION_EXPIRED':
                'Lời mời đã hết hạn. Hãy nhờ chủ phòng mời lại.',
            'PIN_ALREADY_SET': 'PIN đã được cập nhật. Hãy bấm Xem PIN.',
            'PIN_KEY_UNAVAILABLE': 'Máy chủ không đọc được PIN đã mã hóa.',
            'PIN_UNAVAILABLE': 'Không thể xem lại PIN của phòng này.',
            'WRONG_PIN': 'Phòng yêu cầu PIN. Hãy kiểm tra lại mã PIN.',
            'INVALID_PIN': 'Mã phòng hoặc PIN không đúng.',
            'SESSION_INVALID':
                'Phiên đăng nhập đã hết hiệu lực. Vui lòng đăng nhập lại.',
            'ROOM_TAB_LIMIT': 'Bạn có thể mở tối đa 5 phòng.',
            'HOST_REQUIRED': 'Thao tác này cần quyền chủ phòng.',
            'GAME_CHANGED': 'Ván chơi đã thay đổi. Vui lòng kiểm tra lại.',
            'GAME_RUNNING': 'Ván hiện tại vẫn đang diễn ra.',
            'GAME_PLAYERS':
                'Kiểm tra tên và chọn ít nhất hai người còn trong phòng.',
            'ADMISSION_REJECTED': 'Chủ phòng đã từ chối yêu cầu.',
            'RATE_LIMIT': 'Bạn thao tác quá nhanh. Vui lòng thử lại sau.',
            'PIN_RATE_LIMIT':
                'Đã đạt giới hạn thử mã phòng. Vui lòng chờ một phút.',
            'CHECKSUM_MISMATCH':
                'Nội dung tệp không khớp SHA-256. Vui lòng tải lại.',
            'FILE_TOO_LARGE': 'Tệp vượt giới hạn của phòng hoặc giới hạn 512 MiB trên web.',
            'CONNECTION_CLOSED': 'Kết nối đã đóng. Đang thử khôi phục.',
            'DEVICE_REPLACED': 'Tài khoản đã vào phòng trên thiết bị khác.',
            'FILES_DISABLED': 'Máy chủ chưa bật dịch vụ tệp.',
          }[failure.code] ??
          'Không thể hoàn tất thao tác. Vui lòng thử lại.';
    }
    if (failure is TimeoutException) {
      return 'Quá thời gian chờ phản hồi. Vui lòng thử lại.';
    }
    if (failure is http.ClientException ||
        failure is WebSocketChannelException) {
      return 'Không kết nối được máy chủ. Kiểm tra mạng, địa chỉ HTTPS và chứng chỉ trình duyệt.';
    }
    return 'Không thể hoàn tất thao tác. Vui lòng thử lại.';
  }

  @override
  void dispose() {
    assistant.leave();
    catchUp.leave();
    boardCursor.dispose();
    _notesTimer?.cancel();
    disposed = true;
    screenInk.dispose();
    directFiles.close();
    _clearReactions();
    _recoveryEpoch++;
    _admissionTimer?.cancel();
    _mediaRetry?.cancel();
    signal.onDisconnected = null;
    unawaited(_events?.cancel());
    unawaited(signal.dispose());
    media.removeListener(_notify);

    unawaited(media.reset());
    media.dispose();
    api.close();
    super.dispose();
  }
}
