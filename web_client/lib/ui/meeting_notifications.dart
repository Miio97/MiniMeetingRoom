part of 'meeting_app.dart';

enum _NoticeType { join, hand, copied, success, info, error, media, warning }

class _MeetingMessage {
  final _NoticeType type;
  final String title, detail;
  final String? participant;
  const _MeetingMessage(this.type, this.title, this.detail, {this.participant});
}

class _MeetingNotifications extends StatefulWidget {
  final AppController app;
  final bool inRoom;
  const _MeetingNotifications({
    super.key,
    required this.app,
    this.inRoom = true,
  });
  @override
  State<_MeetingNotifications> createState() => _MeetingNotificationsState();
}

class _MeetingNotificationsState extends State<_MeetingNotifications> {
  final messages = <_MeetingMessage>[];
  final dismissed = <int>{};
  late Set<String> hands;
  String? lastError, lastInfo, lastMedia;
  AppController get app => widget.app;

  @override
  void initState() {
    super.initState();
    reminders = Timer.periodic(
      const Duration(seconds: 15),
      (_) => checkSchedule(),
    );
    hands = app.raisedHands.toSet();
    _sync();
  }

  @override
  void didUpdateWidget(_MeetingNotifications oldWidget) {
    super.didUpdateWidget(oldWidget);
    _sync();
  }

  Map<String, String>? roster;
  Set<String>? files;
  String? lastRecording;
  bool? lastShare, lastPermission;
  int? lastChat;
  Timer? reminders;
  void checkSchedule() {
    if (!mounted ||
        readPreference('meeting-reminders') == 'false' ||
        app.user == null) {
      return;
    }
    final now = DateTime.now();
    for (final event
        in (app.schedule?['meetings'] as List? ?? []).whereType<JsonMap>()) {
      final start = DateTime.tryParse(event['startsAt'] ?? '');
      if (start == null) continue;
      final seconds = start.difference(now).inSeconds;
      if (seconds <= 0 || seconds > 600) continue;
      final minutes = seconds <= 60 ? 1 : 10;
      if (seconds <= minutes * 60 - 45) continue;
      final key =
          "reminder-${app.user?['id']}-${event['joinCode']}-${event['startsAt']}-$minutes";
      if (readPreference(key) == 'sent') continue;
      writePreference(key, 'sent');
      setState(() {
        notice('Sắp đến giờ họp', "${event['title']} · còn $minutes phút");
        _trim();
      });
    }
  }

  @override
  void dispose() {
    reminders?.cancel();
    super.dispose();
  }

  void notice(String title, String detail) {
    messages.add(_MeetingMessage(_NoticeType.info, title, detail));
    if (readPreference('desktop-notices') == 'true') {
      desktopNotice(title, detail);
    }
    if (readPreference('sound-notices') == 'true') {
      SystemSound.play(SystemSoundType.alert);
    }
  }

