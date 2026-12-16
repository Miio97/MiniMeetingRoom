part of 'meeting_app.dart';

class _Workspace extends StatefulWidget {
  final AppController app;
  const _Workspace({required this.app});
  @override
  State<_Workspace> createState() => _WorkspaceState();
}

class _WorkspaceState extends State<_Workspace> {
  int page = 0, settingsTab = 0;
  String? codeError, pinError;
  final code = TextEditingController(),
      pin = TextEditingController(),
      search = TextEditingController();
  AppController get app => widget.app;
  @override
  void dispose() {
    codeFocus.dispose();
    pinFocus.dispose();
    code.dispose();
    pin.dispose();
    search.dispose();
    super.dispose();
  }

  final codeFocus = FocusNode(), pinFocus = FocusNode();
  bool get online => app.signal.connected && !app.recovering;
  void navigate(int destination, {int? tab}) {
    app.clearError();
    app.clearInfo();
    setState(() {
      page = destination;
      if (tab != null) settingsTab = tab;
      codeError = pinError = null;
      pin.clear();
    });
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, c) {
      final mobile = c.maxWidth < _Layout.mobile;
      const destinations = [0, 3, 1, 2];
      final content = switch (page) {
        1 => _history(),
        2 => _settings(),
        3 => effectStudio(app.user!['id'].toString(), app.signal.effectCatalog),
        _ => _lobby(),
      };
      return Column(
        children: [
          _topbar(mobile: mobile),
          Expanded(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (!mobile) _sidebar(),
                Expanded(
                  child: Column(children: [Expanded(child: content)]),
                ),
              ],
            ),
          ),
          if (mobile)
            NavigationBar(
              selectedIndex: destinations.indexOf(page),
              height: 64,
              onDestinationSelected: (i) => navigate(destinations[i]),
              destinations: const [
                NavigationDestination(
                  icon: Icon(Icons.home_outlined),
                  selectedIcon: Icon(Icons.home),
                  label: 'Sảnh chính',
                ),
                NavigationDestination(
                  icon: Icon(Icons.explore_outlined),
                  label: 'Khám phá',
                ),
                NavigationDestination(
                  icon: Icon(Icons.history),
                  label: 'Lịch sử',
                ),
                NavigationDestination(
                  icon: Icon(Icons.settings_outlined),
                  label: 'Cài đặt',
                ),
              ],
            ),
        ],
      );
    },
  );

  Widget _accountMenu() => PopupMenuButton<String>(
    key: const ValueKey('mobile-account'),
    tooltip: 'Tài khoản',
    enabled: !app.busy,
    position: PopupMenuPosition.over,
    onSelected: (value) {
      if (value == 'logout') {
        app.perform(app.logout);
      } else {
        navigate(2, tab: value == 'account' ? 1 : 0);
      }
    },
    itemBuilder: (_) => [
      PopupMenuItem<String>(
        enabled: false,
        child: SizedBox(
          width: 200,
          child: Text(
            app.user?['displayName'] as String? ?? 'Tài khoản',
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
          ),
        ),
      ),
      const PopupMenuDivider(),
      const PopupMenuItem(
        value: 'account',
        child: ListTile(
          contentPadding: EdgeInsets.zero,
          leading: Icon(Icons.person_outline),
          title: Text('Tài khoản'),
        ),
      ),
      const PopupMenuItem(
        value: 'settings',
        child: ListTile(
          contentPadding: EdgeInsets.zero,
          leading: Icon(Icons.settings_outlined),
          title: Text('Cài đặt'),
        ),
      ),
      const PopupMenuDivider(),
      const PopupMenuItem(
        value: 'logout',
        child: ListTile(
          contentPadding: EdgeInsets.zero,
          leading: Icon(Icons.logout_rounded),
          title: Text('Đăng xuất'),
        ),
      ),
    ],
    icon: _avatar(),
  );

  Widget _avatar() =>
      _portrait(app, app.user?['id'], app.user?['displayName'] ?? '', 18);

  Widget _topbar({required bool mobile}) => Container(
    height: 64,
    padding: EdgeInsets.symmetric(horizontal: mobile ? 12 : 20),
    decoration: BoxDecoration(
      color: Theme.of(context).colorScheme.surface,
      border: Border(bottom: BorderSide(color: _line(context))),
    ),
    child: Row(
      children: [
        const Expanded(
          child: Align(alignment: Alignment.centerLeft, child: _Brand()),
        ),
        if (!mobile) ...[
          Text(
            ['Sảnh chính', 'Lịch sử', 'Cài đặt', 'Khám phá'][page],
            style: const TextStyle(fontWeight: FontWeight.w700),
          ),
          const SizedBox(width: 24),
        ],
        _bell(context, app),
        IconButton(
          tooltip: app.darkMode ? 'Giao diện sáng' : 'Giao diện tối',
          onPressed: app.toggleTheme,
          icon: Icon(
            app.darkMode ? Icons.light_mode_outlined : Icons.dark_mode_outlined,
            size: 20,
          ),
        ),
        if (mobile)
          _accountMenu()
        else ...[
          const SizedBox(width: 8),
          VerticalDivider(
            width: 16,
            indent: 18,
            endIndent: 18,
            color: _line(context),
          ),
          const SizedBox(width: 8),
          IconButton(
            key: const ValueKey('sidebar-account'),
            tooltip: 'Tài khoản',
            onPressed: () => navigate(2, tab: 1),
            style: IconButton.styleFrom(
              minimumSize: const Size(48, 48),
              side: page == 2 && settingsTab == 1
                  ? BorderSide(
                      color: Theme.of(context).colorScheme.primary,
                      width: 2,
                    )
                  : null,
            ),
            icon: _avatar(),
          ),
          const SizedBox(width: 4),
          IconButton(
            key: const ValueKey('sidebar-logout'),
            tooltip: 'Đăng xuất',
            onPressed: app.busy ? null : () => app.perform(app.logout),
            style: IconButton.styleFrom(
              minimumSize: const Size(48, 48),
              foregroundColor: Theme.of(context).colorScheme.onSurfaceVariant,
            ),
            icon: const Icon(Icons.logout_rounded, size: 21),
          ),
        ],
      ],
    ),
  );

  static const _sidebarMint = Color(0xffd4e2da);

  Widget _sidebarDestination(int index, IconData icon, String label) {
    final selected = page == index && (index != 2 || settingsTab == 0);
    final selectedFill = app.darkMode ? _ink : _lime;
    final selectedIcon = app.darkMode ? _lime : _ink;
    final idleIcon = app.darkMode ? const Color(0xff35564a) : _sidebarMint;
    return Semantics(
      selected: selected,
      child: IconButton(
        key: ValueKey(index),
        tooltip: label,
        onPressed: () => navigate(index, tab: index == 2 ? 0 : null),
        style: IconButton.styleFrom(
          minimumSize: const Size(48, 48),
          backgroundColor: selected ? selectedFill : Colors.transparent,
          foregroundColor: selected ? selectedIcon : idleIcon,
          shape: const CircleBorder(),
        ),
        icon: Icon(icon, size: 21),
      ),
    );
  }

  Widget _sidebar() => SizedBox(
    width: 96,
    child: Padding(
      padding: const EdgeInsets.fromLTRB(12, 16, 12, 16),
      child: PhysicalModel(
        key: const ValueKey('workspace-pill-sidebar'),
        borderRadius: BorderRadius.circular(36),
        color: app.darkMode ? _sidebarMint : _ink,
        shadowColor: _ink.withValues(alpha: .08),
        elevation: 1,
        clipBehavior: Clip.antiAlias,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 16),
          child: Column(
            children: [
              Expanded(
                child: SingleChildScrollView(
                  child: Column(
                    children: [
                      _sidebarDestination(
                        0,
                        Icons.grid_view_rounded,
                        'Sảnh chính',
                      ),
                      const SizedBox(height: 8),
                      _sidebarDestination(3, Icons.explore_outlined, 'Khám phá'),
                      const SizedBox(height: 8),
                      _sidebarDestination(1, Icons.history_rounded, 'Lịch sử'),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 8),
              _sidebarDestination(2, Icons.settings_outlined, 'Cài đặt'),
            ],
          ),
        ),
      ),
    ),
  );

  Widget _page({
    required String title,
    required String subtitle,
    required List<Widget> children,
    String? eyebrow,
    Widget? trailing,
  }) => SingleChildScrollView(
    key: ValueKey((page, settingsTab)),
    padding: MediaQuery.sizeOf(context).width < _Layout.mobile
        ? const EdgeInsets.all(_Layout.gutter)
        : const EdgeInsets.fromLTRB(12, 20, 24, 24),
    child: Align(
      alignment: Alignment.topCenter,
      child: ConstrainedBox(
        constraints: BoxConstraints(maxWidth: page == 0 ? 1800 : 1280),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      if (eyebrow != null) ...[
                        Text(
                          eyebrow,
                          style: TextStyle(
                            color: _muted(context),
                            fontSize: 12.5,
                          ),
                        ),
                        const SizedBox(height: 8),
                      ],
                      Text(
                        title,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(
                          fontSize: 28,
                          letterSpacing: -1,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      if (subtitle.isNotEmpty) ...[
                        const SizedBox(height: 8),
                        Text(
                          subtitle,
                          style: TextStyle(color: _muted(context)),
                        ),
                      ],
                    ],
                  ),
                ),
                if (trailing != null &&
                    MediaQuery.sizeOf(context).width >= 1000) ...[
                  const SizedBox(width: 12),
                  trailing,
                ],
              ],
            ),
            if (trailing != null &&
                MediaQuery.sizeOf(context).width < 1000) ...[
              const SizedBox(height: 16),
              Align(alignment: Alignment.centerLeft, child: trailing),
            ],
            const SizedBox(height: 18),
            ...children,
          ],
        ),
      ),
    ),
  );
  Widget _lobby() {
    final name = (app.user?['displayName'] as String? ?? 'bạn')
        .trim()
        .split(RegExp(r'\s+'))
        .last;
    final today = _vietnamDay(DateTime.now());
    final rooms = app.catalog.where((r) => !_closed(r)).toList();
    final previous = app.catalog.where((r) => _closed(r) && _owned(r)).toList();
    return _page(
      title: 'Xin chào, $name',
      subtitle:
          '${_weekdayName(today)}, ${today.day} tháng ${today.month} năm ${today.year}',
      trailing: _Status(connected: online, recovering: app.recovering),
      children: [
        _WeekSchedule(
          app: app,
          online: online,
          layout: (calendar, book) => LayoutBuilder(
            builder: (context, bounds) {
              final hero = _lobbyActions(book, rooms.length);
              if (bounds.maxWidth < 956) {
                return Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [hero, const SizedBox(height: 16), calendar],
                );
              }
              return Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Expanded(child: hero),
                  const SizedBox(width: 16),
                  ConstrainedBox(
                    constraints: BoxConstraints.tightFor(
                      width: (bounds.maxWidth - 32) / 3,
                    ).copyWith(minHeight: 414),
                    child: calendar,
                  ),
                ],
              );
            },
          ),
        ),
        const SizedBox(height: 16),
        _openRooms(rooms),
        if (previous.isNotEmpty) ...[
          const SizedBox(height: 24),
          const Text(
            'Phòng đã kết thúc của bạn',
            style: TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
          ),
          for (final room in previous)
            Padding(
              padding: const EdgeInsets.only(top: 12),
              child: _closedRoomRow(room),
            ),
        ],
      ],
    );
  }

  Widget _lobbyActions(VoidCallback? book, int count) => LayoutBuilder(
    builder: (context, b) {
      final narrow = b.maxWidth < 580;
      final pad = narrow ? 16.0 : 22.0;
      final enabled = online && !app.busy;
      final primary = FilledButton.styleFrom(
        backgroundColor: _lime,
        foregroundColor: _ink,
        shape: const StadiumBorder(),
        padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 16),
      );
      final copy = Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
            decoration: BoxDecoration(
              color: Colors.white10,
              borderRadius: BorderRadius.circular(32),
              border: Border.all(color: Colors.white24),
            ),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Icon(Icons.circle, size: 8, color: _lime),
                const SizedBox(width: 8),
                Flexible(
                  child: Text(
                    !online
                        ? 'Ngoại tuyến'
                        : app.catalogFailed
                        ? 'Chưa tải được phòng'
                        : app.catalogLoading
                        ? 'Đang tải…'
                        : '$count phòng đang mở',
                    style: const TextStyle(
                      color: Colors.white,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 16),
          const FittedBox(
            fit: BoxFit.scaleDown,
            alignment: Alignment.centerLeft,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'Mọi người,',
                  style: TextStyle(
                    fontSize: 46,
                    fontWeight: FontWeight.w800,
                    color: Colors.white,
                  ),
                ),
                Text(
                  'một không gian.',
                  style: TextStyle(
                    fontSize: 51,
                    fontFamily: 'Lora',
                    height: 1.14,
                    fontStyle: FontStyle.italic,
                    color: _lime,
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 22),
          Wrap(
            spacing: 10,
            runSpacing: 8,
            children: [
              FilledButton.icon(
                onPressed: enabled ? _createRoom : null,
                style: primary,
                icon: const Icon(Icons.add),
                label: const Text('Tạo phòng mới'),
              ),
              OutlinedButton.icon(
                onPressed: book,
                style: OutlinedButton.styleFrom(
                  shape: const StadiumBorder(),
                  foregroundColor: Colors.white,
                  disabledForegroundColor: Colors.white54,
                  side: const BorderSide(color: Colors.white70),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 16,
                    vertical: 16,
                  ),
                ),
                icon: const Icon(Icons.calendar_today_outlined, size: 17),
                label: const Text('Đặt lịch'),
              ),
            ],
          ),
        ],
      );
      Widget field(bool secret) => TextField(
        controller: secret ? pin : code,
        focusNode: secret ? pinFocus : codeFocus,
        obscureText: secret,
        keyboardType: secret ? TextInputType.number : TextInputType.text,
        textCapitalization: secret
            ? TextCapitalization.none
            : TextCapitalization.characters,
        style: const TextStyle(color: Colors.white),
        cursorColor: _lime,
        onChanged: (_) {
          if (secret ? pinError != null : codeError != null) {
            setState(() {
              if (secret) {
                pinError = null;
              } else {
                codeError = null;
              }
            });
          }
        },
        decoration: InputDecoration(
          hintText: secret
              ? narrow
                    ? 'PIN'
                    : 'PIN (nếu có)'
              : narrow
              ? 'Mã phòng'
              : 'Mã phòng hoặc liên kết',
          hintStyle: const TextStyle(color: Colors.white),
          prefixIcon: narrow
              ? null
              : Icon(
                  secret ? Icons.lock_outline : Icons.link_rounded,
                  color: Colors.white,
                  size: 20,
                ),
          fillColor: Colors.transparent,
          filled: true,
          enabledBorder: InputBorder.none,
          focusedBorder: const UnderlineInputBorder(
            borderSide: BorderSide(color: _lime),
          ),
        ),
        onSubmitted: (_) => _prepare(),
      );
      final fields = Container(
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(36),
          border: Border.all(color: Colors.white38),
          color: Colors.white.withValues(alpha: .045),
        ),
        child: Row(
          children: [
            Expanded(flex: 2, child: field(false)),
            const SizedBox(
              height: 22,
              child: VerticalDivider(color: Colors.white38),
            ),
            Expanded(child: field(true)),
          ],
        ),
      );
      final join = FilledButton.icon(
        style: primary.copyWith(
          minimumSize: WidgetStatePropertyAll(
            Size(b.maxWidth >= 720 ? 164 : 124, 48),
          ),
          backgroundColor: const WidgetStatePropertyAll(Color(0xffdafa88)),
          textStyle: const WidgetStatePropertyAll(
            TextStyle(
              fontFamily: 'Noto Sans',
              fontSize: 16,
              fontWeight: FontWeight.w800,
            ),
          ),
        ),
        onPressed: enabled ? _prepare : null,
        icon: const Icon(Icons.arrow_forward),
        iconAlignment: IconAlignment.end,
        label: const Text('Tham gia'),
      );
      return Container(
        padding: EdgeInsets.all(pad),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(24),
          gradient: const RadialGradient(
            center: Alignment(1, -1),
            radius: 1.55,
            colors: [Color(0xff62c874), Color(0xff196345), Color(0xff092e26)],
            stops: [0, .36, 1],
          ),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (narrow)
              copy
            else
              Row(
                children: [
                  Expanded(flex: 55, child: copy),
                  const Expanded(
                    flex: 45,
                    child: SizedBox(height: 264, child: _MeetingOrbit()),
                  ),
                ],
              ),
            const SizedBox(height: 24),
            Container(
              padding: const EdgeInsets.all(13),
              decoration: BoxDecoration(
                gradient: const LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [
                    Color(0x40ffffff),
                    Color(0x1affffff),
                    Color(0x38ffffff),
                  ],
                ),
                borderRadius: BorderRadius.circular(22),
                border: Border.all(color: Colors.white38),
              ),
              child: narrow
                  ? Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        fields,
                        const SizedBox(height: 6),
                        const Text(
                          'Để trống PIN nếu phòng không yêu cầu.',
                          textAlign: TextAlign.center,
                          style: TextStyle(color: Colors.white, fontSize: 12),
                        ),
                        const SizedBox(height: 10),
                        join,
                      ],
                    )
                  : Row(
                      children: [
                        Expanded(child: fields),
                        const SizedBox(width: 12),
                        join,
                      ],
                    ),
            ),
            for (final error in [codeError, pinError])
              if (error != null)
                Text(error, style: const TextStyle(color: Color(0xffffd1c7))),
          ],
        ),
      );
    },
  );

  Widget _openRooms(List<JsonMap> openRooms) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            const Expanded(
              child: Text(
                'Phòng đang mở',
                style: TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
              ),
            ),
            if (online && !app.catalogFailed)
              IconButton.outlined(
                tooltip: 'Làm mới danh sách phòng',
                onPressed: app.busy || app.catalogLoading
                    ? null
                    : () => app.perform(app.watchCatalog),
                icon: const Icon(Icons.refresh),
              ),
          ],
        ),
        const SizedBox(height: 16),
        if (app.recovering ||
            (!online && app.busy) ||
            (online &&
                (app.catalogLoading ||
                    (!app.catalogLoaded &&
                        !app.catalogFailed &&
                        openRooms.isEmpty))))
          Center(
            child: Text(
              app.recovering
                  ? 'Đang kết nối lại…'
                  : online
                  ? 'Đang tải danh sách phòng…'
                  : 'Đang kết nối…',
            ),
          )
        else if (!online || app.catalogFailed)
          OutlinedButton.icon(
            onPressed: app.busy
                ? null
                : () => app.perform(online ? app.watchCatalog : app.connect),
            icon: const Icon(Icons.refresh),
            label: Text(
              online ? 'Không tải được phòng. Thử lại' : 'Kết nối lại',
            ),
          )
        else if (openRooms.isEmpty)
          _empty(
            Icons.meeting_room_outlined,
            'Chưa có phòng nào',
            'Tạo phòng mới hoặc nhập mã phòng để tham gia.',
          )
        else
          LayoutBuilder(
            builder: (context, b) {
              final columns = b.maxWidth >= 956
                  ? 3
                  : b.maxWidth >= 660
                  ? 2
                  : 1;
              return Wrap(
                spacing: 16,
                runSpacing: 16,
                children: [
                  for (final room in openRooms)
                    SizedBox(
                      width: (b.maxWidth - 16 * (columns - 1)) / columns,
                      child: _openRoomCard(room),
                    ),
                ],
              );
            },
          ),
        const SizedBox(height: 16),
        Align(
          alignment: Alignment.centerLeft,
          child: TextButton.icon(
            icon: const Icon(Icons.tune),
            label: const Text('Kiểm tra camera, micro và loa'),
            onPressed: () => navigate(2, tab: 0),
          ),
        ),
      ],
    );
  }

  bool _closed(JsonMap room) =>
      room['status'] == 'CLOSED' || room['status'] == 'DA_DONG';
  bool _owned(JsonMap room) =>
      room['hostId'] != null && room['hostId'] == app.user?['id'];

  Widget _reopenButton(JsonMap room) {
    final cleaning = app.cleaningRooms.contains(room['id']);
    return FilledButton(
      onPressed: cleaning || !online || app.busy
          ? null
          : () => showDialog<void>(
              context: context,
              builder: (_) => _Prejoin(
                app: app,
                code: room['code'] as String,
                pin: '',
                preview: room,
                reopen: true,
              ),
            ),
      child: Text(cleaning ? 'Đang dọn…' : 'Mở lại'),
    );
  }

  Widget _openRoomCard(JsonMap room) {
    final scheme = Theme.of(context).colorScheme;
    final roomCode = room['code'] as String? ?? '';
    final locked = room['locked'] == true;
    final status = locked ? 'Đang khóa' : 'Đang diễn ra';
    return Material(
      color: scheme.surface,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(18),
        side: BorderSide(color: _line(context)),
      ),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(20, 18, 18, 14),
        child: Column(
          children: [
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Container(
                  width: 52,
                  height: 52,
                  decoration: BoxDecoration(
                    color: const Color(0xffebe5ff),
                    borderRadius: BorderRadius.circular(13),
                  ),
                  child: const Icon(
                    Icons.code_rounded,
                    size: 32,
                    color: Color(0xff50389a),
                  ),
                ),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Tooltip(
                        message: roomCode,
                        child: Text(
                          room['name'] as String? ?? '',
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            fontSize: 17,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ),
                      const SizedBox(height: 5),
                      Row(
                        children: [
                          Icon(
                            Icons.circle,
                            size: 10,
                            color: locked
                                ? const Color(0xffdc8b14)
                                : const Color(0xff109361),
                          ),
                          const SizedBox(width: 8),
                          Flexible(
                            child: Text(
                              '$status  •  ${room['people'] ?? 0} người',
                              style: TextStyle(
                                color: scheme.onSurfaceVariant,
                                fontSize: 13,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ],
            ),
            const SizedBox(height: 14),
            Align(
              alignment: Alignment.centerRight,
              child: IconButton.outlined(
                tooltip: 'Tham gia · $roomCode',
                style: IconButton.styleFrom(
                  minimumSize: const Size(52, 38),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 6,
                  ),
                  foregroundColor: scheme.primary,
                  side: BorderSide(
                    color: scheme.primary.withValues(alpha: .65),
                  ),
                  shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(13),
                  ),
                ),
                onPressed: app.busy || !online
                    ? null
                    : () {
                        code.text = roomCode;
                        pin.clear();
                        setState(() {
                          codeError = null;
                          pinError = null;
                        });
                        pinFocus.requestFocus();
                        final field = pinFocus.context;
                        if (field != null) {
                          Scrollable.ensureVisible(
                            field,
                            alignment: .5,
                            duration: const Duration(milliseconds: 220),
                          );
                        }
                      },
                icon: const Icon(Icons.arrow_forward_rounded, size: 22),
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _closedRoomRow(JsonMap room) {
    final name = room['name'] as String? ?? '';
    final roomCode = room['code'] as String? ?? '';
    return Material(
      color: Theme.of(context).colorScheme.surface,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(12),
        side: BorderSide(color: _line(context)),
      ),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: LayoutBuilder(
          builder: (context, bounds) {
            final join = _reopenButton(room);
            final details = Row(
              children: [
                CircleAvatar(
                  radius: 20,
                  backgroundColor: const Color(0xffe6eddf),
                  foregroundColor: _accent,
                  child: Text(
                    _initials(name),
                    style: const TextStyle(fontSize: 12),
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        name,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(fontWeight: FontWeight.w700),
                      ),
                      const SizedBox(height: 4),
                      Wrap(
                        spacing: 8,
                        runSpacing: 4,
                        children: [
                          Text(
                            'Đã kết thúc',
                            style: TextStyle(
                              color: Theme.of(context).colorScheme.primary,
                              fontSize: 12,
                            ),
                          ),
                          Text(
                            '${room['people']}/${room['capacity']} người',
                            style: TextStyle(
                              color: _muted(context),
                              fontSize: 12,
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 4),
                      Tooltip(
                        message: roomCode,
                        child: Text(
                          roomCode,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            color: _muted(context),
                            fontSize: 12,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
                if (bounds.maxWidth >= 400) ...[
                  const SizedBox(width: 16),
                  join,
                ],
              ],
            );
            return bounds.maxWidth >= 400
                ? details
                : Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      details,
                      const SizedBox(height: 12),
                      Align(alignment: Alignment.centerRight, child: join),
                    ],
                  );
          },
        ),
      ),
    );
  }

  Widget _empty(IconData icon, String title, String subtitle) => Card(
    child: Padding(
      padding: const EdgeInsets.all(32),
      child: Column(
        children: [
          Icon(icon, size: 42, color: _muted(context)),
          const SizedBox(height: 16),
          Text(
            title,
            style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w600),
          ),
          const SizedBox(height: 8),
          Text(
            subtitle,
            textAlign: TextAlign.center,
            style: TextStyle(color: _muted(context)),
          ),
        ],
      ),
    ),
  );
  Future<void> _createRoom() async {
    final name = TextEditingController(), roomPin = TextEditingController();
    final form = GlobalKey<FormState>();
    var capacity = math.min(10, app.signal.maxParticipants);
    var type = 'MEETING';
    var protected = false;
    final emails = TextEditingController();
    final accepted = await showDialog<bool>(
      context: context,
      builder: (context) => StatefulBuilder(
        builder: (context, update) => AlertDialog(
          backgroundColor: Theme.of(context).scaffoldBackgroundColor,
          title: const Text(
            'Tạo phòng mới',
            style: TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
          ),
          content: SizedBox(
            width: 400,
            child: Form(
              key: form,
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    _fieldLabel(
                      'Tên phòng',
                      TextFormField(
                        controller: name,
                        autofocus: true,
                        decoration: const InputDecoration(
                          hintText: 'Ví dụ: Họp nhóm sản phẩm',
                        ),
                        validator: (v) => v == null || v.trim().isEmpty
                            ? 'Nhập tên phòng.'
                            : v.trim().length > 100
                            ? 'Tên phòng tối đa 100 ký tự.'
                            : null,
                      ),
                    ),
                    const SizedBox(height: 16),
                    RoomTypePicker(type, (v) => update(() => type = v)),
                    const SizedBox(height: 12),
                    _inviteField(emails),
                    CheckboxListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('Yêu cầu PIN'),
                      value: protected,
                      onChanged: (v) => update(() => protected = v == true),
                    ),
                    if (protected)
                      _fieldLabel(
                        'PIN',
                        TextFormField(
                          controller: roomPin,
                          obscureText: true,
                          keyboardType: TextInputType.number,
                          decoration: const InputDecoration(
                            hintText: 'PIN gồm 4–6 chữ số',
                          ),
                          validator: (v) =>
                              RegExp(r'^\d{4,6}$').hasMatch(v ?? '')
                              ? null
                              : 'PIN phải gồm 4–6 chữ số.',
                        ),
                      ),
                    const SizedBox(height: 16),
                    _fieldLabel(
                      'Số người tối đa (bao gồm chủ phòng)',
                      DropdownButtonFormField<int>(
                        key: ValueKey(type == 'PERSONAL'),
                        initialValue: type == 'PERSONAL' ? 2 : capacity,
                        style: Theme.of(context).textTheme.bodyMedium,
                        items: [
                          for (var i = 2; i <= app.signal.maxParticipants; i++)
                            DropdownMenuItem(value: i, child: Text('$i người')),
                        ],
                        onChanged: type == 'PERSONAL'
                            ? null
                            : (v) => update(() => capacity = v!),
                      ),
                    ),
                    const SizedBox(height: 16),
                    Text(
                      'Mã phòng được máy chủ tạo tự động.',
                      style: TextStyle(fontSize: 12, color: _muted(context)),
                    ),
                    const SizedBox(height: 32),
                  ],
                ),
              ),
            ),
          ),
          actions: [
            FilledButton(
              onPressed: () {
                if (_validateForm(form)) Navigator.pop(context, true);
              },
              child: const Text('Tạo phòng'),
            ),
            OutlinedButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('Hủy'),
            ),
          ],
        ),
      ),
    );
    final roomName = name.text.trim(),
        secret = protected ? roomPin.text : '',
        invitees = emails.text;
    // Wait until the dialog route has released its text fields.
    await Future<void>.delayed(const Duration(milliseconds: 250));
    name.dispose();
    roomPin.dispose();
    emails.dispose();
    if (accepted == true && mounted && online) {
      app.startMic = false;
      app.startCamera = false;
      await app.perform(
        () => app.createRoom(
          roomName,
          secret,
          type == 'PERSONAL' ? 2 : capacity,
          invitees,
          type,
        ),
      );
    }
  }

  Future<void> _prepare() async {
    if (app.busy || !online) return;
    final input = code.text.trim().toUpperCase();
    final roomCode = RegExp(r'^HTTPS?://').hasMatch(input)
        ? RegExp(r'\bMMR-[A-HJ-NP-Z2-9]{16}\b').firstMatch(input)?.group(0) ??
              input
        : input;
    final secret = pin.text;
    setState(() {
      codeError = roomCode.isEmpty
          ? 'Nhập mã phòng.'
          : RegExp(r'^MMR-[A-HJ-NP-Z2-9]{16}$').hasMatch(roomCode)
          ? null
          : 'Mã phòng gồm MMR- và 16 ký tự.';
      pinError = secret.isEmpty || RegExp(r'^[0-9]{4,6}$').hasMatch(secret)
          ? null
          : 'PIN gồm 4–6 chữ số.';
    });
    if (codeError != null || pinError != null) {
      (codeError != null ? codeFocus : pinFocus).requestFocus();
      return;
    }
    JsonMap? preview;
    await app.perform(() async {
      preview =
          (await app.api.request(
                'rooms',
                body: {
                  'action': 'LOOKUP_ROOM',
                  'joinCode': roomCode,
                  'pin': secret,
                },
              ))['preview']
              as JsonMap;
    });
    if (!mounted || preview == null) return;
    await showDialog<void>(
      context: context,
      builder: (_) =>
          _Prejoin(app: app, code: roomCode, pin: secret, preview: preview!),
    );
  }

  Widget? _historyAction(JsonMap item) {
    final room = app.catalog
        .where((r) => r['code'] == item['code'])
        .firstOrNull;
    if (room != null) {
      return _owned(room) && _closed(room) ? _reopenButton(room) : null;
    }
    if (item['host'] != true || item['code'] is! String) return null;
    return _reopenButton(item);
  }

  Widget _history() {
    final query = search.text.trim().toLowerCase();
    final entries = app.meetingHistory
        .where((r) => '${r['name']} ${r['code']}'.toLowerCase().contains(query))
        .toList();
    return _page(
      title: 'Lịch sử cuộc họp',
      subtitle: 'Lịch sử được lưu trên trình duyệt này.',
      children: [
        TextField(
          controller: search,
          decoration: const InputDecoration(
            hintText: 'Tìm theo tên hoặc mã phòng',
            prefixIcon: Icon(Icons.search),
          ),
          onChanged: (_) => setState(() {}),
        ),
        const SizedBox(height: 20),
        if (entries.isEmpty)
          _empty(
            Icons.history,
            query.isEmpty ? 'Chưa có cuộc họp' : 'Không tìm thấy cuộc họp',
            query.isEmpty
                ? 'Các cuộc họp bạn đã rời sẽ xuất hiện ở đây.'
                : 'Thử tên hoặc mã phòng khác.',
          ),
        for (final item in entries)
          Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: Card(
              child: ListTile(
                contentPadding: const EdgeInsets.all(16),
                leading: const Icon(Icons.video_call_outlined, color: _accent),
                title: Text(item['name'] as String? ?? ''),
                trailing: _historyAction(item),
                subtitle: Text(
                  '${item['code']} · ${_date(item['startedAt'] as String?)}\n${_duration(item['duration'] as int? ?? 0)} · ${item['people']} người · ${item['host'] == true ? 'Chủ phòng' : 'Thành viên'}',
                ),
                isThreeLine: true,
              ),
            ),
          ),
        if (app.meetingHistory.isNotEmpty)
          Align(
            alignment: Alignment.centerRight,
            child: TextButton.icon(
              onPressed: () async {
                final clear = await showDialog<bool>(
                  context: context,
                  builder: (context) => AlertDialog(
                    title: const Text('Xóa lịch sử trên trình duyệt?'),
                    content: const Text(
                      'Các mục lịch sử đã lưu cho tài khoản này sẽ được xóa.',
                    ),
                    actions: [
                      TextButton(
                        onPressed: () => Navigator.pop(context),
                        child: const Text('Hủy'),
                      ),
                      FilledButton(
                        onPressed: () => Navigator.pop(context, true),
                        child: const Text('Xóa lịch sử'),
                      ),
                    ],
                  ),
                );
                if (clear == true) app.clearMeetingHistory();
              },
              icon: const Icon(Icons.delete_outline),
              label: const Text('Xóa lịch sử'),
            ),
          ),
      ],
    );
  }

  Widget _settings() => _page(
    title: 'Cài đặt',
    subtitle: '',
    children: [
      Row(
        children: [
          for (final tab in [(0, 'Thiết bị'), (1, 'Tài khoản')])
            Padding(
              padding: const EdgeInsets.only(right: 4),
              child: TextButton(
                onPressed: () => navigate(2, tab: tab.$1),
                style: TextButton.styleFrom(
                  backgroundColor: settingsTab == tab.$1
                      ? Theme.of(context).colorScheme.primaryContainer
                      : _elevated(context),
                  foregroundColor: settingsTab == tab.$1
                      ? Theme.of(context).colorScheme.onPrimaryContainer
                      : _muted(context),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 16,
                    vertical: 14,
                  ),
                  shape: const StadiumBorder(),
                ),
                child: Text(
                  tab.$2,
                  style: const TextStyle(fontWeight: FontWeight.w700),
                ),
              ),
            ),
        ],
      ),
      const SizedBox(height: 18),
      ListTile(
        leading: const Icon(Icons.notifications_outlined),
        title: const Text('Quản lý thông báo'),
        onTap: () => _openInbox(context, app, manage: true),
      ),
      if (settingsTab == 0)
        _DeviceSettings(app: app, workspace: true)
      else
        _AccountPane(app: app),
    ],
  );
}

