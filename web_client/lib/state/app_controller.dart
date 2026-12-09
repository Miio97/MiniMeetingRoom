import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';

import '../core/api_client.dart';
import '../files/file_service.dart';
import '../media/meeting_media.dart';
import '../platform/platform.dart';
import '../signaling/signaling_client.dart';

class PendingUpload {
  final PickedFile file;
  final String id = newId();
  bool attempted = false;
  PendingUpload(this.file);
}

class AppController extends ChangeNotifier {
  final ApiClient api;
  final SignalingClient signal;
  late final MeetingMedia media;
  late final FileService files;
  StreamSubscription<JsonMap>? _events;
  JsonMap? config, user, room, admission;
  String? self, pendingRoom;
  List<JsonMap> catalog = [], messages = [], roomFiles = [];
  PendingUpload? pendingUpload;
  bool busy = false, recovering = false, waiting = false, disposed = false;
  bool _refreshing = false, _refreshAgain = false;
  int _recoveryEpoch = 0;
  Timer? _admissionTimer;
  Timer? _mediaRetry;
  String? error, info;
  bool darkMode = readPreference('darkMode') == 'true';
  bool startMic = false, startCamera = false;
  List<JsonMap> meetingHistory = [];
  JsonMap? lastMeeting;
  DateTime? joinedAt;
  List<String> raisedHands = [];
  List<JsonMap> strokes = [];
  JsonMap boardPermission = {'open': true, 'editors': <String>[]};
  JsonMap document = {'title': 'Tài liệu cuộc họp', 'text': '', 'revision': 0};
  JsonMap? documentDraft;
  String? reaction;
  Timer? _reactionTimer;
  bool _syncingBoard = false, _syncBoardAgain = false;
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

  Future<void> syncInteractions() async {
    if (_syncingBoard) {
      _syncBoardAgain = true;
      return;
    }
    _syncingBoard = true;
    final expected = signal.roomId;
    try {
      do {
        _syncBoardAgain = false;
        final next = <JsonMap>[];
        var after = 0;
        var revision = -1;
        var consistent = true;
        while (room != null && expected == signal.roomId) {
          final result = await signal.request('INTERACTION_SYNC', {
            'after': after,
          });
          if (expected != signal.roomId || room == null) return;
          final current = result['boardRevision'] as int? ?? 0;
          if (revision >= 0 && revision != current) {
            consistent = false;
            break;
          }
          revision = current;
          raisedHands = (result['hands'] as List? ?? []).cast<String>();
          boardPermission = result['wb'] as JsonMap? ?? boardPermission;
          next.addAll((result['strokes'] as List? ?? []).cast<JsonMap>());
          if (result['done'] != false) break;
          final cursor = result['next'] as int;
          if (cursor <= after) {
            throw const MeetingException('INVALID_BOARD_PAGE');
          }
          after = cursor;
        }
        if (consistent && expected == signal.roomId && room != null) {
          strokes = next;
        }
      } while (_syncBoardAgain && room != null && expected == signal.roomId);
    } finally {
      _syncingBoard = false;
      _notify();
    }
  }

  Future<void> setHand() async {
    await signal.request('HAND_SET', {'raised': !raisedHands.contains(self)});
    await syncInteractions();
  }

  void _showReaction(String kind, String? participant) {
    final name = participant == self
        ? 'Bạn'
        : participants
                  .where((p) => p['participantId'] == participant)
                  .firstOrNull?['displayName'] ??
              'Thành viên';
    reaction =
        '$name  ${const {'LIKE': '👍', 'CLAP': '👏', 'HEART': '❤️', 'LAUGH': '😄', 'WOW': '😮', 'PARTY': '🎉'}[kind] ?? kind}';
    _reactionTimer?.cancel();
    _reactionTimer = Timer(const Duration(seconds: 4), () {
      reaction = null;
      _notify();
    });
    _notify();
  }

