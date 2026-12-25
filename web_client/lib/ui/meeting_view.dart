part of 'meeting_app.dart';

class _Meeting extends StatefulWidget {
  final AppController app;
  const _Meeting({required this.app});
  @override
  State<_Meeting> createState() => _MeetingState();
}

class _MeetingState extends State<_Meeting> {
  final notifications = GlobalKey<_MeetingNotificationsState>();

  final _thumbnailKeys = List.generate(5, (_) => GlobalKey());

  static const reactions = [
    ('LIKE', '👍'),
    ('CLAP', '👏'),
    ('HEART', '❤'),
    ('LAUGH', '😂'),
    ('WOW', '😮'),
    ('PARTY', '🎉'),
  ];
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
        whiteboard = false;
      }
    });
  }

  bool showPanel = false, whiteboard = false, controls = true;
  final chat = TextEditingController();
  final chatScroll = ScrollController();
  final questionTarget = GlobalKey();
  int? questionId;

  Future<void> _jumpQuestion(int id) async {
    if (!app.messages.any((m) => m['id'] == id)) {
      app.warning('Tin nhắn không còn trong phần chat đã tải.');
      return;
    }
    _builtChatIds.clear();
    setState(() {
      questionId = id;
      panel = 0;
      showPanel = true;
    });
    // Chat rows have variable heights. Seek by visible message IDs, then align the exact row.
    for (int attempt = 0; attempt < 16; attempt++) {
      await WidgetsBinding.instance.endOfFrame;
      if (!mounted || questionId != id || !chatScroll.hasClients) return;
      final target = questionTarget.currentContext;
      if (target != null && target.mounted) {
        await Scrollable.ensureVisible(target, alignment: .5);
        if (mounted && questionId == id) setState(() => questionId = null);
        return;
      }
      final index = app.messages.reversed.toList().indexWhere((m) => m['id'] == id);
      if (index < 0) return;
      final pos = chatScroll.position;
      var next = pos.maxScrollExtent * index / math.max(1, app.messages.length - 1);
      if (attempt > 0) {
        final first = _builtChatIds.isEmpty ? null : _builtChatIds.reduce(math.min);
        if (first == null) return;
        next = pos.pixels + (id < first ? 1 : -1) * pos.viewportDimension;
      }
      _builtChatIds.clear();
      chatScroll.jumpTo(next.clamp(0.0, pos.maxScrollExtent));
    }
    if (mounted && questionId == id) setState(() => questionId = null);
  }
  final _builtChatIds = <int>{};
  Timer? timer;
  Timer? headerIdle, headerDwell, footerIdle;
  bool footerHover = false, footerFocus = false;
  bool pinned = readPreference('pin-controls') == 'true';
  void _togglePinControls() {
    setState(() {
      pinned = !pinned;
      if (pinned) controls = true;
    });
    writePreference('pin-controls', '$pinned');
    scheduleFooter();
  }

  void scheduleFooter() {
    footerIdle?.cancel();
    if (!controls || footerHover || footerFocus || pinned || accessibleHeader) {
      return;
    }
    footerIdle = Timer(const Duration(seconds: 3), () {
      if (!mounted) return;
      if (ModalRoute.of(context)?.isCurrent != true) {
        scheduleFooter();
        return;
      }
      setState(() => controls = false);
    });
  }

  void revealFooter() {
    if (!controls) setState(() => controls = true);
    scheduleFooter();
  }

  final headerShown = ValueNotifier(true);
  bool headerHovered = false, headerFocused = false;
  bool accessibleHeader = false;
  AppController get app => widget.app;
  MediaFeed? get _screen =>
      app.media.feeds.where((f) => f.kind == 'SCREEN').firstOrNull;

  void _scheduleHeader() {
    headerIdle?.cancel();
    if (!headerShown.value ||
        headerHovered ||
        headerFocused ||
        accessibleHeader) {
      return;
    }
    headerIdle = Timer(const Duration(seconds: 3), () {
      if (mounted) headerShown.value = false;
    });
  }

  void _showHeader() {
    headerDwell?.cancel();
    if (headerShown.value) return;
    headerShown.value = true;
    _scheduleHeader();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    accessibleHeader = MediaQuery.accessibleNavigationOf(context);
    scheduleFooter();
    if (accessibleHeader) headerShown.value = true;
    _scheduleHeader();
  }

  @override
  void initState() {
    super.initState();
    app.assistant.start();
    chatScroll.addListener(() {
      if (chatScroll.position.extentAfter < 80) app.loadOlderMessages();
    });
    timer = Timer.periodic(const Duration(seconds: 1), (_) {
      if (mounted && app.roomForeground) setState(() {});
    });
  }

  @override
  void dispose() {
    closeScreenScan();
    app.assistant.detach();
    footerIdle?.cancel();
    timer?.cancel();
    headerIdle?.cancel();
    headerDwell?.cancel();
    headerShown.dispose();
    chatScroll.dispose();
    chat.dispose();
    super.dispose();
  }

  void _open(int value) => setState(() {
    showPanel = panel != value || !showPanel;
    panel = value;
  });
  Future<void> _copyRoomValue(String value, bool link) async {
    try {
      await Clipboard.setData(ClipboardData(text: value));
      if (link) {
        notifications.currentState?.linkCopied();
      } else {
        notifications.currentState?.copied(value);
      }
    } catch (_) {
      notifications.currentState?.copyFailed();
    }
  }

  Widget _roomInfoMenu() {
    final code = app.room!['joinCode'] as String;
    final base = Uri.base;
    final link = Uri.parse(base.isScheme('https') || base.isScheme('http')
        ? base.origin : app.api.base.origin)
        .replace(path: '/', queryParameters: {'room': code}).toString();
    return PopupMenuButton<bool>(
      tooltip: 'Thông tin phòng',
      icon: const Icon(Icons.error_outline_rounded, size: 22),
      position: PopupMenuPosition.under,
      constraints: const BoxConstraints(maxWidth: 340),
      onSelected: (isLink) => _copyRoomValue(isLink ? link : code, isLink),
      itemBuilder: (_) => [
        for (final isLink in [false, true])
          PopupMenuItem<bool>(
            value: isLink,
            child: Tooltip(
              message: isLink ? 'Sao chép liên kết mời' : 'Sao chép mã phòng',
              child: Row(children: [
                Expanded(child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(isLink ? 'Liên kết mời' : 'Mã phòng',
                        style: const TextStyle(fontWeight: FontWeight.w600)),
                    Text(isLink ? link : code, maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: Theme.of(context).textTheme.bodySmall),
                  ],
                )),
                const SizedBox(width: 8),
                const Icon(Icons.copy_rounded, size: 18),
              ]),
            ),
          ),
      ],
    );
  }

  void _devices([
    _DeviceGroup group = _DeviceGroup.all,
    bool compact = false,
  ]) => _glass<void>(
    context: context,
    builder: (dialog) => Dialog(
      backgroundColor: Theme.of(dialog).colorScheme.surface
          .withValues(alpha: MediaQuery.highContrastOf(dialog) ? 1 : .88),
      insetPadding: const EdgeInsets.all(16),
      child: ConstrainedBox(
        constraints: BoxConstraints(
          maxWidth: group == _DeviceGroup.all ? 600 : 460,
        ),
        child: SingleChildScrollView(
          padding: EdgeInsets.all(
            MediaQuery.sizeOf(dialog).width < 480 ? 12 : 16,
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              LayoutBuilder(
                builder: (context, bounds) {
                  final all = group == _DeviceGroup.all;
                  final inline =
                      bounds.maxWidth >= 510 &&
                      MediaQuery.textScalerOf(context).scale(22) <= 26;
                  return Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Expanded(
                            child: Text(
                              switch (group) {
                                _DeviceGroup.audio => 'Chọn micro và loa',
                                _DeviceGroup.camera => 'Chọn camera',
                                _ => 'Cài đặt cuộc họp',
                              },
                              style: const TextStyle(
                                fontSize: 21,
                                fontWeight: FontWeight.bold,
                              ),
                            ),
                          ),
                          if (all && inline) ...[
                            _themeSelector(app),
                            const SizedBox(width: 12),
                          ],
                          IconButton(
                            tooltip: 'Đóng',
                            onPressed: () => Navigator.pop(dialog),
                            icon: const Icon(Icons.close),
                          ),
                        ],
                      ),
                      if (all && !inline) ...[
                        const SizedBox(height: 8),
                        _themeSelector(app),
                      ],
                    ],
                  );
                },
              ),
              if (group == _DeviceGroup.all) ...[
                if (compact)
                  Wrap(
                    children: [
                      TextButton(
                        onPressed: () =>
                            app.perform(() => app.media.toggle('SCREEN')),
                        child: Text(
                          app.media.publishing.contains('SCREEN')
                              ? 'Dừng chia sẻ màn hình'
                              : 'Chia sẻ màn hình',
                        ),
                      ),
                      TextButton(
                        onPressed: () => app.perform(app.setHand),
                        child: Text(
                          app.raisedHands.contains(app.self)
                              ? 'Hạ tay'
                              : 'Giơ tay',
                        ),
                      ),
                      for (final r in reactions)
                        TextButton(
                          onPressed: () =>
                              app.perform(() => app.sendReaction(r.$1)),
                          child: Text(r.$2),
                        ),
                    ],
                  ),
              ],
              const SizedBox(height: 8),
              _DeviceSettings(app: app, group: group),
              if (group == _DeviceGroup.all)
                AnimatedBuilder(
                  animation: app,
                  builder: (context, _) {
                    if (!app.host || app.room == null) return const SizedBox.shrink();
                    return Column(children: [
                      const SizedBox(height: 6),
                      SwitchListTile(
                        dense: true,
                        contentPadding: const EdgeInsets.symmetric(horizontal: 8),
                        title: const Text('Khóa phòng'),
                        value: app.room!['locked'] == true,
                        onChanged: app.busy || app.recovering ? null : (_) => app.perform(app.lockRoom),
                      ),
                      SwitchListTile(
                        dense: true,
                        contentPadding: const EdgeInsets.symmetric(horizontal: 8),
                        title: const Text('Duyệt người tham gia'),
                        value: (app.admissionState?['room'] as JsonMap?)?['approval'] == true,
                        onChanged: app.busy || app.recovering
                            ? null
                            : (value) => app.perform(
                                () => app.control('ROOM_SETTINGS', approval: value),
                              ),
                      ),
                    ]);
                  },
                ),
            ],
          ),
        ),
      ),
    ),
  );
  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, c) {
      final narrow = c.maxWidth < _Layout.split;
      final reading =
          showPanel &&
          panel == 0 &&
          chatScroll.hasClients &&
          chatScroll.position.extentBefore < 40;
      if (app.roomForeground && showPanel && panel == 0 && app.unreadChat > 0) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted &&
              showPanel &&
              panel == 0 &&
              chatScroll.hasClients &&
              chatScroll.position.extentBefore < 40 &&
              WidgetsBinding.instance.lifecycleState ==
                  AppLifecycleState.resumed) {
            app.readChat();
          }
        });
      }
      final screen = inGame || whiteboard ? null : _screen;
      final shareInHeader = screen != null && c.maxWidth >= 1100;
      final recording = app.recordingIds('active').isNotEmpty ||
          app.recordingIds('paused').isNotEmpty;
      final elapsed = app.joinedAt == null
          ? 0
          : DateTime.now().difference(app.joinedAt!).inSeconds;

      final duration = MediaQuery.disableAnimationsOf(context)
          ? Duration.zero
          : const Duration(milliseconds: 160);
      return ValueListenableBuilder<bool>(
        valueListenable: headerShown,
        // Keep the media subtree independent of header motion and pointer events.
        child: Listener(
          onPointerHover: (e) {
            if (e.localPosition.dy >= c.maxHeight - 80) revealFooter();
          },
          onPointerDown: (e) {
            if (!controls && e.kind == ui.PointerDeviceKind.touch) {
              revealFooter();
            }
          },
          child: Column(
            children: [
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
                      child: Row(
                        children: [
                          Expanded(
                            child: RepaintBoundary(
                              child: inGame
                                  ? Padding(
                                      padding: EdgeInsets.only(top: 76),
                                      child: _MiniGame(
                                        app: app,
                                        key: ValueKey(app.game!['revision']),
                                      ),
                                    )
                                  : whiteboard
                                  ? _Whiteboard(
                                      app: app,
                                      onClose: () =>
                                          setState(() => whiteboard = false),
                                    )
                                  : _stage(shareInHeader),
                            ),
                          ),
                          if (showPanel && !narrow)
                            SizedBox(width: 336, child: _sidePanel()),
                        ],
                      ),
                    ),
                    if (narrow && showPanel)
                      Positioned.fill(
                        left: c.maxWidth >= _Layout.mobile
                            ? c.maxWidth - 320
                            : 0,
                        child: Material(child: _sidePanel()),
                      ),
                    if (!reading &&
                        app.incomingChat != null &&
                        DateTime.now().isBefore(app.chatNoticeUntil!))
                      Positioned(
                        right: 12,
                        top: 66,
                        width: math.min(310.0, c.maxWidth - 24),
                        child: Card(
                          child: ListTile(
                            leading: const Icon(Icons.chat_outlined),
                            title: Text(
                              app.incomingChat!['displayName'] ??
                                  'Tin nhắn mới',
                              maxLines: 1,
                            ),
                            subtitle: Text(
                              app.incomingChat!['content'] ?? '',
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                            ),
                            onTap: () {
                              setState(() {
                                panel = 0;
                                showPanel = true;
                              });
                              WidgetsBinding.instance.addPostFrameCallback((_) {
                                if (mounted && chatScroll.hasClients) {
                                  chatScroll.jumpTo(0);
                                }
                              });
                            },
                          ),
                        ),
                      ),
                    if (app.reactions.isNotEmpty)
                      Positioned.fill(
                        child: IgnorePointer(
                          child: _ReactionLayer(reactions: app.reactions),
                        ),
                      ),
                  ],
                ),
              ),
              if (app.recovering || !app.signal.connected)
                Semantics(
                  liveRegion: true,
                  child: Text(
                    app.recovering
                        ? 'Đang kết nối lại…'
                        : 'Mất kết nối với phòng họp',
                  ),
                ),
              _CatchUpBar(app),
              AnimatedSize(
                duration: duration,
                curve: controls ? Curves.easeOut : Curves.easeIn,
                alignment: Alignment.topCenter,
                child: controls
                    ? Focus(
                        canRequestFocus: false,
                        onFocusChange: (v) {
                          footerFocus = v;
                          scheduleFooter();
                        },
                        child: MouseRegion(
                          onEnter: (_) {
                            footerHover = true;
                            revealFooter();
                          },
                          onExit: (_) {
                            footerHover = false;
                            scheduleFooter();
                          },
                          child: ConstrainedBox(
                            constraints: BoxConstraints(
                              maxHeight: c.maxHeight * .48,
                            ),
                            child: SingleChildScrollView(
                              reverse: true,
                              child: _toolbar(c.maxWidth, elapsed),
                            ),
                          ),
                        ),
                      )
                    : const SizedBox.shrink(),
              ),
            ],
          ),
        ),
        builder: (context, shown, stage) => Stack(
          fit: StackFit.expand,
          children: [
            stage!,
            if (!controls && !app.catchUp.showBar)
              Positioned(
                left: 0,
                right: 0,
                bottom: 0,
                height: whiteboard ? 8 : 48,
                child: MouseRegion(
                  opaque: false,
                  onEnter: (_) => revealFooter(),
                  onHover: (_) => revealFooter(),
                  child: GestureDetector(
                    key: const ValueKey('meeting-footer-reveal'),
                    behavior: HitTestBehavior.translucent,
                    onTap: revealFooter,
                    child: const SizedBox.expand(),
                  ),
                ),
              ),
            if (!whiteboard && !showPanel)
            Positioned(
              top: 0,
              left: 0,
              right: 0,
              child: IgnorePointer(
                ignoring: !shown,
                child: AnimatedSwitcher(
                  duration: duration,
                  switchInCurve: Curves.easeOut,
                  switchOutCurve: Curves.easeIn,
                  transitionBuilder: (child, animation) => SlideTransition(
                    position: Tween(
                      begin: const Offset(0, -1),
                      end: Offset.zero,
                    ).animate(animation),
                    child: child,
                  ),
                  child: !shown || (showPanel && narrow)
                      ? null
                      : RepaintBoundary(
                          child: Focus(
                            canRequestFocus: false,
                            onFocusChange: (value) {
                              headerFocused = value;
                              _scheduleHeader();
                            },
                            child: MouseRegion(
                              onEnter: (_) {
                                headerHovered = true;
                                _scheduleHeader();
                              },
                              onExit: (_) {
                                headerHovered = false;
                                _scheduleHeader();
                              },
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Container(
                                    key: const ValueKey('meeting-header'),
                                    height: 56,
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 20,
                                      vertical: 8,
                                    ),
                                    color: Theme.of(context)
                                        .colorScheme
                                        .surface,
                                    child: Row(
                                      children: [
                                        Tooltip(
                                          message: 'Sao chép mã phòng',
                                          child: Material(
                                            color: Colors.transparent,
                                            child: InkWell(
                                              borderRadius:
                                                  BorderRadius.circular(10),
                                              onTap: () => _copyRoomValue(app.room!['joinCode'] as String, false),
                                              child: Padding(
                                                padding:
                                                    const EdgeInsets.symmetric(
                                                      horizontal: 6,
                                                      vertical: 4,
                                                    ),
                                                child: Row(
                                                  mainAxisSize:
                                                      MainAxisSize.min,
                                                  children: [
                                                    _brandLogo(
                                                      size: 32,
                                                      logo: app.application['logo'] as String? ?? '',
                                                    ),
                                                    const SizedBox(width: 10),
                                                    ConstrainedBox(
                                                      constraints:
                                                          BoxConstraints(
                                                            maxWidth:
                                                                shareInHeader
                                                                ? c.maxWidth *
                                                                      .22
                                                                : math.max(
                                                                    30,
                                                                    c.maxWidth -
                                                                        (narrow
                                                                            ? 188
                                                                            : 380),
                                                                  ),
                                                          ),
                                                      child: Text(
                                                        app.room!['name']
                                                            as String,
                                                        maxLines: 1,
                                                        overflow: TextOverflow
                                                            .ellipsis,
                                                        style: const TextStyle(
                                                          fontSize: 16.5,
                                                          fontWeight:
                                                              FontWeight.w700,
                                                        ),
                                                      ),
                                                    ),
                                                  ],
                                                ),
                                              ),
                                            ),
                                          ),
                                        ),
                                        if (shareInHeader)
                                          Expanded(
                                            child: Padding(
                                              padding:
                                                  const EdgeInsets.symmetric(
                                                    horizontal: 16,
                                                  ),
                                              child: Row(
                                                children: [
                                                  Expanded(
                                                    flex: 2,
                                                    child: _shareStatus(screen),
                                                  ),
                                                  if (recording) ...[
                                                    const SizedBox(width: 8),
                                                    Flexible(
                                                      child: _RecordingStatus(
                                                        app: app,
                                                      ),
                                                    ),
                                                  ],
                                                ],
                                              ),
                                            ),
                                          ),
                                        if (!narrow) ...[
                                          if (!shareInHeader) const Spacer(),
                                          Text(
                                            '${app.participants.length} người',
                                            style: TextStyle(
                                              fontSize: 12,
                                              color: _muted(context),
                                            ),
                                          ),
                                          const SizedBox(width: 14),
                                          Text(
                                            _duration(elapsed),
                                            style: const TextStyle(
                                              fontFamily: 'Source Code Pro',
                                              fontWeight: FontWeight.w600,
                                              fontSize: 13,
                                            ),
                                          ),
                                          const SizedBox(width: 12),
                                          if (app.media.network
                                              case final JsonMap network
                                              when !shareInHeader) ...[
                                            Flexible(
                                              child: Tooltip(
                                                message:
                                                    'RTT ${network['rttMs']?.round() ?? '?'} ms · Mất gói ${network['lossPct']?.toStringAsFixed(1) ?? '?'}% · ${((network['bitrate'] as num? ?? 0) / 1000).round()} kb/s',
                                                child: Text(
                                                  '${network['profile']}',
                                                  overflow:
                                                      TextOverflow.ellipsis,
                                                  style: TextStyle(
                                                    fontSize: 12,
                                                    color: _muted(context),
                                                  ),
                                                ),
                                              ),
                                            ),
                                            const SizedBox(width: 10),
                                          ] else if (!shareInHeader) ...[
                                            Text(
                                              'HD',
                                              style: TextStyle(
                                                fontSize: 12,
                                                color: _muted(context),
                                              ),
                                            ),
                                            const SizedBox(width: 10),
                                          ],
                                          Tooltip(
                                            message: app.recovering
                                                ? 'Đang kết nối lại'
                                                : app.signal.connected
                                                ? 'Đã kết nối'
                                                : 'Chưa kết nối máy chủ',
                                            child: Icon(
                                              Icons.signal_cellular_alt,
                                              size: 20,
                                              color: app.signal.connected
                                                  ? _teal
                                                  : Colors.orange,
                                            ),
                                          ),
                                        ] else
                                          const Spacer(),
                                        _roomInfoMenu(),
                                      ],
                                    ),
                                  ),
                                  if (recording && !shareInHeader)
                                    Padding(
                                      padding: const EdgeInsets.symmetric(
                                        horizontal: 16,
                                        vertical: 6,
                                      ),
                                      child: Align(
                                        alignment: Alignment.centerLeft,
                                        child: _RecordingStatus(app: app),
                                      ),
                                    ),
                                ],
                              ),
                            ),
                          ),
                        ),
                ),
              ),
            ),
            if (!shown) ...[
              if (!whiteboard && !showPanel)
              Positioned(
                top: 0,
                left: 0,
                right: 0,
                height: 48,
                child: MouseRegion(
                  opaque: false,
                  onEnter: (event) {
                    if (event.buttons != 0 ||
                        event.kind == ui.PointerDeviceKind.touch ||
                        headerDwell?.isActive == true) {
                      return;
                    }
                    headerDwell = Timer(
                      const Duration(milliseconds: 280),
                      _showHeader,
                    );
                  },
                  onExit: (_) => headerDwell?.cancel(),
                  child: GestureDetector(
                    key: const ValueKey('meeting-header-reveal'),
                    behavior: HitTestBehavior.translucent,
                    onTap: _showHeader,
                    child: const SizedBox.expand(),
                  ),
                ),
              ),
              if (recording)
                Positioned(
                  top: 8,
                  left: 12,
                  width: math.max(
                    0,
                    math.min(360, MediaQuery.sizeOf(context).width / 2 - 54),
                  ),
                  child: Align(
                    alignment: Alignment.centerLeft,
                    child: _RecordingStatus(app: app),
                  ),
                ),
            ],
            Positioned(
              top: shown ? (recording && !shareInHeader ? 124 : 84) : 40,
              right: MediaQuery.sizeOf(context).width < 600 ? 12 : 24,
              left: 12,
              child: Align(
                alignment: Alignment.topRight,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.end,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    _AssistantBar(app, _jumpQuestion),
                    _MeetingNotifications(key: notifications, app: app),
                  ],
                ),
              ),
            ),
          ],
        ),
      );
    },
  );

  Widget _gameControl() {
    final enabled =
        app.gameSession != 0 ||
        (!app.gamePending && !app.recovering && app.signal.connected);
    final label = inGame ? 'Về cuộc họp' : 'Mini game';
    final icon = inGame ? Icons.arrow_back : Icons.sports_esports_outlined;
    return Tooltip(
      message: label,
      child: IconButton(
        key: const ValueKey('meeting-game'),
        style: IconButton.styleFrom(
          shape: const CircleBorder(),
          minimumSize: const Size(38, 38),
          backgroundColor: app.gameSession != 0
              ? Theme.of(context).colorScheme.primaryContainer
              : _elevated(context),
          foregroundColor: app.gameSession != 0 ? _accent : null,
          side: BorderSide(color: _line(context)),
        ),
        onPressed: enabled ? _toggleGame : null,
        icon: Icon(icon, size: 19),
      ),
    );
  }

  Widget _gallery(List<JsonMap> members, BoxConstraints area) {
    final hidden = app.participants.length - members.length;
    final cells = <Widget>[
      for (final member in members)
        _participantTile(
          member,
          tileKey: ValueKey("seat-${member['participantId']}"),
        ),
      if (hidden > 0)
        FilledButton.tonal(
          style: FilledButton.styleFrom(
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(18),
            ),
            backgroundColor: Theme.of(context).colorScheme.primary
                .withValues(alpha: .16),
            foregroundColor: Theme.of(context).colorScheme.onSurface,
            padding: EdgeInsets.zero,
          ),
          onPressed: () => setState(() {
            showPanel = true;
            panel = 0;
          }),
          child: Text('+$hidden', style: const TextStyle(fontSize: 22)),
        ),
    ];
    if (cells.isEmpty) return const SizedBox.shrink();
    const gap = 10.0;
    var width = 0.0;
    for (int rows = 1; rows <= cells.length; rows++) {
      final cols = (cells.length / rows).ceil();
      width = math.max(
        width,
        math.min(
          (area.maxWidth - gap * (cols - 1)) / cols,
          (area.maxHeight - gap * (rows - 1)) / rows * 16 / 9,
        ),
      );
    }
    return Center(
      child: Wrap(
        alignment: WrapAlignment.center,
        runSpacing: gap,
        spacing: gap,
        children: [
          for (final cell in cells)
            SizedBox(width: width, height: width * 9 / 16, child: cell),
        ],
      ),
    );
  }

  Widget _stage(bool shareInHeader) => app.roomType == 'MEETING' ? _customStage(shareInHeader) : _typedStage(shareInHeader);

  Widget _customStage(bool shareInHeader) {
    final screen = _screen;
    final focused = app.participants
        .where((p) => p['participantId'] == app.focusedParticipant)
        .firstOrNull;
    final primary = screen != null
        ? _sharedScreen(screen, shareInHeader)
        : focused != null
        ? Center(
            child: AspectRatio(
              aspectRatio: 16 / 9,
              child: _participantTile(focused, primary: true),
            ),
          )
        : const Center(child: Text('Đang đồng bộ cuộc họp…'));
    final members = app.stageMembers;
    Widget strip(bool horizontal) => SizedBox(
      key: ValueKey(horizontal ? 'meeting-bottom-strip' : 'meeting-side-strip'),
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
                child: _participantTile(members[i], tileKey: _thumbnailKeys[i]),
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
    return Padding(
      padding: const EdgeInsets.all(16),
      child: LayoutBuilder(
        builder: (context, area) {
          final horizontal =
              app.meetingLayout == 'top' || app.meetingLayout == 'bottom' ||
              (area.maxWidth < _Layout.mobile &&
                  area.maxHeight > area.maxWidth);
          return app.meetingLayout == 'float'
              ? Stack(
                  fit: StackFit.expand,
                  children: [
                    primary,
                    if (members.isNotEmpty)
                      Positioned(
                        right: 12,
                        bottom: 12,
                        width: math.min(180, area.maxWidth * .4),
                        height: math.min(130, area.maxHeight * .32),
                        child: _participantTile(
                          members.first,
                          tileKey: _thumbnailKeys.first,
                        ),
                      ),
                  ],
                )
              : horizontal
              ? Column(
                  children: [
                    if (members.isNotEmpty && app.meetingLayout == 'top') ...[
                      strip(true),
                      const SizedBox(height: 10),
                    ],
                    Expanded(child: primary),
                    if (members.isNotEmpty && app.meetingLayout != 'top') ...[
                      const SizedBox(height: 10),
                      strip(true),
                    ],
                  ],
                )
              : Row(
                  children: [
                    if (app.meetingLayout == 'left' && members.isNotEmpty) ...[
                      strip(false),
                      const SizedBox(width: 10),
                    ],
                    Expanded(child: primary),
                    if (app.meetingLayout == 'right' && members.isNotEmpty) ...[
                      const SizedBox(width: 10),
                      strip(false),
                    ],
                  ],
                );
        },
      ),
    );
  }

  Widget _typedStage(bool shareInHeader) {
    final screen = _screen;
    final focused = app.participants
        .where((p) => p['participantId'] == app.focusedParticipant)
        .firstOrNull;
    final primary = screen != null
        ? _sharedScreen(screen, shareInHeader)
        : focused != null
        ? Center(
            child: AspectRatio(
              aspectRatio: 16 / 9,
              child: _participantTile(focused, primary: true),
            ),
          )
        : const Center(child: Text('Đang đồng bộ cuộc họp…'));
    final members = app.stageMembers;
    Widget strip(bool horizontal, double availableWidth) => SizedBox(
      key: ValueKey(
        horizontal ? 'meeting-horizontal-strip' : 'meeting-side-strip',
      ),
      width: horizontal ? null : math.min(176, availableWidth * .24),
      height: horizontal ? 116 : null,
      child: LayoutBuilder(
        builder: (context, box) {
          final preview = app.roomType == 'PERSONAL' && screen != null;
          final n = members.length + (preview ? 1 : 0);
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
            if (preview)
              SizedBox(
                width: 160 * scale,
                height: 100 * scale,
                child: mediaView(
                  screen,
                  key: const ValueKey('screen-thumbnail'),
                ),
              ),
            for (var i = 0; i < members.length; i++) ...[
              if (i > 0 || preview)
                SizedBox(width: horizontal ? 8 : 0, height: horizontal ? 0 : 8),
              SizedBox(
                key: ValueKey('thumbnail-${members[i]['participantId']}'),
                width: 160 * scale,
                height: 100 * scale,
                child: _participantTile(members[i], tileKey: _thumbnailKeys[i]),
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
    return Padding(
      padding: const EdgeInsets.all(12),
      child: LayoutBuilder(
        builder: (context, area) {
          if (app.gallery) return _gallery(members, area);
          final personal = app.roomType == 'PERSONAL';
          final horizontal = personal || app.sideCount == 5;
          return app.roomType == 'MEETING'
              ? Stack(
                  fit: StackFit.expand,
                  children: [
                    primary,
                    if (members.isNotEmpty)
                      Positioned(
                        right: 12,
                        bottom: 12,
                        width: math.min(180, area.maxWidth * .4),
                        height: math.min(130, area.maxHeight * .32),
                        child: _participantTile(
                          members.first,
                          tileKey: _thumbnailKeys.first,
                        ),
                      ),
                  ],
                )
              : horizontal
              ? Column(
                  children: [
                    if (!personal && members.isNotEmpty)
                      strip(true, area.maxWidth),
                    Expanded(child: primary),
                    if (personal && members.isNotEmpty)
                      strip(true, area.maxWidth),
                  ],
                )
              : Row(
                  children: [
                    Expanded(child: primary),
                    if (members.isNotEmpty) strip(false, area.maxWidth),
                  ],
                );
        },
      ),
    );
  }

  String _presenter(MediaFeed screen) => screen.local
      ? 'Bạn'
      : app.participants
                .where((p) => p['participantId'] == screen.participantId)
                .firstOrNull?['displayName'] ??
            'Thành viên';
  Widget _shareStatus(MediaFeed screen) {
    final name = _presenter(screen);
    return Row(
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
          Flexible(
            child: TextButton(
              onPressed: app.busy
                  ? null
                  : () => app.perform(() => app.media.stop('SCREEN')),
              child: const FittedBox(
                fit: BoxFit.scaleDown,
                child: Text('Dừng chia sẻ'),
              ),
            ),
          ),
      ],
    );
  }

  Widget _sharedScreen(MediaFeed screen, bool shareInHeader) {
    final video = Stack(
      fit: StackFit.expand,
      children: [
        mediaView(screen, key: const ValueKey('main-screen-video')),
        IgnorePointer(
          child: ValueListenableBuilder<List<JsonMap>>(
            valueListenable: app.screenInk,
            builder: (_, ink, _) => ink.isEmpty
                ? const SizedBox.shrink()
                : CustomPaint(
                    key: const ValueKey('share-annotation-layer'),
                    painter: _ScreenInkPainter(ink),
                  ),
          ),
        ),
        Positioned(
          top: 8,
          right: 8,
          child: IconButton.filled(
            tooltip: 'Quét nội dung',
            icon: const Icon(Icons.document_scanner_outlined),
            onPressed: () {
              if (!openScreenScan(screen, app.darkMode)) {
                app.perform(() async => throw const MeetingException(
                  'SCREEN_NOT_READY',
                  'Chưa có hình ảnh chia sẻ. Vui lòng thử lại.',
                ));
              }
            },
          ),
        ),
      ],
    );
    final ratio = screen.aspectRatio;
    return Column(
      children: [
        if (!shareInHeader) _shareStatus(screen),
        Expanded(
          child: Center(
            child: ratio == null
                ? AspectRatio(aspectRatio: 16 / 9, child: video)
                : ValueListenableBuilder<double>(
                    valueListenable: ratio,
                    child: video,
                    builder: (_, value, child) => AspectRatio(
                      key: const ValueKey('share-native-frame'),
                      aspectRatio: value.isFinite && value > 0 ? value : 16 / 9,
                      child: child,
                    ),
                  ),
          ),
        ),
      ],
    );
  }

  Widget _participantTile(
    JsonMap person, {
    bool primary = false,
    Key? tileKey,
  }) {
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
    return Container(
      key: tileKey,
      decoration: BoxDecoration(
        gradient: const RadialGradient(
          colors: [Color(0xff144a3a), Color(0xff0b2c22)],
          radius: 0.9,
        ),
        borderRadius: BorderRadius.circular(primary ? 16 : 12),
        border: Border.all(
          color: hand ? _lime : const Color(0x28ffffff),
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
                    label: name,
                    key: primary ? const ValueKey('main-camera-video') : null,
                  )
                : LayoutBuilder(
                    builder: (context, c) => Padding(
                      padding: EdgeInsets.only(bottom: primary ? 12 : 18),
                      child: Center(
                        child: FittedBox(
                          fit: BoxFit.scaleDown,
                          child: Container(
                            padding: const EdgeInsets.all(4),
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              border: Border.all(
                                color: Colors.white.withValues(alpha: .16),
                                width: 1.5,
                              ),
                            ),
                            child: _portrait(
                              app,
                              app.personId(person),
                              name,
                              c.maxHeight < 180 ? 22 : 44,
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
          ),
          Positioned(
            left: 0,
            bottom: 0,
            right: 0,
            child: Container(
              padding: EdgeInsets.symmetric(
                horizontal: primary ? 14 : 8,
                vertical: primary ? 9 : 5,
              ),
              decoration: const BoxDecoration(
                color: Color(0xa8071712),
              ),
              child: LayoutBuilder(
                builder: (_, bounds) => bounds.maxWidth < 90
                    ? Align(
                        alignment: Alignment.centerLeft,
                        child: Icon(
                          muted
                              ? Icons.mic_off_outlined
                              : Icons.mic_none_outlined,
                          size: 12,
                          color: muted ? const Color(0xffe9b8aa) : _lime,
                        ),
                      )
                    : Row(
                        children: [
                          Icon(
                            muted
                                ? Icons.mic_off_outlined
                                : Icons.mic_none_outlined,
                            size: primary ? 15 : 12,
                            color: muted ? const Color(0xffe9b8aa) : _lime,
                          ),
                          const SizedBox(width: 6),
                          Expanded(
                            child: Text(
                              '$name${local ? ' (Bạn)' : ''}',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                color: Colors.white,
                                fontSize: primary ? 12.5 : 11,
                                fontWeight: FontWeight.w500,
                              ),
                            ),
                          ),
                          if (person['role'] == 'HOST') ...[
                            const SizedBox(width: 8),
                            Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 8,
                                vertical: 2,
                              ),
                              decoration: BoxDecoration(
                                color: const Color(0x3334d399),
                                borderRadius: BorderRadius.circular(999),
                                border: Border.all(
                                  color: const Color(0x6634d399),
                                ),
                              ),
                              child: const Text(
                                'HOST',
                                style: TextStyle(
                                  color: Color(0xffa7f3d0),
                                  fontSize: 10,
                                  fontWeight: FontWeight.w700,
                                  letterSpacing: 0.4,
                                ),
                              ),
                            ),
                          ],
                        ],
                      ),
              ),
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
    bool tool = false,
  }) => Tooltip(
    message: label,
    child: IconButton(
      style: IconButton.styleFrom(
        shape: danger ? const StadiumBorder() : const CircleBorder(),
        minimumSize: danger
            ? const Size(52, 40)
            : tool
            ? const Size(38, 38)
            : const Size(40, 40),
        backgroundColor: danger
            ? const Color(0xffc93546)
            : selected
            ? Theme.of(context).colorScheme.primaryContainer
            : tool
            ? _elevated(context)
            : Colors.transparent,
        foregroundColor: danger ? Colors.white : null,
        side: tool ? BorderSide(color: _line(context)) : null,
      ),
      onPressed: action,
      icon: Icon(icon, size: tool ? 19 : 20),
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
            width: 32,
            height: 40,
            child: IconButton(
              padding: EdgeInsets.zero,
              tooltip: mic ? 'Chọn micro và loa' : 'Chọn camera',
              onPressed: () =>
                  _devices(mic ? _DeviceGroup.audio : _DeviceGroup.camera),
              icon: Icon(
                Icons.keyboard_arrow_up,
                size: 18,
                color: on ? _muted(context) : const Color(0xffc93546),
              ),
            ),
          ),
          SizedBox(
            width: 40,
            height: 40,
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
                  : () => app.perform(() async {
                      if (mic && !on && app.catchUp.listening) {
                        final room = app.signal.roomId;
                        if (!await _confirmAudio(context, 'Về trực tiếp và bật micro?') ||
                            app.signal.roomId != room || app.recovering) {
                          return;
                        }
                        app.catchUp.live();
                      }
                      await app.media.toggle(kind);
                    }),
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
    final compact = width < 480;

    final main = Wrap(
      alignment: WrapAlignment.center,
      spacing: 8,
      runSpacing: 6,
      crossAxisAlignment: WrapCrossAlignment.center,
      children: [
        _mediaButton('AUDIO', app.media.publishing.contains('AUDIO'), disabled),
        _mediaButton('VIDEO', app.media.publishing.contains('VIDEO'), disabled),
        if (!compact) ...[
          _button(
            'Chia sẻ màn hình',
            Icons.present_to_all_outlined,
            disabled
                ? null
                : () => app.perform(() => app.media.toggle('SCREEN')),
            selected: app.media.publishing.contains('SCREEN'),
          ),
          PopupMenuButton<String>(
            tooltip: 'Thả cảm xúc',
            enabled: !disabled,
            icon: const Icon(Icons.sentiment_satisfied_alt, size: 21),
            onSelected: (v) => app.perform(() => app.sendReaction(v)),
            itemBuilder: (_) => [
              for (final r in reactions)
                PopupMenuItem(
                  value: r.$1,
                  height: 40,
                  child: Center(
                    child: Text(r.$2, style: const TextStyle(fontSize: 22)),
                  ),
                ),
            ],
          ),
          _button(
            app.raisedHands.contains(app.self) ? 'Hạ tay' : 'Giơ tay',
            Icons.front_hand_outlined,
            disabled ? null : () => app.perform(app.setHand),
            selected: app.raisedHands.contains(app.self),
          ),
        ],
        _button(
          'Cài đặt',
          Icons.more_vert,
          () => _devices(_DeviceGroup.all, compact),
        ),
        _button(
          'Rời phòng',
          Icons.call_end,
          disabled ? null : _leave,
          danger: true,
        ),
      ],
    );
    final panels = Wrap(
      alignment: compact ? WrapAlignment.center : WrapAlignment.end,
      spacing: 8,
      runSpacing: 6,
      crossAxisAlignment: WrapCrossAlignment.center,
      children: [
        Badge.count(
          count: app.unreadChat + (app.host ? app.recordingIds('requested').length : 0),
          isLabelVisible: app.unreadChat > 0 || (app.host && app.recordingIds('requested').isNotEmpty),
          child: _button(
            'Trong cuộc họp',
            Icons.chat_bubble_outline,
            () => _open(app.unreadChat > 0 ? 0 : 1),
            selected: showPanel,
            tool: true,
          ),
        ),
        _button(
          'Bảng trắng',
          Icons.draw_outlined,
          () => setState(() {
            whiteboard = !whiteboard;
            watchingGame = 0;
            if (width < 900) showPanel = false;
          }),
          selected: whiteboard,
          tool: true,
        ),
        if (app.host || app.gameSession != 0) _gameControl(),
        _button(
          'Hiệu ứng camera',
          Icons.auto_awesome_outlined,
          disabled ? null : () => showDialog<void>(
            context: context,
            builder: (dialog) => Dialog(
              insetPadding: const EdgeInsets.all(12),
              child: SizedBox(
                width: 680,
                height: 690,
                child: Column(
                  children: [
                    Align(
                      alignment: Alignment.topRight,
                      child: CloseButton(onPressed: () => Navigator.pop(dialog)),
                    ),
                    Expanded(child: effectStudio(app.user!['id'].toString(), app.signal, meeting: true)),
                  ],
                ),
              ),
            ),
          ),
          tool: true,
        ),
        _button(
          'Trợ lý thông minh',
          Icons.smart_toy_outlined,
          () => _showAssistant(context, app),
          tool: true,
        ),
      ],
    );
    final controlGroup = Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
      decoration: BoxDecoration(
        color: _elevated(context),
        borderRadius: BorderRadius.circular(999),
        border: Border.all(color: _line(context)),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: app.darkMode ? 0.28 : 0.08),
            blurRadius: 16,
            offset: const Offset(0, 4),
          ),
        ],
      ),
      child: main,
    );
    final now = DateTime.now();
    final clock =
        '${now.hour.toString().padLeft(2, '0')}:${now.minute.toString().padLeft(2, '0')}';
    return GestureDetector(
      key: const ValueKey('meeting-toolbar-bar'),
      behavior: HitTestBehavior.opaque,
      onTap: _togglePinControls,
      child: Container(
        padding: EdgeInsets.symmetric(
          horizontal: width < 600 ? 4 : 20,
          vertical: 10,
        ),
        color: Theme.of(context).colorScheme.surface,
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
                        if (pinned) ...[
                          const SizedBox(width: 8),
                          const Tooltip(
                            message:
                                'Đang ghim thanh điều khiển · Nhấp chuột trái để bỏ ghim',
                            child: Icon(
                              Icons.push_pin,
                              size: 14,
                              color: _teal,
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
                    children: [
                      if (width >= 480)
                        Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(clock),
                            if (pinned) ...[
                              const SizedBox(width: 6),
                              const Icon(
                                Icons.push_pin,
                                size: 14,
                                color: _teal,
                              ),
                            ],
                          ],
                        ),
                      Expanded(
                        child: Align(
                          alignment: compact
                              ? Alignment.center
                              : Alignment.centerRight,
                          child: panels,
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 8),
                  controlGroup,
                ],
              ),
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
    final successor = await _glass<String>(
      context: context,
      builder: (context) => SimpleDialog(
        title: Text('Rời cuộc họp'),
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
                  if (questionId != null) _builtChatIds.add(message['id'] as int);
                  return Padding(
                    key: message['id'] == questionId ? questionTarget : ValueKey(message['id']),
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
                maxLength: app.application['CHAT'] as int? ?? 2000,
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
        if (app.room?['joinCode'] is String)
          _RoomPinView(app, app.room!['joinCode'] as String),
        _RecordingPermissions(app: app),
        ListTile(leading: const Icon(Icons.person_add_alt), title: const Text('Mời qua email'),
          onTap: () => _inviteDialog(context, app)),
        for (final waiting
            in (app.admissionState?['waiting'] as List? ?? []).cast<JsonMap>())
          ListTile(
            leading: _portrait(app, waiting['userId'], waiting['name'], 18),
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
          leading: app.raisedHands.contains(person['participantId'])
              ? const Icon(Icons.front_hand, size: 20)
              : _portrait(app, app.personId(person), person['displayName'], 18),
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
                    } else if (action == 'STICKERS') {
                      await app.roomCommand('SET_STICKERS', {
                        'targetParticipantId': person['participantId'],
                        'allowed': person['stickersAllowed'] != true,
                      });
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
                  itemBuilder: (_) => [
                    PopupMenuItem(
                      value: 'STICKERS',
                      child: Text(person['stickersAllowed'] == true
                          ? 'Thu quyền sticker' : 'Cho phép sticker'),
                    ),
                    const PopupMenuItem(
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

class _ReactionLayer extends StatelessWidget {
  final List<MeetingReaction> reactions;
  const _ReactionLayer({required this.reactions});

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, constraints) {
      final w = constraints.maxWidth;
      final h = constraints.maxHeight;
      if (w <= 0 || h <= 0) return const SizedBox.shrink();
      final rise = math.min(h * 0.6, 340.0);
      return Stack(
        clipBehavior: Clip.none,
        children: [
          for (final item in reactions)
            _FloatingReaction(
              key: ValueKey('reaction-${item.id}'),
              reaction: item,
              left: (w * item.x).clamp(24.0, math.max(24.0, w - 96.0)),
              rise: rise,
            ),
        ],
      );
    },
  );
}

class _FloatingReaction extends StatefulWidget {
  final MeetingReaction reaction;
  final double left;
  final double rise;
  const _FloatingReaction({
    super.key,
    required this.reaction,
    required this.left,
    required this.rise,
  });

  @override
  State<_FloatingReaction> createState() => _FloatingReactionState();
}

class _FloatingReactionState extends State<_FloatingReaction>
    with SingleTickerProviderStateMixin {
  late final AnimationController _controller = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 2600),
  )..forward();

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: _controller,
    builder: (context, child) {
      final t = _controller.value;
      return Positioned(
        left: widget.left,
        bottom: 90 + widget.rise * t,
        child: Opacity(opacity: (1 - t).clamp(0.0, 1.0), child: child),
      );
    },
    child: Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(
          widget.reaction.emoji,
          style: const TextStyle(fontSize: 34, height: 1.1),
        ),
        const SizedBox(height: 2),
        Container(
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
          decoration: BoxDecoration(
            color: const Color(0x99081a14),
            borderRadius: BorderRadius.circular(999),
          ),
          child: Text(
            widget.reaction.name,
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
  );
}