class _Status extends StatelessWidget {
  final bool connected, recovering;
  const _Status({required this.connected, required this.recovering});
  @override
  Widget build(BuildContext context) => Container(
    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
    decoration: BoxDecoration(
      color: (connected ? _teal : Colors.orange).withValues(alpha: .10),
      borderRadius: BorderRadius.circular(99),
    ),
    child: Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Icon(
          Icons.circle,
          size: 8,
          color: connected
              ? Theme.of(context).colorScheme.primary
              : Theme.of(context).colorScheme.tertiary,
        ),
        const SizedBox(width: 6),
        Flexible(
          child: Text(
            recovering
                ? 'Đang kết nối lại'
                : connected
                ? 'Đã kết nối'
                : 'Mất kết nối',
            style: TextStyle(
              color: connected
                  ? Theme.of(context).colorScheme.primary
                  : Theme.of(context).colorScheme.error,
              fontSize: 12,
              fontWeight: FontWeight.w600,
            ),
          ),
        ),
      ],
    ),
  );
}

class _Prejoin extends StatefulWidget {
  final AppController app;
  final String code, pin;
  final String? invitationId;
  final JsonMap preview;
  final bool reopen;
  const _Prejoin({
    required this.app,
    required this.code,
    required this.pin,
    this.invitationId,
    required this.preview,
    this.reopen = false,
  });
  @override
  State<_Prejoin> createState() => _PrejoinState();
}