  Future<void> sendReaction(String kind) async {
    await signal.request('REACTION_SEND', {'kind': kind});
    _showReaction(kind, self);
  }

  Future<void> boardAction(String action, [JsonMap body = const {}]) async {
    await signal.request(action, {'layer': 'board', ...body});
    await syncInteractions();
  }

  Future<void> loadDocument() async {
    final expected = signal.roomId;
    final result = await signal.request('DOC_GET', {});
    if (expected == signal.roomId && room != null) document = result;
    _notify();
  }

  Future<void> saveDocument(String title, String text, int revision) async {
    final result = await signal.request('DOC_SAVE', {
      'title': title,
      'text': text,
      'revision': revision,
    });
    document = result;
    _notify();
    if (result['accepted'] == false) {
      throw const MeetingException(
        'DOCUMENT_CONFLICT',
        'Tài liệu vừa được người khác cập nhật. Bản nháp của bạn vẫn được giữ; hãy tải bản mới trước khi lưu.',
      );
    }
    info = 'Đã lưu tài liệu cho mọi người trong phòng.';
  }

  AppController(this.api, {SignalingClient? signaling})
    : signal = signaling ?? SignalingClient() {
    media = createMedia(signal, api);
    files = FileService(api);
    media.addListener(_notify);
    signal.onDisconnected = () {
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
  bool get host => room != null && room!['hostParticipantId'] == self;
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
    config = await api.request('config');
    _notify();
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
    _loadHistory();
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
    await watchCatalog();
    _notify();
  }

  Future<void> watchCatalog() async {
    final result = await signal.request('ROOM_CATALOG_WATCH', {'limit': 50});
    _applyCatalog(result);
  }

  void _applyCatalog(JsonMap body) {
    final next = <int, JsonMap>{
      if (body['snapshot'] != true)
        for (final room in catalog) room['id'] as int: room,
    };
    for (final item in (body['rooms'] as List? ?? []).cast<JsonMap>()) {
      next[item['id'] as int] = item;
    }
    for (final id in [
      ...(body['removed'] as List? ?? []),
      ...(body['evicted'] as List? ?? []),
    ]) {
      next.remove(id);
    }
    catalog = next.values.toList();
    _notify();
  }

  Future<void> createRoom(String name, String pin, int capacity) async {
    final result = await api.request(
      'rooms',
      requestId: newId(),
      body: {'name': name, 'pin': pin, 'capacity': capacity, 'locked': false},
    );
    final created = result['room'] as JsonMap;
    await joinRoom(created['joinCode'] as String, pin);
  }

  Future<void> joinRoom(String code, String pin) async {
    if (!signal.connected) await connect();
    final result = await api.request(
      'rooms',
      body: {'action': 'LOOKUP_ROOM', 'joinCode': code, 'pin': pin},
    );
    final preview = result['preview'] as JsonMap;
    pendingRoom = preview['roomId'] as String;
    signal.roomId = pendingRoom;
    try {
      final joined = await signal.request('JOIN_ROOM', {
        'joinCode': code,
        'pin': pin,
        'mic': false,
        'camera': false,
      });
      await _joined(joined);
    } on MeetingException catch (failure) {
      if (failure.code != 'APPROVAL_PENDING') {
        pendingRoom = null;
        signal.roomId = null;
        rethrow;
      }
      waiting = true;
      _admissionTimer?.cancel();
      _admissionTimer = Timer.periodic(const Duration(seconds: 3), (_) {
        unawaited(_checkAdmission());
      });
      info = 'Đang chờ chủ phòng duyệt. Bạn có thể hủy yêu cầu.';
      _notify();
    }
  }

  bool _checkingAdmission = false;
  Future<void> _checkAdmission() async {
    if (_checkingAdmission || !waiting || !signal.connected) return;
    _checkingAdmission = true;
    try {
      await _joined(await signal.request('ADMISSION_STATUS', {}));
    } on MeetingException catch (failure) {
      if (failure.code != 'APPROVAL_PENDING') {
        error = describe(failure);
        await _clearRoom();
      }
    } finally {
      _checkingAdmission = false;
      _notify();
    }
  }

  Future<void> _joined(JsonMap result) async {
    final joined = result['join'] as JsonMap;
    final resumed = room != null;
    room = joined['room'] as JsonMap;
    if (!resumed) joinedAt = DateTime.now();
    lastMeeting = null;
    self = joined['selfParticipantId'] as String;
    signal.roomId = room!['roomId'] as String;
    pendingRoom = null;
    waiting = false;
    _admissionTimer?.cancel();
    messages = [];
    roomFiles = [];
    admission = null;
    _notify();
    await Future.wait([
      refreshHistory().catchError((Object failure) {
        error = describe(failure);
      }),
      refreshAdmission().catchError((Object failure) {
        error = describe(failure);
      }),
      refreshFiles().catchError((Object failure) {
        error = describe(failure);
      }),
    ]);
    await _watchMedia();
    await syncInteractions().catchError((Object failure) {
      error = describe(failure);
    });
    await loadDocument().catchError((Object failure) {
      error = describe(failure);
    });
    if (!resumed) {
      for (final kind in [if (startMic) 'AUDIO', if (startCamera) 'VIDEO']) {
        try {
          await media.toggle(kind);
        } catch (failure) {
          error = describe(failure);
        }
      }
    }
    _mediaRetry?.cancel();
    _mediaRetry = Timer.periodic(const Duration(seconds: 8), (_) {
      if (room != null && signal.connected && !recovering) {
        unawaited(_watchMedia().catchError((Object _) {}));
      }
    });
  }

  Future<void> _watchMedia() async {
    final state = await signal.request('MEDIA_WATCH', {});
    if (room != null) unawaited(media.reconcile(state['sources'] as JsonMap));
  }

  Future<void> refreshRoom() async {
    if (_refreshing) {
      _refreshAgain = true;
      return;
    }
    _refreshing = true;
    final expected = signal.roomId;
    try {
      do {
        _refreshAgain = false;
        final result = await signal.request('GET_ROOM', {});
        if (expected == signal.roomId && room != null) {
          room = result['room'] as JsonMap;
        }
      } while (_refreshAgain && room != null && expected == signal.roomId);
    } finally {
      _refreshing = false;
      _notify();
    }
  }

  Future<void> refreshHistory() async {
    if (room == null) return;
    final expected = signal.roomId;
    final result = await signal.request('CHAT_HISTORY', {'limit': 100});
    if (expected == signal.roomId) {
      messages = (result['messages'] as List).cast<JsonMap>();
    }
    _notify();
  }

  Future<void> sendChat(String content, {String? nonce}) async {
    final id = nonce ?? newId();
    try {
      await signal.request('CHAT_SEND', {
        'content': content,
        'clientMessageId': id,
      }, id: id);
    } on MeetingException catch (failure) {
      if (![
        'REQUEST_TIMEOUT',
        'CHAT_OUTCOME_UNKNOWN',
        'CONNECTION_CLOSED',
      ].contains(failure.code)) {
        rethrow;
      }
      if (signal.connected) {
        final result = await signal.request('CHAT_STATUS', {
          'clientMessageIds': [id],
        });
        if ((result['messages'] as List).isEmpty) rethrow;
      } else {
        rethrow;
      }
    }
    await refreshHistory();
  }

  Future<void> refreshAdmission() async {
    if (!host) {
      admission = null;
      return;
    }
    final result = await signal.request('GET_ADMISSION_VIEW', {});
    admission = result['admission'] as JsonMap;
    _notify();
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
      },
    );
    await refreshRoom();
    await refreshAdmission();
  }

  Future<void> lockRoom() async {
    await signal.request('SET_LOCKED', {'locked': room!['locked'] != true});
    await refreshRoom();
  }

  Future<void> kick(String participant) async {
    await signal.request('KICK', {'targetParticipantId': participant});
    await refreshRoom();
  }

  Future<void> refreshFiles() async {
    final stored = databaseRoom;
    if (stored == null || !signal.serverFiles) return;
    final items = await files.list(stored);
    if (stored == databaseRoom) roomFiles = items;
    _notify();
  }

  Future<void> chooseUpload() async {
    final selected = await pickFile(FileService.maximum);
    if (selected == null) return;
    pendingUpload = PendingUpload(selected);
    _notify();
    await uploadPending();
  }

  Future<void> uploadPending() async {
    final pending = pendingUpload;
    if (pending == null || databaseRoom == null) return;
    final retry = pending.attempted;
    pending.attempted = true;
    try {
      await files.upload(
        databaseRoom!,
        signal.roomId!,
        pending.file,
        transferId: pending.id,
        resume: retry,
      );
      pendingUpload = null;
      info = 'Tệp đã được tải lên và xác minh SHA-256.';
      await refreshFiles();
    } on MeetingException catch (failure) {
      if (failure.code == 'TRANSFER_NOT_FOUND' && retry) {
        pending.attempted = false;
      }
      rethrow;
    }
  }

  Future<void> cancelUpload() async {
    final pending = pendingUpload;
    if (pending == null) return;
    try {
      await files.cancel(pending.id);
    } on MeetingException catch (failure) {
      if (failure.code != 'TRANSFER_NOT_FOUND') rethrow;
    }
    pendingUpload = null;
    _notify();
  }

  Future<void> downloadFile(JsonMap file) async {
    final bytes = await files.download(file);
    await saveFile(file['originalName'] as String, bytes);
    info = 'Đã xác minh SHA-256 và gửi tệp tới trình duyệt.';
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
    _admissionTimer?.cancel();
    _mediaRetry?.cancel();
    if (room != null && joinedAt != null) {
      final ended = DateTime.now();
      lastMeeting = {
        'name': room!['name'],
        'code': room!['joinCode'],
        'startedAt': joinedAt!.toIso8601String(),
        'endedAt': ended.toIso8601String(),
        'duration': ended.difference(joinedAt!).inSeconds,
        'people': participants.length,
        'host': host,
      };
      meetingHistory.insert(0, lastMeeting!);
      if (meetingHistory.length > 100) meetingHistory.removeLast();
      _saveHistory();
    }
    joinedAt = null;
    raisedHands = [];
    strokes = [];
    document = {'title': 'Tài liệu cuộc họp', 'text': '', 'revision': 0};
    documentDraft = null;
    boardPermission = {'open': true, 'editors': <String>[]};
    reaction = null;
    _reactionTimer?.cancel();
    room = null;
    self = null;
    pendingRoom = null;
    waiting = false;
    admission = null;
    signal.roomId = null;
    messages = [];
    roomFiles = [];
    pendingUpload = null;
    await media.reset();
    _notify();
  }

  Future<void> logout() async {
    await account('LOGOUT', {});
    _recoveryEpoch++;
    recovering = false;
    user = null;
    api.token = null;
    await signal.disconnect();
    await _clearRoom();
    _notify();
  }

  Future<void> _event(JsonMap message) async {
    final type = message['type'] as String, body = message['body'] as JsonMap;
    if (type == 'ROOM_CATALOG_CHANGED') {
      _applyCatalog(body);
      return;
    }
    if (message['roomId'] != signal.roomId) return;
    if (type == 'HAND_CHANGED') {
      raisedHands = (body['raised'] as List? ?? []).cast<String>();
      _notify();
      return;
    }
    if (type == 'REACTION') {
      _showReaction(body['kind'] as String, body['participantId'] as String?);
      return;
    }
    if (type.startsWith('WB_')) {
      await syncInteractions();
      return;
    }
    if (type == 'DOC_CHANGED') {
      document = body;
      _notify();
      return;
    }
    if (type == 'MEDIA_SOURCES') {
      await media.reconcile(body['sources'] as JsonMap);
      return;
    }
    if (type == 'P2P_FILES_CHANGED') {
      await refreshFiles();
      return;
    }
    if (type == 'ADMISSION_CHANGED') {
      admission = body['admission'] as JsonMap;
      _notify();
      return;
    }
    if (type == 'ROOM_CLOSED' || type == 'ROOM_LEFT') {
      final reason = body['reason'] as String? ?? type;
      await _clearRoom();
      info = 'Bạn đã rời phòng ($reason).';
      _notify();
      return;
    }
    if (type == 'CHAT_MESSAGE') {
      await refreshHistory();
      return;
    }
    if (type == 'PUBLISH_STOPPED' && body['participantId'] == self) {
      await media.stop(body['kind'] as String, notifyServer: false);
      info = 'Chủ phòng đã tắt một thiết bị của bạn.';
    }
    if (room != null &&
        (type.startsWith('PARTICIPANT_') ||
            type.startsWith('ROOM_') ||
            type == 'PUBLISH_STOPPED')) {
      await refreshRoom();
      await refreshAdmission();
    }
  }

  Future<void> _recover() async {
    if (recovering || disposed || api.token == null) return;
    recovering = true;
    final epoch = ++_recoveryEpoch;
    final previousRoom = signal.roomId, previousSelf = self;
    final wasWaiting = waiting;
    await media.reset();
    info = 'Mất kết nối. Đang khôi phục trong tối đa 2 phút; camera/micro cần bật lại sau khi kết nối.';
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
          await _joined(
            await signal.request('RESUME_ROOM', {
              'participantId': previousSelf,
            }),
          );
        } else if (wasWaiting) {
          // Pending admission belongs to the previous connection; submit a new request explicitly.
          await _clearRoom();
        }
        recovering = false;
        info = 'Đã kết nối lại. Bật camera/micro khi bạn sẵn sàng.';
        _notify();
        return;
      } on MeetingException catch (failure) {
        if ([
          'SESSION_INVALID',
          'SESSION_EXPIRED',
          'DEVICE_REPLACED',
        ].contains(failure.code)) {
          user = null;
          api.token = null;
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
      if (failure.message.isNotEmpty) return failure.message;
      return const {
            'APPROVAL_PENDING': 'Đang chờ chủ phòng duyệt.',
            'ROOM_LOCKED': 'Phòng đang bị khóa.',
            'ROOM_FULL': 'Phòng đã đủ người.',
            'INVALID_PIN': 'Mã phòng hoặc PIN không đúng.',
            'SESSION_INVALID':
                'Phiên đăng nhập đã hết hiệu lực. Vui lòng đăng nhập lại.',
            'HOST_REQUIRED': 'Thao tác này cần quyền chủ phòng.',
            'ADMISSION_REJECTED': 'Chủ phòng đã từ chối yêu cầu.',
            'RATE_LIMIT': 'Bạn thao tác quá nhanh. Vui lòng thử lại sau.',
            'PIN_RATE_LIMIT':
                'Đã đạt giới hạn thử mã phòng. Vui lòng chờ một phút.',
            'CHECKSUM_MISMATCH':
                'Nội dung tệp không khớp SHA-256. Vui lòng tải lại.',
            'FILE_TOO_LARGE': 'Web hỗ trợ tệp tối đa 64 MiB.',
            'CONNECTION_CLOSED': 'Kết nối đã đóng. Đang thử khôi phục.',
            'DEVICE_REPLACED': 'Tài khoản đã vào phòng trên thiết bị khác.',
            'FILES_DISABLED': 'Máy chủ chưa bật dịch vụ tệp.',
          }[failure.code] ??
          'Không thể hoàn tất thao tác (${failure.code}).';
    }
    return 'Không kết nối được máy chủ. Kiểm tra mạng, địa chỉ HTTPS và chứng chỉ trình duyệt.';
  }

  @override
  void dispose() {
    disposed = true;
    _reactionTimer?.cancel();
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