  void _sync() {
    if (widget.inRoom) {
      final next = {
        for (final p in app.participants)
          "${p['participantId']}": "${p['displayName'] ?? 'Thành viên'}",
      };
      final ids = {for (final f in app.roomFiles) "${f['id']}"};
      final rec = app.recordingIds('active').join(',');
      final share = app.media.feeds.any((f) => f.kind == 'SCREEN');
      final can = app.canDraw;
      if (roster != null && !app.recovering) {
        if (readPreference('member-notices') != 'false') {
          for (final id in next.keys.where(
            (id) => id != app.self && !roster!.containsKey(id),
          )) {
            notice('Đã tham gia', next[id]!);
          }
          for (final id in roster!.keys.where(
            (id) => id != app.self && !next.containsKey(id),
          )) {
            notice('Đã rời phòng', roster![id]!);
          }
        }
        for (final f in app.roomFiles.where(
          (f) => !files!.contains("${f['id']}"),
        )) {
          notice(
            'Tệp mới',
            f['originalName'] ??
                f['name'] ??
                f['fileName'] ??
                'Mở mục Tệp để xem',
          );
        }
        if (rec != lastRecording) {
          notice('Ghi hình', rec.isEmpty ? 'Đã dừng ghi' : 'Đang ghi cuộc họp');
        }
        if (share != lastShare) {
          notice('Chia sẻ màn hình', share ? 'Bắt đầu chia sẻ' : 'Đã kết thúc');
        }
        if (can != lastPermission) {
          notice(
            'Bảng trắng',
            can ? 'Bạn có quyền vẽ' : 'Bạn chỉ có quyền xem',
          );
        }
        if (app.incomingChat != null &&
            lastChat != app.incomingChat!['id'] &&
            readPreference('sound-notices') == 'true') {
          SystemSound.play(SystemSoundType.alert);
        }
      }
      roster = next;
      files = ids;
      lastRecording = rec;
      lastShare = share;
      lastPermission = can;
      lastChat = app.incomingChat?['id'];
    }
    final raised = widget.inRoom ? app.raisedHands.toSet() : <String>{};
    messages.removeWhere(
      (m) => m.participant != null && !raised.contains(m.participant),
    );
    for (final id in raised.difference(hands)) {
      if (id == app.self || readPreference('hand-notices') == 'false') continue;
      final name =
          app.participants
              .where((p) => p['participantId'] == id)
              .firstOrNull?['displayName'] ??
          'Thành viên';
      final now = DateTime.now();
      final time =
          '${now.hour.toString().padLeft(2, '0')}:${now.minute.toString().padLeft(2, '0')}';
      messages.add(
        _MeetingMessage(
          _NoticeType.hand,
          '$name đã giơ tay',
          'Muốn phát biểu · $time',
          participant: id,
        ),
      );
    }
    hands = raised;
    void replace(
      _NoticeType type,
      String title,
      String? before,
      String? after,
    ) {
      if (before == after) return;
      messages.removeWhere((m) => m.type == type);
      if (after != null && after.isNotEmpty) {
        messages.add(_MeetingMessage(type, title, after));
      }
    }

    replace(
      _NoticeType.media,
      'Thiết bị và kết nối',
      lastMedia,
      widget.inRoom ? app.media.notice : null,
    );
    if (lastInfo != app.info) {
      messages.removeWhere(
        (m) =>
            m.type == _NoticeType.info ||
            m.type == _NoticeType.success ||
            m.type == _NoticeType.warning,
      );
      final text = app.info;
      if (text != null && text.isNotEmpty) {
        final (type, title) = app.noticeSuccess
            ? (_NoticeType.success, 'Thành công')
            : app.noticeWarning
            ? (_NoticeType.warning, 'Cảnh báo')
            : (_NoticeType.info, 'Thông báo');
        messages.add(_MeetingMessage(type, title, text));
      }
    }
    replace(_NoticeType.error, 'Đã xảy ra lỗi', lastError, app.error);
    lastMedia = widget.inRoom ? app.media.notice : null;
    lastInfo = app.info;
    lastError = app.error;
    _trim();
  }

  List<JsonMap> get waiting => widget.inRoom && app.host
      ? (app.admissionState?['waiting'] as List? ?? []).cast<JsonMap>()
      : const [];
  JsonMap? get request =>
      waiting.where((p) => !dismissed.contains(p['userId'])).firstOrNull;

  void _trim() {
    dismissed.retainAll(waiting.map((p) => p['userId'] as int));
    final limit = !widget.inRoom
        ? 1
        : request == null
        ? 3
        : 2;
    while (messages.length > limit) {
      messages.removeAt(0);
    }
  }

  void _copyResult(_MeetingMessage message) => setState(() {
    if (messages.any(
      (m) => m.type == message.type && m.detail == message.detail,
    )) {
      return;
    }
    messages.removeWhere((m) => m.type == _NoticeType.copied);
    messages.add(message);
    _trim();
  });
  void copied(String code) => _copyResult(
    _MeetingMessage(_NoticeType.copied, 'Đã sao chép mã phòng', code),
  );
  void linkCopied() => _copyResult(
    _MeetingMessage(_NoticeType.copied, 'Đã sao chép liên kết mời', 'Chia sẻ PIN riêng nếu phòng yêu cầu.'),
  );
  void copyFailed() => _copyResult(
    _MeetingMessage(
      _NoticeType.error,
      'Không thể sao chép',
      'Hãy kiểm tra quyền truy cập bảng nhớ tạm.',
    ),
  );

  void _close(_MeetingMessage message) {
    setState(() => messages.remove(message));
    if (message.type == _NoticeType.error && app.error == message.detail) {
      app.clearError();
    }
    if (const {
          _NoticeType.info,
          _NoticeType.success,
          _NoticeType.warning,
        }.contains(message.type) &&
        app.info == message.detail) {
      app.clearInfo();
    }
  }