class _PrejoinState extends State<_Prejoin> {
  final preview = createPreview();
  bool working = false;
  String? error;
  @override
  void dispose() {
    unawaited(preview.close());
    preview.dispose();
    super.dispose();
  }

  Future<void> _toggle(bool camera) async {
    setState(() {
      working = true;
      error = null;
    });
    try {
      if (camera) {
        await preview.toggleCamera();
      } else {
        await preview.toggleMicrophone();
      }
    } catch (_) {
      if (mounted) error = 'Không mở được thiết bị. Kiểm tra quyền camera/micro trong trình duyệt.';
    }
    if (mounted) setState(() => working = false);
  }

  Widget _preview() => Column(
    children: [
      AspectRatio(
        aspectRatio: 16 / 9,
        child: Container(
          clipBehavior: Clip.antiAlias,
          decoration: BoxDecoration(
            color: _elevated(context),
            border: Border.all(color: _line(context)),
            borderRadius: BorderRadius.circular(16),
          ),
          child: preview.feed != null
              ? mediaView(preview.feed!)
              : Center(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      _portrait(
                        widget.app,
                        widget.app.user?['id'],
                        widget.app.user?['displayName'] ?? '',
                        MediaQuery.sizeOf(context).width < 380 ? 32 : 48,
                      ),
                      const SizedBox(height: 24),
                      Text(
                        'Camera đang tắt',
                        style: TextStyle(color: _muted(context)),
                      ),
                    ],
                  ),
                ),
        ),
      ),
      const SizedBox(height: 16),
      Wrap(
        alignment: WrapAlignment.center,
        spacing: 12,
        runSpacing: 8,
        children: [
          OutlinedButton.icon(
            onPressed: working ? null : () => _toggle(true),
            icon: Icon(
              preview.feed == null
                  ? Icons.videocam_off_outlined
                  : Icons.videocam_outlined,
            ),
            label: Text(preview.feed == null ? 'Bật camera' : 'Tắt camera'),
          ),
          OutlinedButton.icon(
            onPressed: working ? null : () => _toggle(false),
            icon: Icon(
              preview.microphone
                  ? Icons.mic_none_outlined
                  : Icons.mic_off_outlined,
            ),
            label: Text(preview.microphone ? 'Tắt micro' : 'Bật micro'),
          ),
        ],
      ),
      const SizedBox(height: 12),
      Text(
        'Chỉ có bạn nhìn thấy bản xem trước này.',
        style: TextStyle(fontSize: 12, color: _muted(context)),
      ),
    ],
  );
  @override
  Widget build(BuildContext context) => Dialog.fullscreen(
    backgroundColor: Theme.of(context).scaffoldBackgroundColor,
    child: SafeArea(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(28, 24, 28, 16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'TRƯỚC KHI VÀO PHÒNG',
                  style: TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w700,
                    color: _muted(context),
                  ),
                ),
                const SizedBox(height: 4),
                const Text(
                  'Bạn đã sẵn sàng?',
                  style: TextStyle(fontSize: 26, fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 4),
                Text(
                  '${widget.preview['name'] ?? 'Phòng họp'}  ·  ${widget.code}',
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(color: _muted(context)),
                ),
              ],
            ),
          ),
          Expanded(
            child: SingleChildScrollView(
              padding: const EdgeInsets.fromLTRB(28, 8, 28, 20),
              child: LayoutBuilder(
                builder: (context, c) {
                  final settings = _DeviceSettings(
                    app: widget.app,
                    prejoin: true,
                  );
                  return c.maxWidth >= 850
                      ? Row(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Expanded(child: _preview()),
                            const SizedBox(width: 34),
                            SizedBox(
                              width: math.min(460, c.maxWidth * .38),
                              child: settings,
                            ),
                          ],
                        )
                      : Column(
                          children: [
                            _preview(),
                            const SizedBox(height: 24),
                            settings,
                          ],
                        );
                },
              ),
            ),
          ),
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 16),
            decoration: BoxDecoration(
              color: Theme.of(context).colorScheme.surface,
              border: Border(top: BorderSide(color: _line(context))),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (error != null) ...[
                  Text(
                    error!,
                    style: TextStyle(
                      color: Theme.of(context).colorScheme.error,
                    ),
                  ),
                  const SizedBox(height: 8),
                ],
                Wrap(
                  alignment: WrapAlignment.end,
                  spacing: 12,
                  runSpacing: 8,
                  children: [
                    OutlinedButton.icon(
                      onPressed: working ? null : () => Navigator.pop(context),
                      icon: const Icon(Icons.arrow_back, size: 18),
                      label: const Text('Quay lại sảnh'),
                    ),
                    FilledButton(
                      onPressed: working
                          ? null
                          : () async {
                              setState(() => working = true);
                              widget.app.startMic = preview.microphone;
                              widget.app.startCamera = preview.feed != null;
                              try {
                                await preview.close();
                              } catch (e) {
                                if (mounted) {
                                  setState(() {
                                    working = false;
                                    error = widget.app.describe(e);
                                  });
                                }
                                return;
                              }
                              if (!context.mounted) return;
                              Navigator.pop(context);
                              await widget.app.perform(
                                () => widget.reopen
                                    ? widget.app.reopenRoom(widget.code)
                                    : widget.app.joinRoom(
                                        widget.code,
                                        widget.pin,
                                        invitationId: widget.invitationId,
                                      ),
                              );
                            },
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text(
                            widget.reopen
                                ? 'Mở lại và vào phòng'
                                : 'Vào phòng họp',
                          ),
                          const SizedBox(width: 10),
                          const Icon(Icons.arrow_forward, size: 18),
                        ],
                      ),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ],
      ),
    ),
  );
}

