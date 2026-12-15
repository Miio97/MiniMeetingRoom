part of 'meeting_app.dart';

class _Meeting extends StatefulWidget {
  final AppController app;
  const _Meeting({required this.app});
  @override
  State<_Meeting> createState() => _MeetingState();
}

class _MeetingState extends State<_Meeting> {
  int panel = 0;
  int watchingGame = 0;
  bool get inGame => watchingGame != 0 && watchingGame == app.gameSession;

  Future<void> _toggleGame() async {
    if (app.gameSession == 0) {
      await app.gameCommand('GAME_OPEN');
      if (!mounted || app.gameSession == 0) return;
    }
    setState(() {
      watchingGame = inGame ? 0 : app.gameSession;
      if (inGame) {
        showPanel = false;
        whiteboard = document = false;
      }
    });
  }

  bool showPanel = false, whiteboard = false, document = false, controls = true;
  final chat = TextEditingController();
  final chatScroll = ScrollController();
  Timer? timer;
  AppController get app => widget.app;
  @override
  void initState() {
    super.initState();
    chatScroll.addListener(() {
      if (chatScroll.position.extentAfter < 80) app.loadOlderMessages();
    });
    timer = Timer.periodic(const Duration(seconds: 1), (_) {
      if (mounted) setState(() {});
    });
  }

  @override
  void dispose() {
    timer?.cancel();
    chatScroll.dispose();
    chat.dispose();
    super.dispose();
  }