  void _decide(int id, bool allow) {
    if (!app.host || app.busy || app.recovering || !app.signal.connected) {
      return;
    }
    app.perform(() async {
      await app.control(
        allow ? 'ROOM_PENDING_APPROVE' : 'ROOM_PENDING_REJECT',
        target: id,
      );
      if (!mounted || !app.host) return;
      setState(() => dismissed.add(id));
      await app.refreshAdmission();
    });
  }

  Widget _join(JsonMap person) {
    final id = person['userId'] as int;
    final name = person['name'] as String;
    final parts = name.trim().split(RegExp(r'\s+'));
    final busy = app.busy || app.recovering || !app.signal.connected;
    final locked =
        app.room?['locked'] == true ||
        app.admissionState?['room']?['locked'] == true;
    const primary = _accent;
    final shape = RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(12),
    );
    const label = TextStyle(
      fontFamily: 'Noto Sans',
      fontSize: 11,
      fontWeight: FontWeight.w700,
      letterSpacing: .4,
    );
    const padding = EdgeInsets.symmetric(horizontal: 12, vertical: 4);
    return _NotificationCard(
      key: ValueKey('notice-join-$id'),
      message: _MeetingMessage(
        _NoticeType.join,
        '$name muốn tham gia',
        'Đang chờ duyệt vào phòng · Vừa xong',
      ),
      initials: _initials(parts.skip(math.max(0, parts.length - 2)).join(' ')),
      onClose: () => setState(() {
        dismissed.add(id);
        _trim();
      }),
      actions: Wrap(
        alignment: WrapAlignment.end,
        spacing: 8,
        runSpacing: 4,
        children: [
          OutlinedButton(
            key: ValueKey('notice-reject-$id'),
            style: OutlinedButton.styleFrom(
              padding: padding,
              shape: shape,
              textStyle: label,
              minimumSize: const Size(0, 30),
              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
              foregroundColor: Theme.of(context).colorScheme.onSurface,
              backgroundColor: _elevated(context),
              side: BorderSide(color: _line(context)),
            ),
            onPressed: busy ? null : () => _decide(id, false),
            child: const Text('Từ chối'),
          ),
          FilledButton(
            key: ValueKey('notice-approve-$id'),
            style: FilledButton.styleFrom(
              padding: padding,
              shape: shape,
              textStyle: label,
              minimumSize: const Size(0, 30),
              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
              backgroundColor: primary,
              foregroundColor: Colors.white,
            ),
            onPressed: busy || locked ? null : () => _decide(id, true),
            child: const Text('Chấp nhận'),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final pending = request;
    if (messages.isEmpty && pending == null) return const SizedBox.shrink();
    final size = MediaQuery.sizeOf(context);
    return Semantics(
      liveRegion: true,
      child: ConstrainedBox(
        key: const ValueKey('meeting-toast'),
        constraints: BoxConstraints(
          maxWidth: 360,
          maxHeight: math.max(0, size.height - 180),
        ),
        child: SingleChildScrollView(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            spacing: 8,
            children: [
              if (pending != null) _join(pending),
              for (final m in messages)
                _NotificationCard(
                  key: ObjectKey(m),
                  message: m,
                  onClose: () => _close(m),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _NotificationCard extends StatefulWidget {
  final _MeetingMessage message;
  final VoidCallback onClose;
  final Widget? actions;
  final String? initials;
  const _NotificationCard({
    super.key,
    required this.message,
    required this.onClose,
    this.actions,
    this.initials,
  });
  @override
  State<_NotificationCard> createState() => _NotificationCardState();
}

class _NotificationCardState extends State<_NotificationCard> {
  Timer? timer;
  bool hovered = false, focused = false;
  void _schedule() {
    timer?.cancel();
    if (widget.actions != null ||
        hovered ||
        focused ||
        MediaQuery.accessibleNavigationOf(context)) {
      return;
    }
    timer = Timer(
      Duration(
        seconds: switch (widget.message.type) {
          _NoticeType.copied || _NoticeType.success => 3,
          _NoticeType.info => 4,
          _NoticeType.error => 7,
          _ => 5,
        },
      ),
      widget.onClose,
    );
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _schedule();
  }

  @override
  void dispose() {
    timer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final m = widget.message;
    final scheme = Theme.of(context).colorScheme;
    final dark = scheme.brightness == Brightness.dark;
    final (symbol, fill, ink) = switch (m.type) {
      _NoticeType.join => (
        Icons.person,
        dark ? 0xff5b4bd6 : 0xff6350d8,
        0xffffffff,
      ),
      _NoticeType.hand => (
        Icons.front_hand_outlined,
        dark ? 0xff3c3019 : 0xfffff3d8,
        dark ? 0xffffb020 : 0xff986000,
      ),
      _NoticeType.copied || _NoticeType.success => (
        Icons.check_circle_outline,
        dark ? 0xff173b2c : 0xffe6f9f0,
        dark ? 0xff2ecc71 : 0xff187a49,
      ),
      _NoticeType.error => (
        Icons.error_outline,
        dark ? 0xff3d242a : 0xfffce8eb,
        dark ? 0xffff9292 : 0xffc53445,
      ),
      _NoticeType.warning || _NoticeType.media => (
        Icons.warning_amber_rounded,
        dark ? 0xff3c3019 : 0xfffff3d8,
        dark ? 0xffffb020 : 0xff986000,
      ),
      _ => (
        Icons.info_outline,
        dark ? 0xff183653 : 0xffe5f1ff,
        dark ? 0xff94caff : 0xff1555ad,
      ),
    };
    return Semantics(
      liveRegion: true,
      child: MouseRegion(
        onEnter: (_) {
          hovered = true;
          _schedule();
        },
        onExit: (_) {
          hovered = false;
          _schedule();
        },
        child: Focus(
          canRequestFocus: false,
          onFocusChange: (value) {
            focused = value;
            _schedule();
          },
          child: DecoratedBox(
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(16),
              boxShadow: [
                BoxShadow(
                  color: Colors.black.withValues(alpha: dark ? .23 : .13),
                  blurRadius: widget.actions == null ? 14 : 20,
                  offset: const Offset(0, 5),
                ),
              ],
            ),
            child: Material(
              color: scheme.surface,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(16),
                side: BorderSide(color: _line(context)),
              ),
              child: Padding(
                padding: const EdgeInsets.all(12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.end,
                  children: [
                    Row(
                      children: [
                        Container(
                          width: 36,
                          height: 36,
                          alignment: Alignment.center,
                          decoration: BoxDecoration(
                            color: Color(fill),
                            borderRadius: BorderRadius.circular(
                              widget.initials == null ? 12 : 18,
                            ),
                          ),
                          child: widget.initials == null
                              ? Icon(symbol, color: Color(ink), size: 19)
                              : Text(
                                  widget.initials!,
                                  style: const TextStyle(
                                    color: Colors.white,
                                    fontSize: 11,
                                    fontWeight: FontWeight.w700,
                                  ),
                                ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                m.title,
                                maxLines: widget.actions == null ? 1 : 2,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(
                                  fontFamily: 'Noto Sans',
                                  fontSize: 14.5,
                                  height: 1.38,
                                  fontWeight: FontWeight.w700,
                                  color: scheme.onSurface,
                                ),
                              ),
                              const SizedBox(height: 4),
                              Text(
                                m.detail,
                                style: TextStyle(
                                  fontFamily: m.type == _NoticeType.copied
                                      ? 'Source Code Pro'
                                      : 'Noto Sans',
                                  fontSize: m.type == _NoticeType.copied
                                      ? 14
                                      : 12.5,
                                  height: 1.4,
                                  color: _muted(context),
                                ),
                              ),
                            ],
                          ),
                        ),
                        const SizedBox(width: 8),
                        IconButton(
                          tooltip: Overlay.maybeOf(context) == null
                              ? null
                              : 'Đóng thông báo',
                          onPressed: widget.onClose,
                          icon: const Icon(
                            Icons.close,
                            size: 17,
                            semanticLabel: 'Đóng thông báo',
                          ),
                          style: IconButton.styleFrom(
                            minimumSize: const Size(28, 28),
                            padding: EdgeInsets.zero,
                            tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                            foregroundColor: _muted(context),
                          ),
                        ),
                      ],
                    ),
                    if (widget.actions != null) ...[
                      const SizedBox(height: 12),
                      widget.actions!,
                    ],
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