class _Ended extends StatelessWidget {
  final AppController app;
  const _Ended({required this.app});
  @override
  Widget build(BuildContext context) {
    final meeting = app.lastMeeting!;
    return Center(
      child: SingleChildScrollView(
        padding: const EdgeInsets.all(24),
        child: SizedBox(
          width: 580,
          child: Card(
            child: Padding(
              padding: const EdgeInsets.all(40),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Container(
                    width: 80,
                    height: 80,
                    decoration: BoxDecoration(
                      color: _teal.withValues(alpha: .12),
                      shape: BoxShape.circle,
                    ),
                    child: const Icon(
                      Icons.check_rounded,
                      color: _teal,
                      size: 40,
                    ),
                  ),
                  const SizedBox(height: 24),
                  const Text(
                    'Đã rời phòng',
                    style: TextStyle(fontSize: 26, fontWeight: FontWeight.w700),
                    textAlign: TextAlign.center,
                  ),
                  const SizedBox(height: 24),
                  Text(
                    'Cảm ơn bạn đã dành thời gian kết nối.',
                    style: TextStyle(color: _muted(context)),
                    textAlign: TextAlign.center,
                  ),
                  const SizedBox(height: 24),
                  Text(
                    meeting['name'] as String? ?? '',
                    style: const TextStyle(fontWeight: FontWeight.w700),
                    textAlign: TextAlign.center,
                  ),
                  const SizedBox(height: 24),
                  Container(
                    padding: const EdgeInsets.all(24),
                    decoration: BoxDecoration(
                      color: _elevated(context),
                      borderRadius: BorderRadius.circular(12),
                    ),
                    child: Row(
                      children: [
                        for (final stat in [
                          (
                            _duration(meeting['duration'] as int? ?? 0),
                            'Thời lượng',
                          ),
                          ('${meeting['people']}', 'Người tham gia'),
                        ])
                          Expanded(
                            child: Column(
                              children: [
                                Text(
                                  stat.$1,
                                  style: const TextStyle(
                                    fontSize: 24,
                                    fontWeight: FontWeight.w700,
                                  ),
                                ),
                                const SizedBox(height: 8),
                                Text(
                                  stat.$2,
                                  style: TextStyle(color: _muted(context)),
                                ),
                              ],
                            ),
                          ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 24),
                  FilledButton(
                    onPressed: app.dismissEnded,
                    child: const Text('Quay lại sảnh'),
                  ),
                  const SizedBox(height: 24),
                  Text(
                    'MINI MEETING ROOM  ·  HẸN GẶP LẠI BẠN',
                    textAlign: TextAlign.center,
                    style: TextStyle(
                      fontSize: 12,
                      fontWeight: FontWeight.w700,
                      color: _muted(context),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _MeetingOrbit extends StatelessWidget {
  const _MeetingOrbit();
  @override
  Widget build(BuildContext context) => ExcludeSemantics(
    child: _IdleMotion(
      builder: (motion) => FittedBox(
        child: SizedBox(
          width: 360,
          height: 304,
          child: Stack(
            alignment: Alignment.center,
            children: [
              for (final width in [326.0, 244.0])
                Transform.rotate(
                  angle: -.32,
                  child: Container(
                    width: width,
                    height: width * .71,
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.all(
                        Radius.elliptical(width / 2, width * .355),
                      ),
                      border: Border.all(color: _lime.withValues(alpha: .52)),
                    ),
                  ),
                ),
              Container(
                width: 106,
                height: 106,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  color: _lime,
                  border: Border.all(color: Colors.white, width: 2),
                  boxShadow: const [
                    BoxShadow(color: Color(0x99d5f28c), blurRadius: 28),
                  ],
                ),
                child: const Icon(
                  Icons.videocam_rounded,
                  size: 56,
                  color: _ink,
                ),
              ),
              for (var i = 0; i < 6; i++)
                AnimatedBuilder(
                  animation: motion,
                  builder: (context, child) {
                    final angle = i * math.pi / 3 - math.pi / 2;
                    return Transform.translate(
                      offset: Offset(
                        155 * math.cos(angle),
                        117 * math.sin(angle) +
                            4 *
                                math.sin(2 * math.pi * motion.value) *
                                (i.isEven ? 1 : -1),
                      ),
                      child: child,
                    );
                  },
                  child: Container(
                    width: 60,
                    height: 60,
                    padding: const EdgeInsets.all(2),
                    decoration: const BoxDecoration(
                      shape: BoxShape.circle,
                      color: Colors.white,
                    ),
                    child: ClipOval(
                      child: FittedBox(
                        fit: BoxFit.none,
                        alignment: Alignment(i % 3 - 1.0, i < 3 ? -1 : 1),
                        child: Image.asset(
                          'assets/orbit.png',
                          width: 168,
                          height: 112,
                          cacheWidth: 504,
                        ),
                      ),
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    ),
  );
}