  void _open(int value) => setState(() {
    showPanel = panel != value || !showPanel;
    panel = value;
  });
  void _devices() => showDialog<void>(
    context: context,
    builder: (_) => Dialog(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 640),
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Row(
                children: [
                  const Expanded(
                    child: Text(
                      'Cài đặt cuộc họp',
                      style: TextStyle(
                        fontSize: 22,
                        fontWeight: FontWeight.bold,
                      ),
                    ),
                  ),
                  IconButton(
                    tooltip: 'Đóng',
                    onPressed: () => Navigator.pop(context),
                    icon: const Icon(Icons.close),
                  ),
                ],
              ),
              _DeviceSettings(app: app),
            ],
          ),
        ),
      ),
    ),
  );
  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, c) {
      final narrow = c.maxWidth < 900;
      final hasGame = app.host || app.gameSession != 0;
      final elapsed = app.joinedAt == null
          ? 0
          : DateTime.now().difference(app.joinedAt!).inSeconds;
      return Column(
        children: [
          Container(
            height: 76,
            padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 12),
            decoration: BoxDecoration(
              color: Theme.of(context).colorScheme.surface,
              border: Border(bottom: BorderSide(color: _line(context))),
            ),
            child: Row(
              children: [
                Container(
                  width: 36,
                  height: 36,
                  decoration: BoxDecoration(
                    color: _accent,
                    borderRadius: BorderRadius.circular(10),
                  ),
                  child: const Icon(
                    Icons.videocam_outlined,
                    color: Colors.white,
                    size: 22,
                  ),
                ),
                const SizedBox(width: 12),
                ConstrainedBox(
                  constraints: BoxConstraints(
                    maxWidth: math.max(
                      30,
                      c.maxWidth - (narrow ? 160 : 390) - (hasGame ? 132 : 0),
                    ),
                  ),
                  child: Column(
                    mainAxisAlignment: MainAxisAlignment.center,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        app.room!['name'] as String,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(
                          fontSize: 17,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      const SizedBox(height: 5),
                      Text(
                        '${app.room!['joinCode']}  ·  ${app.room!['locked'] == true ? 'Phòng đang khóa' : 'Phòng đang mở'}',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(fontSize: 12, color: _muted(context)),
                      ),
                    ],
                  ),
                ),
                IconButton(
                  tooltip: 'Sao chép mã phòng',
                  onPressed: () async {
                    await Clipboard.setData(
                      ClipboardData(text: app.room!['joinCode'] as String),
                    );
                    if (context.mounted) {
                      ScaffoldMessenger.of(context).showSnackBar(
                        const SnackBar(content: Text('Đã sao chép mã phòng.')),
                      );
                    }
                  },
                  icon: const Icon(Icons.copy_outlined, size: 20),
                ),
                if (hasGame) ...[
                  if (narrow) const Spacer(),
                  ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 132),
                    child: FilledButton.tonalIcon(
                      key: const ValueKey('meeting-game'),
                      style: FilledButton.styleFrom(
                        minimumSize: const Size(0, 40),
                        padding: const EdgeInsets.symmetric(horizontal: 10),
                        backgroundColor: app.gameSession != 0 ? _lime : null,
                        foregroundColor: app.gameSession != 0 ? _ink : null,
                      ),
                      onPressed:
                          app.gameSession == 0 &&
                              (app.gamePending ||
                                  app.recovering ||
                                  !app.signal.connected)
                          ? null
                          : _toggleGame,
                      icon: Icon(
                        inGame
                            ? Icons.arrow_back
                            : Icons.sports_esports_outlined,
                        size: 19,
                      ),
                      label: FittedBox(
                        fit: BoxFit.scaleDown,
                        child: Text(inGame ? 'Về cuộc họp' : 'Mini game'),
                      ),
                    ),
                  ),
                ],
                if (!narrow) ...[
                  const Spacer(),
                  Text(
                    '${app.participants.length}/${app.room!['capacity'] ?? 10} người',
                    style: TextStyle(fontSize: 12, color: _muted(context)),
                  ),
                  const SizedBox(width: 16),
                  if (app.media.network case final JsonMap network)
                    Flexible(
                      child: Tooltip(
                        message:
                            'RTT ${network['rttMs']?.round() ?? '?'} ms · Mất gói ${network['lossPct']?.toStringAsFixed(1) ?? '?'}%',
                        child: Text(
                          'AUTO · ${network['profile']} · ${((network['bitrate'] as num? ?? 0) / 1000).round()} kb/s',
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                    ),
                  const SizedBox(width: 8),
                  Text(
                    _duration(elapsed),
                    style: const TextStyle(fontFamily: 'Source Code Pro'),
                  ),
                  const SizedBox(width: 16),
                  Tooltip(
                    message: app.recovering
                        ? 'Đang kết nối lại'
                        : app.signal.connected
                        ? 'Đã kết nối'
                        : 'Chưa kết nối máy chủ',
                    child: Icon(
                      Icons.signal_cellular_alt,
                      size: 22,
                      color: app.signal.connected
                          ? _muted(context)
                          : Colors.orange,
                    ),
                  ),
                ],
              ],
            ),
          ),
          Expanded(
            child: Stack(
              children: [
                // Keep audio mounted when switching between the stage and panels.
                for (final feed in app.media.feeds.where(
                  (f) => f.kind == 'AUDIO' || f.kind == 'SCREEN_AUDIO',
                ))
                  Positioned(
                    left: 0,
                    bottom: 0,
                    width: 1,
                    height: 1,
                    child: mediaView(feed),
                  ),
                Positioned.fill(
                  child: narrow && showPanel
                      ? _sidePanel()
                      : Row(
                          children: [
                            Expanded(
                              child: inGame
                                  ? _MiniGame(
                                      app: app,
                                      key: ValueKey(app.game!['revision']),
                                    )
                                  : whiteboard
                                  ? _Whiteboard(app: app)
                                  : document
                                  ? _DocumentEditor(
                                      app: app,
                                      onClose: () =>
                                          setState(() => document = false),
                                    )
                                  : _stage(),
                            ),
                            if (showPanel)
                              SizedBox(width: 336, child: _sidePanel()),
                          ],
                        ),
                ),
                if (app.reaction != null)
                  Positioned(
                    left: 24,
                    bottom: 24,
                    child: IgnorePointer(
                      child: Card(
                        child: Padding(
                          padding: const EdgeInsets.all(16),
                          child: Text(
                            app.reaction!,
                            style: const TextStyle(fontSize: 24),
                          ),
                        ),
                      ),
                    ),
                  ),
              ],
            ),
          ),
          if (controls)
            _toolbar(c.maxWidth, elapsed)
          else
            Align(
              alignment: Alignment.center,
              child: TextButton.icon(
                onPressed: () => setState(() => controls = true),
                icon: const Icon(Icons.keyboard_arrow_up),
                label: const Text('Hiện thanh điều khiển'),
              ),
            ),
        ],
      );
    },
  );
  Widget _stage() {
    final screen = app.media.feeds.where((f) => f.kind == 'SCREEN').firstOrNull;
    final focused = app.participants
        .where((p) => p['participantId'] == app.focusedParticipant)
        .firstOrNull;
    final primary = screen != null
        ? _sharedScreen(screen)
        : focused != null
        ? _participantTile(focused, primary: true)
        : const Center(child: Text('Đang đồng bộ cuộc họp…'));
    final members = app.stageMembers;
    Widget strip(bool horizontal) => SizedBox(
      key: ValueKey(horizontal ? 'meeting-top-strip' : 'meeting-side-strip'),
      width: horizontal ? null : 176,
      height: horizontal ? 116 : null,
      child: LayoutBuilder(
        builder: (context, box) {
          final n = members.length;
          final scale = math.max(
            0.0,
            math.min(
              1.0,
              math.min(
                (box.maxWidth - 16 - (horizontal ? (n - 1) * 8 : 0)) /
                    (horizontal ? n * 160 : 160),
                (box.maxHeight - 16 - (horizontal ? 0 : (n - 1) * 8)) /
                    (horizontal ? 100 : n * 100),
              ),
            ),
          );
          final children = <Widget>[
            for (var i = 0; i < n; i++) ...[
              if (i > 0)
                SizedBox(width: horizontal ? 8 : 0, height: horizontal ? 0 : 8),
              SizedBox(
                key: ValueKey('thumbnail-${members[i]['participantId']}'),
                width: 160 * scale,
                height: 100 * scale,
                child: _participantTile(members[i]),
              ),
            ],
          ];
          return Center(
            child: horizontal
                ? Row(mainAxisSize: MainAxisSize.min, children: children)
                : Column(mainAxisSize: MainAxisSize.min, children: children),
          );
        },
      ),
    );
    final layout = Padding(
      padding: const EdgeInsets.all(12),
      child: Column(
        children: [
          Expanded(
            child: app.meetingLayout == 'float'
                ? Stack(
                    fit: StackFit.expand,
                    children: [
                      primary,
                      if (members.isNotEmpty)
                        Positioned(
                          right: 12,
                          bottom: 12,
                          width: 180,
                          height: 130,
                          child: _participantTile(members.first),
                        ),
                    ],
                  )
                : app.meetingLayout == 'top'
                ? Column(
                    children: [
                      if (members.isNotEmpty) strip(true),
                      Expanded(child: primary),
                    ],
                  )
                : Row(
                    children: [
                      if (app.meetingLayout == 'left' && members.isNotEmpty)
                        strip(false),
                      Expanded(child: primary),
                      if (app.meetingLayout == 'right' && members.isNotEmpty)
                        strip(false),
                    ],
                  ),
          ),
        ],
      ),
    );
    final notice = app.media.notice;
    return Stack(
      fit: StackFit.expand,
      children: [
        layout,
        if (notice != null)
          Positioned(left: 16, right: 16, bottom: 16, child: _Notice(notice)),
      ],
    );
  }

  Widget _sharedScreen(MediaFeed screen) {
    final name = screen.local
        ? 'Bạn'
        : app.participants
                  .where((p) => p['participantId'] == screen.participantId)
                  .firstOrNull?['displayName'] ??
              'Thành viên';
    return Column(
      children: [
        Row(
          children: [
            const Icon(Icons.screen_share_outlined, color: _teal, size: 18),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                '$name đang chia sẻ màn hình',
                overflow: TextOverflow.ellipsis,
              ),
            ),
            if (screen.local)
              TextButton(
                onPressed: app.busy
                    ? null
                    : () => app.perform(() => app.media.stop('SCREEN')),
                child: const Text('Dừng chia sẻ'),
              ),
          ],
        ),
        Expanded(
          child: ClipRRect(
            borderRadius: BorderRadius.circular(16),
            child: ColoredBox(
              color: _tileSurface,
              child: mediaView(
                screen,
                key: const ValueKey('main-screen-video'),
              ),
            ),
          ),
        ),
      ],
    );
  }

  Widget _participantTile(JsonMap person, {bool primary = false}) {
    final local = person['participantId'] == app.self;
    final feed = app.media.feeds
        .where(
          (f) =>
              f.kind == 'VIDEO' &&
              (local ? f.local : f.participantId == person['participantId']),
        )
        .firstOrNull;
    final name = person['displayName'] as String? ?? 'Thành viên';
    final hand = app.raisedHands.contains(person['participantId']);
    final muted = local
        ? !app.media.publishing.contains('AUDIO')
        : (person['mediaState'] as Map?)?['audioPublishing'] != true;
    final avatarColor = _avatarColor(name);
    return Container(
      decoration: BoxDecoration(
        color: Color.lerp(_tileSurface, avatarColor, .18),
        borderRadius: BorderRadius.circular(20),
        border: Border.all(
          color: hand ? _lime : const Color(0xff3c5145),
          width: hand ? 2 : 1,
        ),
      ),
      clipBehavior: Clip.antiAlias,
      child: Stack(
        children: [
          Positioned.fill(
            child: feed != null
                ? mediaView(
                    feed,
                    key: primary ? const ValueKey('main-camera-video') : null,
                  )
                : LayoutBuilder(
                    builder: (context, c) => Stack(
                      alignment: Alignment.center,
                      children: [
                        Positioned(
                          right: -45,
                          top: -70,
                          child: Container(
                            width: 240,
                            height: 240,
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              border: Border.all(
                                color: Colors.white.withValues(alpha: .035),
                                width: 40,
                              ),
                            ),
                          ),
                        ),
                        Padding(
                          padding: EdgeInsets.only(bottom: primary ? 0 : 30),
                          child: Center(
                            child: FittedBox(
                              fit: BoxFit.scaleDown,
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Container(
                                    padding: const EdgeInsets.all(7),
                                    decoration: BoxDecoration(
                                      shape: BoxShape.circle,
                                      border: Border.all(
                                        color: Colors.white.withValues(
                                          alpha: .12,
                                        ),
                                      ),
                                    ),
                                    child: CircleAvatar(
                                      radius: c.maxHeight < 180 ? 24 : 40,
                                      backgroundColor: avatarColor,
                                      foregroundColor: Colors.white,
                                      child: Text(
                                        _initials(name),
                                        style: TextStyle(
                                          fontSize: c.maxHeight < 180 ? 18 : 27,
                                          fontWeight: FontWeight.w500,
                                        ),
                                      ),
                                    ),
                                  ),
                                  if (primary && c.maxHeight >= 220) ...[
                                    const SizedBox(height: 16),
                                    const Text(
                                      'Camera đang tắt hoặc đang chờ video',
                                      style: TextStyle(
                                        fontSize: 11,
                                        color: Color(0xffa6bdb0),
                                      ),
                                    ),
                                  ],
                                ],
                              ),
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
          ),
          Positioned(
            left: primary ? 14 : 6,
            bottom: primary ? 14 : 5,
            right: primary ? 14 : 6,
            child: Row(
              children: [
                Flexible(
                  child: Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 7,
                    ),
                    decoration: BoxDecoration(
                      color: const Color(0x99101f1a),
                      borderRadius: BorderRadius.circular(8),
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          muted
                              ? Icons.mic_off_outlined
                              : Icons.mic_none_outlined,
                          size: 14,
                          color: muted ? const Color(0xffe9b8aa) : _lime,
                        ),
                        const SizedBox(width: 7),
                        Flexible(
                          child: Text(
                            '$name${local ? ' (Bạn)' : ''}',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              color: Colors.white,
                              fontSize: 11,
                              fontWeight: FontWeight.w500,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
                if (person['role'] == 'HOST') ...[
                  const SizedBox(width: 8),
                  const Tooltip(
                    message: 'Chủ phòng',
                    child: Icon(Icons.verified_rounded, size: 17, color: _lime),
                  ),
                ],
              ],
            ),
          ),
          if (hand)
            const Positioned(
              right: 16,
              top: 16,
              child: Icon(Icons.front_hand_rounded, color: _lime),
            ),
        ],
      ),
    );
  }

  Widget _button(
    String label,
    IconData icon,
    VoidCallback? action, {
    bool selected = false,
    bool danger = false,
  }) => Tooltip(
    message: label,
    child: IconButton.filledTonal(
      style: IconButton.styleFrom(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
        minimumSize: const Size(44, 44),
        backgroundColor: danger
            ? const Color(0xffc93546)
            : selected
            ? Theme.of(context).colorScheme.primaryContainer
            : Theme.of(context).colorScheme.surfaceContainerHighest,
        foregroundColor: danger ? Colors.white : null,
      ),
      onPressed: action,
      icon: Icon(icon, size: 21),
    ),
  );
  Widget _mediaButton(String kind, bool on, bool disabled) {
    final mic = kind == 'AUDIO';
    return Container(
      padding: const EdgeInsets.all(3),
      decoration: BoxDecoration(
        color: on
            ? Theme.of(context).colorScheme.surface
            : app.darkMode
            ? const Color(0xff3d242a)
            : const Color(0xfffce8eb),
        border: on ? Border.all(color: _line(context)) : null,
        borderRadius: BorderRadius.circular(30),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          SizedBox(
            width: 28,
            height: 36,
            child: IconButton(
              padding: EdgeInsets.zero,
              tooltip: mic ? 'Chọn micro và loa' : 'Chọn camera',
              onPressed: _devices,
              icon: Icon(
                Icons.keyboard_arrow_up,
                size: 18,
                color: on ? _muted(context) : const Color(0xffc93546),
              ),
            ),
          ),
          SizedBox(
            width: 40,
            height: 36,
            child: IconButton.filled(
              tooltip: mic
                  ? (on ? 'Tắt micro' : 'Bật micro')
                  : (on ? 'Tắt camera' : 'Bật camera'),
              style: IconButton.styleFrom(
                backgroundColor: on
                    ? _elevated(context)
                    : const Color(0xffc93546),
                foregroundColor: on
                    ? Theme.of(context).colorScheme.onSurface
                    : Colors.white,
                disabledBackgroundColor: _elevated(context),
              ),
              onPressed: disabled
                  ? null
                  : () => app.perform(() => app.media.toggle(kind)),
              icon: Icon(
                mic
                    ? (on ? Icons.mic : Icons.mic_off_outlined)
                    : (on
                          ? Icons.videocam_outlined
                          : Icons.videocam_off_outlined),
                size: 20,
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _toolbar(double width, int elapsed) {
    final disabled = app.busy || app.recovering || !app.signal.connected;
    final main = Wrap(
      alignment: WrapAlignment.center,
      spacing: 8,
      runSpacing: 6,
      crossAxisAlignment: WrapCrossAlignment.center,
      children: [
        _mediaButton('AUDIO', app.media.publishing.contains('AUDIO'), disabled),
        _mediaButton('VIDEO', app.media.publishing.contains('VIDEO'), disabled),
        _button(
          'Chia sẻ màn hình',
          Icons.present_to_all_outlined,
          disabled ? null : () => app.perform(() => app.media.toggle('SCREEN')),
          selected: app.media.publishing.contains('SCREEN'),
        ),
        PopupMenuButton<String>(
          tooltip: 'Thả cảm xúc',
          enabled: !disabled,
          icon: const Icon(Icons.sentiment_satisfied_alt, size: 21),
          onSelected: (v) => app.perform(() => app.sendReaction(v)),
          itemBuilder: (_) => [
            for (final r in [
              ('LIKE', '👍 Thích'),
              ('CLAP', '👏 Vỗ tay'),
              ('HEART', '❤️ Yêu thích'),
              ('LAUGH', '😄 Vui vẻ'),
              ('WOW', '😮 Bất ngờ'),
              ('PARTY', '🎉 Chúc mừng'),
            ])
              PopupMenuItem(value: r.$1, child: Text(r.$2)),
          ],
        ),
        _button(
          app.raisedHands.contains(app.self) ? 'Hạ tay' : 'Giơ tay',
          Icons.front_hand_outlined,
          disabled ? null : () => app.perform(app.setHand),
          selected: app.raisedHands.contains(app.self),
        ),
        PopupMenuButton<String>(
          tooltip: 'Tùy chọn khác',
          icon: const Icon(Icons.more_horiz),
          onSelected: (v) {
            if (v == 'settings') _devices();
            if (v == 'hide') setState(() => controls = false);
            if (v == 'theme') app.toggleTheme();
            if (v == 'audio') app.perform(app.media.enablePlayback);
          },
          itemBuilder: (_) => const [
            PopupMenuItem(value: 'settings', child: Text('Cài đặt')),
            PopupMenuItem(value: 'audio', child: Text('Bật âm thanh')),
            PopupMenuItem(value: 'hide', child: Text('Ẩn thanh điều khiển')),
            PopupMenuItem(
              value: 'theme',
              child: Text('Đổi giao diện sáng / tối'),
            ),
          ],
        ),
        _button(
          'Rời phòng',
          Icons.call_end,
          disabled ? null : _leave,
          danger: true,
        ),
      ],
    );
    final panels = Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        PopupMenuButton<String>(
          key: const ValueKey('meeting-layout'),
          tooltip: 'Bố cục',
          initialValue: app.meetingLayout,
          onSelected: app.setMeetingLayout,
          itemBuilder: (_) => [
            for (final item in [
              ('left', '3 ô bên trái'),
              ('right', '3 ô bên phải'),
              ('top', '5 ô phía trên'),
              ('float', '1 ô nổi'),
            ])
              PopupMenuItem(value: item.$1, child: Text(item.$2)),
          ],
          icon: const Icon(Icons.dashboard_customize_outlined),
        ),

        _button(
          'Trong cuộc họp',
          Icons.people_outline,
          () => _open(1),
          selected: showPanel,
        ),
        const SizedBox(width: 8),
        _button(
          'Bảng trắng',
          Icons.draw_outlined,
          () => setState(() {
            whiteboard = !whiteboard;
            watchingGame = 0;
            document = false;
            if (width < 900) showPanel = false;
          }),
          selected: whiteboard,
        ),
        const SizedBox(width: 8),
        _button(
          'Tài liệu',
          Icons.description_outlined,
          () => setState(() {
            document = !document;
            watchingGame = 0;
            whiteboard = false;
            if (width < 900) showPanel = false;
          }),
          selected: document,
        ),
        const SizedBox(width: 8),
        _button(
          'Ẩn thanh điều khiển',
          Icons.visibility_off_outlined,
          () => setState(() => controls = false),
        ),
      ],
    );
    final controlGroup = Container(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
      decoration: BoxDecoration(
        color: _elevated(context),
        borderRadius: BorderRadius.circular(16),
      ),
      child: main,
    );
    final now = DateTime.now();
    final clock =
        '${now.hour.toString().padLeft(2, '0')}:${now.minute.toString().padLeft(2, '0')}';
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 12),
      decoration: BoxDecoration(
        color: Theme.of(context).colorScheme.surface,
        border: Border(top: BorderSide(color: _line(context))),
      ),
      child: width >= 1100
          ? Row(
              children: [
                Expanded(
                  child: Row(
                    children: [
                      Text(
                        clock,
                        style: const TextStyle(fontFamily: 'Source Code Pro'),
                      ),
                      if (width > 1250) ...[
                        const SizedBox(width: 10),
                        Text(
                          'Trong cuộc họp',
                          style: TextStyle(
                            fontSize: 12,
                            color: _muted(context),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
                controlGroup,
                Expanded(
                  child: Align(alignment: Alignment.centerRight, child: panels),
                ),
              ],
            )
          : Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [Text(clock), panels],
                ),
                const SizedBox(height: 8),
                controlGroup,
              ],
            ),
    );
  }

  Widget _sidePanel() => Container(
    decoration: BoxDecoration(
      color: Theme.of(context).colorScheme.surface,
      border: Border(left: BorderSide(color: _line(context))),
    ),
    child: Material(
      color: Theme.of(context).colorScheme.surface,
      child: Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 12, 4, 8),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    switch (panel) {
                      1 => 'Thành viên (${app.participants.length})',
                      2 => 'Tệp trong phòng',
                      3 => 'Chờ duyệt',
                      4 => 'Tài liệu chung',
                      _ => 'Trong cuộc họp',
                    },
                    style: const TextStyle(
                      fontSize: 17,
                      fontWeight: FontWeight.bold,
                    ),
                  ),
                ),
                IconButton(
                  tooltip: 'Đóng bảng bên',
                  onPressed: () => setState(() => showPanel = false),
                  icon: const Icon(Icons.close, size: 20),
                ),
              ],
            ),
          ),
          SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: Row(
              children: [
                for (final tab in [
                  (1, 'Thành viên'),
                  (0, 'Chat'),
                  (2, 'Tệp'),
                  if (app.host) (3, 'Chờ duyệt'),
                ])
                  TextButton(
                    onPressed: () => setState(() => panel = tab.$1),
                    style: TextButton.styleFrom(
                      backgroundColor: panel == tab.$1
                          ? Theme.of(context).colorScheme.primaryContainer
                          : null,
                    ),
                    child: Text(tab.$2),
                  ),
              ],
            ),
          ),
          const Divider(height: 1),
          Expanded(
            child: switch (panel) {
              1 => _people(),
              2 => _files(),
              3 => _admission(),
              4 => _DocumentEditor(app: app),
              _ => _chat(),
            },
          ),
        ],
      ),
    ),
  );
  Future<void> _leave() async {
    if (!app.host) {
      await app.perform(() => app.leave());
      return;
    }
    final others = app.participants
        .where((p) => p['participantId'] != app.self)
        .toList();
    final successor = await showDialog<String>(
      context: context,
      builder: (context) => SimpleDialog(
        title: const Text('Rời cuộc họp'),
        children: [
          const Padding(
            padding: EdgeInsets.all(16),
            child: Text(
              'Chọn chủ phòng kế nhiệm hoặc đóng cuộc họp cho mọi người.',
            ),
          ),
          for (final person in others)
            SimpleDialogOption(
              onPressed: () =>
                  Navigator.pop(context, person['participantId'] as String),
              child: Padding(
                padding: const EdgeInsets.all(8),
                child: Text('Chuyển chủ phòng cho ${person['displayName']}'),
              ),
            ),
          SimpleDialogOption(
            onPressed: () => Navigator.pop(context, 'close'),
            child: const Padding(
              padding: EdgeInsets.all(8),
              child: Text(
                'Đóng cuộc họp cho tất cả',
                style: TextStyle(color: Colors.redAccent),
              ),
            ),
          ),
        ],
      ),
    );
    if (successor != null) {
      await app.perform(
        () => app.leave(
          closeRoom: successor == 'close',
          successor: successor == 'close' ? null : successor,
        ),
      );
    }
  }

  Widget _chat() => Column(
    children: [
      Expanded(
        child: app.messages.isEmpty
            ? Center(
                child: app.hasOlderMessages
                    ? TextButton(
                        onPressed: app.loadOlderMessages,
                        child: const Text('Tải lại lịch sử chat'),
                      )
                    : const Text('Bắt đầu cuộc trò chuyện.'),
              )
            : ListView.builder(
                controller: chatScroll,
                reverse: true,
                padding: const EdgeInsets.all(16),
                itemCount: app.messages.length + (app.hasOlderMessages ? 1 : 0),
                itemBuilder: (context, i) {
                  if (i == app.messages.length) {
                    return TextButton(
                      onPressed: app.loadOlderMessages,
                      child: const Text('Tải tin nhắn cũ hơn'),
                    );
                  }
                  final message = app.messages[app.messages.length - 1 - i];
                  return Padding(
                    key: ValueKey(message['id']),
                    padding: const EdgeInsets.only(bottom: 18),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          message['displayName'] as String? ?? 'Thành viên',
                          style: const TextStyle(
                            color: _accent,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 4),
                        SelectableText(message['content'] as String),
                      ],
                    ),
                  );
                },
              ),
      ),
      Padding(
        padding: const EdgeInsets.all(12),
        child: Row(
          children: [
            Expanded(
              child: TextField(
                controller: chat,
                maxLength: 2000,
                minLines: 1,
                maxLines: 4,
                decoration: const InputDecoration(
                  hintText: 'Gửi tin nhắn…',
                  counterText: '',
                ),
                onSubmitted: (_) => _send(),
              ),
            ),
            IconButton(
              tooltip: 'Gửi tin nhắn',
              onPressed: app.busy || app.recovering ? null : _send,
              icon: const Icon(Icons.send),
            ),
          ],
        ),
      ),
    ],
  );
  Future<void> _send() async {
    final text = chat.text.trim();
    if (text.isEmpty) return;
    await app.perform(() => app.sendChat(text));
    if (app.error == null) chat.clear();
  }

  Widget _people() => ListView(
    padding: const EdgeInsets.all(12),
    children: [
      if (app.host) ...[
        SwitchListTile(
          title: const Text('Khóa phòng'),
          value: app.room!['locked'] == true,
          onChanged: app.busy ? null : (_) => app.perform(app.lockRoom),
        ),
        SwitchListTile(
          title: const Text('Duyệt người tham gia'),
          value: (app.admissionState?['room'] as JsonMap?)?['approval'] == true,
          onChanged: app.busy
              ? null
              : (value) => app.perform(
                  () => app.control('ROOM_SETTINGS', approval: value),
                ),
        ),
        for (final waiting
            in (app.admissionState?['waiting'] as List? ?? []).cast<JsonMap>())
          ListTile(
            title: Text(waiting['name'] as String),
            subtitle: const Text('Đang chờ duyệt'),
            trailing: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                IconButton(
                  tooltip: 'Duyệt',
                  onPressed: app.busy
                      ? null
                      : () => app.perform(
                          () => app.control(
                            'ROOM_PENDING_APPROVE',
                            target: waiting['userId'] as int,
                          ),
                        ),
                  icon: const Icon(Icons.check),
                ),
                IconButton(
                  tooltip: 'Từ chối',
                  onPressed: app.busy
                      ? null
                      : () => app.perform(
                          () => app.control(
                            'ROOM_PENDING_REJECT',
                            target: waiting['userId'] as int,
                          ),
                        ),
                  icon: const Icon(Icons.close),
                ),
              ],
            ),
          ),
        const Divider(),
      ],
      for (final person in app.participants)
        ListTile(
          key: ValueKey(person['participantId']),
          leading: CircleAvatar(
            child: app.raisedHands.contains(person['participantId'])
                ? const Icon(Icons.front_hand, size: 20)
                : Text(_initials(person['displayName'] as String)),
          ),
          title: Text(
            '${person['displayName']}${person['participantId'] == app.self ? ' (bạn)' : ''}',
          ),
          subtitle: Row(
            children: [
              Flexible(
                child: Text(
                  person['role'] == 'HOST' ? 'Chủ phòng' : 'Thành viên',
                  overflow: TextOverflow.ellipsis,
                ),
              ),
              const SizedBox(width: 8),
              if (person['mediaState'] case final Map state) ...[
                Icon(
                  state['audioPublishing'] == true ? Icons.mic : Icons.mic_off,
                  size: 16,
                  semanticLabel: state['audioPublishing'] == true
                      ? 'Đang phát micro'
                      : 'Đã tắt micro',
                ),
                const SizedBox(width: 4),
                Icon(
                  state['videoPublishing'] == true
                      ? Icons.videocam
                      : Icons.videocam_off,
                  size: 16,
                  semanticLabel: state['videoPublishing'] == true
                      ? 'Đang phát camera'
                      : 'Đã tắt camera',
                ),
              ],
            ],
          ),
          trailing: app.host && person['participantId'] != app.self
              ? PopupMenuButton<String>(
                  onSelected: (action) => app.perform(() async {
                    if (action == 'KICK') {
                      await app.kick(person['participantId'] as String);
                    } else if (action == 'HOST') {
                      await app.roomCommand('TRANSFER_HOST', {
                        'targetParticipantId': person['participantId'],
                      });
                    } else {
                      await app.roomCommand('STOP_PUBLISH', {
                        'targetParticipantId': person['participantId'],
                        'kind': action,
                      });
                    }
                  }),
                  itemBuilder: (_) => const [
                    PopupMenuItem(
                      value: 'HOST',
                      child: Text('Chuyển quyền chủ phòng'),
                    ),
                    PopupMenuItem(value: 'AUDIO', child: Text('Tắt micro')),
                    PopupMenuItem(value: 'VIDEO', child: Text('Tắt camera')),
                    PopupMenuItem(
                      value: 'KICK',
                      child: Text('Mời ra khỏi phòng'),
                    ),
                  ],
                )
              : null,
        ),
    ],
  );
  Widget _files() => Column(
    children: [
      if (app.signal.rtcFiles)
        FilledButton.icon(
          onPressed: app.busy || app.recovering
              ? null
              : () => app.perform(app.shareDirect),
          icon: const Icon(Icons.share),
          label: const Text('Chia sẻ trực tiếp'),
        ),
      if (app.signal.rtcFiles)
        const Text('Giữ tab mở để người trong phòng tải từ máy bạn.'),
      Padding(
        padding: const EdgeInsets.all(12),
        child: Row(
          children: [
            Expanded(
              child: FilledButton.icon(
                onPressed:
                    app.busy ||
                        app.recovering ||
                        !app.signal.serverFiles ||
                        app.pendingUpload != null
                    ? null
                    : () => app.perform(app.chooseUpload),
                icon: const Icon(Icons.upload_file),
                label: const Text('Lưu lên server'),
              ),
            ),
            IconButton(
              tooltip: 'Làm mới tệp',
              onPressed: app.busy ? null : () => app.perform(app.refreshFiles),
              icon: const Icon(Icons.refresh),
            ),
          ],
        ),
      ),
      Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16),
        child: Text(
          'Tối đa 64 MiB trên web · Xác minh SHA-256',
          style: TextStyle(color: _muted(context), fontSize: 12),
        ),
      ),
      if (!app.signal.serverFiles && !app.signal.rtcFiles)
        const Padding(
          padding: EdgeInsets.all(16),
          child: Text('Máy chủ chưa bật chế độ tệp dùng chung.'),
        ),
      if (app.pendingUpload != null)
        ListTile(
          title: Text(app.pendingUpload!.file.name),
          subtitle: const Text('Lượt tải lên đang chờ hoàn tất'),
          trailing: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              IconButton(
                tooltip: 'Thử lại',
                onPressed: app.busy
                    ? null
                    : () => app.perform(app.uploadPending),
                icon: const Icon(Icons.refresh),
              ),
              IconButton(
                tooltip: 'Hủy lượt tải lên',
                onPressed: app.busy
                    ? null
                    : () => app.perform(app.cancelUpload),
                icon: const Icon(Icons.close),
              ),
            ],
          ),
        ),
      Expanded(
        child: ListView(
          children: [
            for (final file in [...app.directOffers, ...app.roomFiles])
              ListTile(
                leading: const Icon(Icons.insert_drive_file_outlined),
                title: Text(file['originalName'] as String),
                subtitle: Text(
                  '${((file['sizeBytes'] as num) / 1024).toStringAsFixed(1)} KiB · ${file['senderName']} · ${file['rtc'] == true ? 'Trực tiếp' : 'Server'}',
                ),
                trailing: IconButton(
                  tooltip: 'Tải xuống',
                  onPressed: app.busy || app.recovering
                      ? null
                      : () => app.perform(() => app.downloadFile(file)),
                  icon: const Icon(Icons.download),
                ),
              ),
          ],
        ),
      ),
    ],
  );
  Widget _admission() {
    final waiting = (app.admissionState?['waiting'] as List? ?? [])
        .cast<JsonMap>();
    return ListView(
      padding: const EdgeInsets.all(16),
      children: [
        if (waiting.isEmpty)
          const Padding(
            padding: EdgeInsets.all(24),
            child: Text(
              'Không có thành viên nào đang chờ duyệt.',
              textAlign: TextAlign.center,
            ),
          ),
        for (final person in waiting)
          ListTile(
            title: Text(person['name'] as String? ?? ''),
            subtitle: const Text('Đang chờ tham gia'),
            trailing: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                IconButton(
                  tooltip: 'Duyệt',
                  onPressed: app.busy
                      ? null
                      : () => app.perform(
                          () => app.control(
                            'ROOM_PENDING_APPROVE',
                            target: person['userId'] as int,
                          ),
                        ),
                  icon: const Icon(Icons.check, color: _teal),
                ),
                IconButton(
                  tooltip: 'Từ chối',
                  onPressed: app.busy
                      ? null
                      : () => app.perform(
                          () => app.control(
                            'ROOM_PENDING_REJECT',
                            target: person['userId'] as int,
                          ),
                        ),
                  icon: const Icon(Icons.close),
                ),
              ],
            ),
          ),
      ],
    );
  }
}
