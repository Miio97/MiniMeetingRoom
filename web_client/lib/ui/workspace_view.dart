part of 'meeting_app.dart';

class _Workspace extends StatefulWidget {
  final AppController app;
  const _Workspace({required this.app});
  @override
  State<_Workspace> createState() => _WorkspaceState();
}

class _WorkspaceState extends State<_Workspace> {
  static double _lobbyInset(double width) =>
      math.max((width - 1440) / 2, math.min(width * .05, (width - 956) / 2));

  int page = 0;

  String? codeError, pinError;
  final code = TextEditingController(),
      pin = TextEditingController(),
      videoSearch = TextEditingController(),
      search = TextEditingController();
  AppController get app => widget.app;
  @override
  void dispose() {
    codeFocus.dispose();
    pinFocus.dispose();
    code.dispose();
    pin.dispose();
    search.dispose();
    videoSearch.dispose();
    super.dispose();
  }

  final codeFocus = FocusNode(), pinFocus = FocusNode();
  bool get online => app.signal.connected && !app.recovering;
  void navigate(int destination) {
    app.clearError();
    app.clearInfo();
    setState(() {
      page = destination;
      codeError = pinError = null;
      pin.clear();
    });
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, c) {
      final compact = c.maxWidth < 980;
      final content = switch (page) {
        1 => _history(),
        2 => _page(
          title: 'Cài đặt',
          subtitle:
              'Cá nhân hóa giao diện và kiểm tra thiết bị trước khi vào phòng.',
          children: [_settings(c.maxWidth)],
        ),
        6 => _page(
          title: 'Thiết lập tài khoản',
          subtitle: '',
          children: [_AccountPane(app: app)],
        ),
        3 => _videos(),
        5 => SizedBox.expand(key: const ValueKey('effects-studio'), child: effectStudio(app.user!['id'].toString(), app.signal.effectCatalog)),
        4 => _WeekSchedule(
          full: true,
          initial: calendarDate,
          app: app,
          online: online,
          layout: (cal, book) => Padding(
            padding: EdgeInsets.symmetric(
              horizontal: compact
                  ? 14
                  : _lobbyInset(c.maxWidth).clamp(12.0, 76.0),
              vertical: compact
                  ? 14
                  : c.maxHeight < 760
                  ? 12
                  : 20,
            ),
            child: Align(
              alignment: Alignment.topCenter,
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 1440),
                child: cal,
              ),
            ),
          ),
        ),
        _ => _lobby(c.maxWidth),
      };
      const items = {
        0: 'Sảnh chính',
        3: 'Bản ghi',
        5: 'Khám phá',
        4: 'Lịch',
        2: 'Cài đặt',
      };
      void open(int id) => navigate(id);

      return Column(
        children: [
          Material(
            color: Theme.of(context).colorScheme.surface,
            child: SizedBox(
              height: compact ? 62 : 72,
              child: Padding(
                padding: EdgeInsets.symmetric(
                  horizontal: compact
                      ? 8
                      : math.max(12.0, _lobbyInset(c.maxWidth) - 40),
                ),
                child: Row(
                  children: [
                    if (compact)
                      PopupMenuButton<int>(
                        tooltip: 'Điều hướng',
                        icon: const Icon(Icons.menu),
                        onSelected: open,
                        itemBuilder: (_) => [
                          for (final e in items.entries)
                            PopupMenuItem(value: e.key, child: Text(e.value)),
                        ],
                      ),
                    Expanded(
                      child: Align(
                        alignment: Alignment.centerLeft,
                        child: InkWell(
                          onTap: () => open(0),
                          child: const _Brand(),
                        ),
                      ),
                    ),
                    if (!compact)
                      for (final e in items.entries)
                        Tooltip(
                          message: e.value,
                          child: TextButton(
                            style: TextButton.styleFrom(
                              backgroundColor: page == e.key ? _ink : null,
                              foregroundColor: page == e.key
                                  ? Colors.white
                                  : Theme.of(context).colorScheme.onSurface,
                              padding: const EdgeInsets.symmetric(
                                horizontal: 18,
                                vertical: 16,
                              ),
                              shape: const StadiumBorder(),
                            ),
                            onPressed: () => open(e.key),
                            child: Text(e.value),
                          ),
                        ),
                    if (compact) ...[
                      _bell(context, app),
                      _accountMenu(),
                    ] else
                      Expanded(
                        child: Row(
                          mainAxisAlignment: MainAxisAlignment.end,
                          children: [
                            _bell(context, app),
                            Flexible(child: _accountMenu()),
                          ],
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ),
          Expanded(
            child: _LobbyPhotoBackdrop(
              showPhoto:
                  page == 5 ||
                  page == 0 ||
                  page == 2 ||
                  page == 3 ||
                  page == 4,
              child: content,
            ),
          ),
        ],
      );
    },
  );
  Widget _accountMenu() {
    final scheme = Theme.of(context).colorScheme;
    final name = app.user?['displayName'] as String? ?? 'Tài khoản';
    final email = app.user?['email'] as String? ?? '';
    final detail = email.isNotEmpty
        ? email
        : app.user?['username'] as String? ?? '';

    PopupMenuItem<String> action(
      String id,
      String label,
      IconData icon, {
      bool danger = false,
    }) {
      final color = danger ? scheme.error : scheme.onSurface;
      return PopupMenuItem<String>(
        value: id,
        height: 48,
        padding: const EdgeInsets.symmetric(horizontal: 18),
        child: Row(
          children: [
            Icon(icon, size: 20, color: danger ? color : scheme.primary),
            const SizedBox(width: 13),
            Expanded(
              child: Text(
                label,
                style: TextStyle(
                  color: color,
                  fontSize: 14,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
          ],
        ),
      );
    }

    return PopupMenuButton<String>(
      key: const ValueKey('mobile-account'),
      tooltip: 'Tài khoản',
      enabled: !app.busy,
      position: PopupMenuPosition.under,
      offset: const Offset(0, 10),
      constraints: BoxConstraints.tightFor(
        width: math.min(288, MediaQuery.sizeOf(context).width - 24),
      ),
      elevation: 4,
      shadowColor: _ink.withValues(alpha: .14),
      color: scheme.surface,
      surfaceTintColor: Colors.transparent,
      clipBehavior: Clip.antiAlias,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(20),
        side: BorderSide(color: _line(context)),
      ),
      onSelected: (value) {
        switch (value) {
          case 'theme':
            app.toggleTheme();
          case 'history':
            navigate(1);
          case 'account':
            navigate(6);
          case 'settings':
            navigate(2);
          case 'logout':
            app.perform(app.logout);
        }
      },
      itemBuilder: (_) => [
        PopupMenuItem<String>(
          enabled: false,
          padding: const EdgeInsets.symmetric(horizontal: 9),
          child: Container(
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: _elevated(context),
              borderRadius: BorderRadius.circular(14),
            ),
            child: Row(
              children: [
                _avatar(),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        name,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 15,
                          fontWeight: FontWeight.w700,
                          color: scheme.onSurface,
                        ),
                      ),
                      if (detail.isNotEmpty)
                        Text(
                          detail,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            fontSize: 12,
                            fontWeight: FontWeight.w400,
                            color: scheme.onSurfaceVariant,
                          ),
                        ),
                    ],
                  ),
                ),
              ],
            ),
          ),
        ),
        action(
          'account',
          'Thiết lập tài khoản',
          Icons.manage_accounts_outlined,
        ),
        action('history', 'Lịch sử', Icons.history_rounded),
        action(
          'theme',
          app.darkMode ? 'Giao diện sáng' : 'Giao diện tối',
          app.darkMode ? Icons.light_mode_outlined : Icons.dark_mode_outlined,
        ),
        action('settings', 'Cài đặt', Icons.settings_outlined),
        const PopupMenuDivider(height: 10),
        action('logout', 'Đăng xuất', Icons.logout_rounded, danger: true),
      ],
      child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 5, horizontal: 4),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            _avatar(),
            if (MediaQuery.sizeOf(context).width >= 980) ...[
              const SizedBox(width: 9),
              Flexible(
                child: ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 110),
                  child: Text(
                    name,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(fontWeight: FontWeight.w600),
                  ),
                ),
              ),
              const SizedBox(width: 4),
              const Icon(Icons.keyboard_arrow_down_rounded, size: 20),
            ],
          ],
        ),
      ),
    );
  }

  Widget _avatar() =>
      _portrait(app, app.user?['id'], app.user?['displayName'] ?? '', 18);

  Widget _settings(double width) {
    final scheme = Theme.of(context).colorScheme;
    final dark = Theme.of(context).brightness == Brightness.dark;
    Widget themeOption(bool isDark, String label, IconData icon) {
      final selected = app.darkMode == isDark;
      return Expanded(
        child: InkWell(
          borderRadius: BorderRadius.circular(14),
          onTap: () {
            if (app.darkMode != isDark) app.toggleTheme();
          },
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 14),
            decoration: BoxDecoration(
              color: selected
                  ? scheme.primary.withValues(alpha: dark ? 0.22 : 0.12)
                  : (dark ? _elevated(context) : const Color(0xfff4f7f5)),
              borderRadius: BorderRadius.circular(14),
              border: Border.all(
                color: selected
                    ? scheme.primary.withValues(alpha: 0.45)
                    : scheme.outlineVariant,
                width: selected ? 1.4 : 1,
              ),
            ),
            child: Row(
              children: [
                Icon(
                  icon,
                  size: 18,
                  color: selected ? scheme.primary : _muted(context),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    label,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontSize: 13.5,
                      fontWeight: FontWeight.w700,
                      color: selected ? scheme.primary : scheme.onSurface,
                    ),
                  ),
                ),
                if (selected)
                  Container(
                    width: 8,
                    height: 8,
                    decoration: BoxDecoration(
                      color: scheme.primary,
                      shape: BoxShape.circle,
                    ),
                  ),
              ],
            ),
          ),
        ),
      );
    }

    final left = Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Card(
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(22),
            side: BorderSide(color: scheme.outlineVariant),
          ),
          child: Padding(
            padding: const EdgeInsets.all(22),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'Giao diện',
                  style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 4),
                Text(
                  'Chọn chế độ hiển thị cho MiniMeeting.',
                  style: TextStyle(color: _muted(context), fontSize: 13),
                ),
                const SizedBox(height: 16),
                Row(
                  children: [
                    themeOption(
                      false,
                      'Giao diện sáng',
                      Icons.light_mode_outlined,
                    ),
                    const SizedBox(width: 12),
                    themeOption(true, 'Giao diện tối', Icons.dark_mode_outlined),
                  ],
                ),
              ],
            ),
          ),
        ),
        const SizedBox(height: 16),
        Card(
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(22),
            side: BorderSide(color: scheme.outlineVariant),
          ),
          child: Padding(
            padding: const EdgeInsets.all(22),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'Thông báo',
                  style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 4),
                Text(
                  'Xem và quản lý thông báo của ứng dụng.',
                  style: TextStyle(color: _muted(context), fontSize: 13),
                ),
                const SizedBox(height: 14),
                OutlinedButton(
                  style: OutlinedButton.styleFrom(
                    minimumSize: const Size(0, 42),
                    padding: const EdgeInsets.symmetric(
                      horizontal: 18,
                      vertical: 10,
                    ),
                    shape: const StadiumBorder(),
                    backgroundColor: dark
                        ? _elevated(context)
                        : const Color(0xfff1f7f3),
                    foregroundColor: scheme.primary,
                    side: BorderSide(
                      color: scheme.outlineVariant.withValues(alpha: 0.8),
                    ),
                  ),
                  onPressed: () => _openInbox(context, app, manage: true),
                  child: const Text(
                    'Quản lý thông báo',
                    style: TextStyle(fontWeight: FontWeight.w700),
                  ),
                ),
              ],
            ),
          ),
        ),
      ],
    );
    final right = _DeviceSettings(app: app, workspace: true);
    if (width >= 900) {
      return Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Expanded(flex: 5, child: left),
          const SizedBox(width: 18),
          Expanded(flex: 7, child: right),
        ],
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [left, const SizedBox(height: 16), right],
    );
  }

  Widget _page({
    required String title,
    required String subtitle,
    required List<Widget> children,
    EdgeInsets? padding,
    String? eyebrow,
    Widget? trailing,
  }) => SingleChildScrollView(
    key: ValueKey(page),
    padding:
        padding ??
        (MediaQuery.sizeOf(context).width < _Layout.mobile
            ? const EdgeInsets.all(_Layout.gutter)
            : const EdgeInsets.fromLTRB(12, 20, 24, 24)),
    child: Align(
      alignment: Alignment.topCenter,
      child: ConstrainedBox(
        constraints: BoxConstraints(maxWidth: page == 0 ? 1440 : 1280),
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
  DateTime? calendarDate;
  String fold(String input) {
    var result = input.toLowerCase();
    for (final group in [
      'aàáạảãâầấậẩẫăằắặẳẵ',
      'eèéẹẻẽêềếệểễ',
      'iìíịỉĩ',
      'oòóọỏõôồốộổỗơờớợởỡ',
      'uùúụủũưừứựửữ',
      'yỳýỵỷỹ',
      'dđ',
    ]) {
      result = result.replaceAll(RegExp('[$group]'), group[0]);
    }
    return result;
  }

  List<JsonMap> _recentRooms() {
    final history = <String, JsonMap>{};
    for (final visit in app.meetingHistory) {
      final code = visit['code'] as String? ?? '';
      if (code.isNotEmpty) history.putIfAbsent(code, () => visit);
    }
    final recent = <String, JsonMap>{};
    for (final room in app.catalog) {
      final code = room['code'] as String? ?? '';
      if (code.isEmpty) continue;
      final cached = history[code];
      if (cached == null && !_owned(room) && room['recentAt'] == null) continue;
      recent[code] = {
        ...?cached,
        ...room,
        'known': online && !app.catalogFailed,
        if ((room['participants'] as List?)?.isEmpty ?? true)
          'participants': cached?['participants'] ?? [],
      };
    }
    // Catalog deltas may arrive out of order. Match the server's recency order
    // so the five previews stay paired with the correct rooms.
    final result = recent.values.toList();
    if (result.any((r) => r['recentAt'] != null)) {
      result.sort((a, b) {
        final byVisit = (b['recentAt'] as String? ?? '').compareTo(
          a['recentAt'] as String? ?? '',
        );
        if (byVisit != 0) return byVisit;
        final byCreation = (b['createdAt'] as String? ?? '').compareTo(
          a['createdAt'] as String? ?? '',
        );
        return byCreation != 0
            ? byCreation
            : (b['id'] as int).compareTo(a['id'] as int);
      });
      return [
        ...result,
        for (final entry in history.entries)
          if (!recent.containsKey(entry.key)) {...entry.value, 'known': false},
      ];
    }
    return [
      for (final entry in history.entries)
        recent.remove(entry.key) ?? {...entry.value, 'known': false},
      ...recent.values,
    ];
  }

  Widget _lobby(double width) {
    final name = (app.user?['displayName'] as String? ?? 'bạn')
        .trim()
        .split(RegExp(r'\s+'))
        .last;
    final today = _vietnamDay(DateTime.now());
    final rooms = app.catalog.where((r) => !_closed(r)).toList();
    final recent = _recentRooms();
    return _page(
      padding: width < _Layout.mobile
          ? const EdgeInsets.all(_Layout.gutter)
          : EdgeInsets.symmetric(
              horizontal: width < 980 ? 20 : _lobbyInset(width),
              vertical: 20,
            ),
      title: 'Xin chào, $name',
      subtitle:
          '${_weekdayName(today)}, ${today.day} tháng ${today.month} năm ${today.year}',
      trailing: _Status(connected: online, recovering: app.recovering),
      children: [
        _WeekSchedule(
          app: app,
          online: online,
          openCalendar: (date) {
            calendarDate = date;
            navigate(4);
          },
          layout: (calendar, book) => LayoutBuilder(
            builder: (context, bounds) {
              final hero = _lobbyActions(book, rooms.length);
              if (bounds.maxWidth < 956) {
                return Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [hero, const SizedBox(height: 16), calendar],
                );
              }
              final calendarWidth = (bounds.maxWidth - 16) / 3;
              // Let the hero determine the height, including validation messages.
              return Stack(
                children: [
                  Padding(
                    padding: EdgeInsets.only(right: calendarWidth + 16),
                    child: hero,
                  ),
                  Positioned(
                    top: 0,
                    bottom: 0,
                    right: 0,
                    width: calendarWidth,
                    child: calendar,
                  ),
                ],
              );
            },
          ),
        ),
        const SizedBox(height: 16),
        _openRooms(recent),
      ],
    );
  }

  Widget _lobbyActions(VoidCallback? book, int count) => LayoutBuilder(
    key: const ValueKey('lobby-hero'),
    builder: (context, b) {
      final narrow = b.maxWidth < 580;
      const pad = 16.0;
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
                    fontSize: 36,
                    fontWeight: FontWeight.w800,
                    color: Colors.white,
                  ),
                ),
                Text(
                  'một không gian.',
                  style: TextStyle(
                    fontSize: 39,
                    fontFamily: 'Lora',
                    height: 1.14,
                    fontStyle: FontStyle.italic,
                    color: _lime,
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 12),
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
                    child: SizedBox(height: 209, child: _MeetingOrbit()),
                  ),
                ],
              ),
            const SizedBox(height: 14),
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
                'Phòng gần đây',
                style: TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
              ),
            ),
            TextButton.icon(
              key: const ValueKey('view-all-recent'),
              onPressed: _showRecentRooms,
              style: TextButton.styleFrom(
                foregroundColor: Theme.of(context).colorScheme.primary,
                backgroundColor: Theme.of(context).colorScheme.surface
                    .withValues(alpha: .88),
              ),
              icon: const Icon(Icons.arrow_forward_rounded, size: 20),
              iconAlignment: IconAlignment.end,
              label: const Text('Xem tất cả'),
            ),
          ],
        ),
        const SizedBox(height: 12),
        if (openRooms.isEmpty &&
            (app.recovering ||
                (!online && app.busy) ||
                (online &&
                    (app.catalogLoading ||
                        (!app.catalogLoaded &&
                            !app.catalogFailed &&
                            openRooms.isEmpty)))))
          Center(
            child: Text(
              app.recovering
                  ? 'Đang kết nối lại…'
                  : online
                  ? 'Đang tải danh sách phòng…'
                  : 'Đang kết nối…',
            ),
          )
        else if (openRooms.isEmpty && (!online || app.catalogFailed))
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
              final width = b.maxWidth;
              final columns = width >= 940
                  ? 5
                  : width >= 720
                  ? 3
                  : width >= 450
                  ? 2
                  : 1;
              final gap = width < 1120 ? 10.0 : 14.0;
              final extra = math.max(
                0.0,
                MediaQuery.textScalerOf(context).scale(16) - 16,
              );
              return Wrap(
                key: const ValueKey('recent-rooms'),
                spacing: gap,
                runSpacing: gap,
                children: [
                  for (final room in openRooms.take(5))
                    SizedBox(
                      key: ValueKey("recent-${room['code']}"),
                      width: (width + gap) / columns - gap - .001,
                      height: 156 + extra * 5,
                      child: _roomCard(room),
                    ),
                ],
              );
            },
          ),
      ],
    );
  }

  bool _closed(JsonMap room) =>
      room['status'] == 'CLOSED' || room['status'] == 'DA_DONG';
  bool _owned(JsonMap room) =>
      room['hostId'] != null && room['hostId'] == app.user?['id'];

  Widget _roomArrow(
    String label,
    VoidCallback? onPressed, {
    bool live = false,
  }) {
    final scheme = Theme.of(context).colorScheme;
    return IconButton(
      tooltip: label,
      onPressed: onPressed,
      style: IconButton.styleFrom(
        minimumSize: const Size.square(40),
        backgroundColor: live
            ? scheme.primary
            : scheme.primary.withValues(alpha: .11),
        foregroundColor: live ? scheme.onPrimary : scheme.primary,
        shape: const CircleBorder(),
      ),
      icon: const Icon(Icons.arrow_forward_rounded, size: 21),
    );
  }

  Widget _reopenButton(JsonMap room, {bool compact = false}) {
    final cleaning = app.cleaningRooms.contains(room['id']);
    final label = cleaning ? 'Đang dọn…' : 'Mở lại';
    final VoidCallback? reopen = cleaning || !online || app.busy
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
          );
    return compact
        ? _roomArrow(label, reopen)
        : FilledButton(onPressed: reopen, child: Text(label));
  }

  void _prepareJoin(String roomCode) {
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
  }

  Widget _roomAvatars(JsonMap room) {
    final visible = (room['participants'] as List? ?? [])
        .whereType<JsonMap>()
        .where((p) => (p['displayName'] as String? ?? '').trim().isNotEmpty)
        .take(4)
        .toList();
    // Older catalogs have only a headcount. We still know the signed-in
    // account for a room the user hosted or joined.
    if (visible.isEmpty && app.user != null) visible.add(app.user!);
    if (visible.isEmpty) return const SizedBox.shrink();
    final total =
        (room['participantCount'] as num?)?.toInt() ??
        (room['people'] as num?)?.toInt() ??
        0;
    final scheme = Theme.of(context).colorScheme;
    return SizedBox(
      height: 36,
      child: LayoutBuilder(
        builder: (context, bounds) {
          final remainder = math.max(0, total - visible.length);
          final count = visible.length + (remainder > 0 ? 1 : 0);
          final step = math.min(
            27.0,
            math.max(0.0, (bounds.maxWidth - 34) / math.max(1, count - 1)),
          );
          return Stack(
            children: [
              for (var i = 0; i < visible.length; i++)
                Positioned(
                  left: i * step,
                  child: Tooltip(
                    message:
                        visible[i]['displayName'] as String? ?? 'Thành viên',
                    child: Container(
                      width: 34,
                      height: 34,
                      decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        border: Border.all(color: scheme.surface, width: 2),
                      ),
                      child: _portrait(
                        app,
                        (visible[i]['userId'] ?? visible[i]['id']) as int?,
                        visible[i]['displayName'] as String? ?? 'Thành viên',
                        15,
                      ),
                    ),
                  ),
                ),
              if (remainder > 0)
                Positioned(
                  left: visible.length * step,
                  child: Tooltip(
                    message: '$remainder người khác',
                    child: CircleAvatar(
                      radius: 17,
                      backgroundColor: scheme.primaryContainer,
                      foregroundColor: scheme.onPrimaryContainer,
                      child: Text(
                        '+$remainder',
                        style: const TextStyle(
                          fontSize: 11,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                  ),
                ),
            ],
          );
        },
      ),
    );
  }

  Future<void> _showRecentRooms() async {
    final selected = await _glass<JsonMap>(
      context: context,
      builder: (ctx) =>
          _RecentRoomsDialog(app: app, rooms: _recentRooms, fold: fold),
    );
    if (!mounted || selected == null) return;
    if (_closed(selected) && _owned(selected)) {
      await showDialog<void>(
        context: context,
        builder: (_) => _Prejoin(
          app: app,
          code: selected['code'] as String,
          pin: '',
          preview: selected,
          reopen: true,
        ),
      );
    } else if (selected['known'] == true && !_closed(selected)) {
      _prepareJoin(selected['code'] as String);
    }
  }

  Widget _roomCard(JsonMap room) {
    final type = _RoomType.of(app, room);
    final scheme = Theme.of(context).colorScheme;
    final roomCode = room['code'] as String? ?? '';
    final name = room['name'] as String? ?? '';
    final closed = _closed(room);
    final live = room['known'] == true && !closed;
    final locked = room['locked'] == true;
    final status = locked ? 'Đang khóa' : 'Đang diễn ra';
    final stateColor = live
        ? (locked ? const Color(0xffdc8b14) : scheme.primary)
        : scheme.onSurfaceVariant;
    return Material(
      color: live
          ? Color.alphaBlend(
              scheme.primary.withValues(alpha: .06),
              scheme.surface,
            )
          : scheme.surface,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(18),
        side: BorderSide(
          color: live ? scheme.primary.withValues(alpha: .45) : _line(context),
        ),
      ),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(15, 10, 12, 15),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Expanded(
              child: Row(
                children: [
                  Container(
                    width: 40,
                    height: 40,
                    decoration: BoxDecoration(
                      color: type.color.withValues(alpha: .13),
                      borderRadius: BorderRadius.circular(12),
                    ),
                    child: Tooltip(
                      message: type.label,
                      child: Icon(type.icon, color: type.color, size: 22),
                    ),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Tooltip(
                      message: name,
                      child: Text(
                        name,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(
                          fontSize: 15,
                          height: 1.35,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
            Row(
              children: [
                Icon(Icons.circle, size: 8, color: stateColor),
                const SizedBox(width: 7),
                Flexible(
                  child: Text(
                    live
                        ? '$status  •  ${room['people'] ?? 0} người'
                        : closed
                        ? room['participantCount'] == null
                              ? 'Đã kết thúc'
                              : "Đã kết thúc  •  ${room['participantCount']} người"
                        : 'Chưa xác định trạng thái',
                    style: TextStyle(
                      fontSize: 13,
                      color: stateColor,
                      fontWeight: FontWeight.w600,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            Row(
              children: [
                Expanded(child: _roomAvatars(room)),
                if (live || (closed && _owned(room))) const SizedBox(width: 6),
                if (live)
                  _roomArrow(
                    'Tham gia',
                    app.busy || !online ? null : () => _prepareJoin(roomCode),
                    live: true,
                  )
                else if (closed && _owned(room))
                  _reopenButton(room, compact: true),
              ],
            ),
          ],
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
    var capacity = 10;
    var protected = false;
    final emails = TextEditingController();
    var type = _RoomType.meeting;
    final accepted = await _glass<bool>(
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
                    _inviteField(emails),
                    const SizedBox(height: 16),
                    IntrinsicHeight(
                      child: Row(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                        Expanded(
                          child: _fieldLabel(
                            'Số người tối đa (bao gồm chủ phòng)',
                            DropdownButtonFormField<int>(
                              initialValue: capacity,
                              style: Theme.of(context).textTheme.bodyMedium,
                              items: [
                                for (
                                  var i = 2;
                                  i <= app.signal.maxParticipants;
                                  i++
                                )
                                  DropdownMenuItem(
                                    value: i,
                                    child: Text('$i người'),
                                  ),
                              ],
                              onChanged: (v) => update(() => capacity = v!),
                            ),
                          ),
                        ),
                        const SizedBox(width: 10),
                        SizedBox(
                          width: 140,
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.stretch,
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              const Text(
                                'Bảo mật',
                                style: TextStyle(
                                  fontWeight: FontWeight.w700,
                                  fontSize: 13,
                                ),
                              ),
                              const SizedBox(height: _Layout.gap),
                              Expanded(
                                child: InkWell(
                                  borderRadius: BorderRadius.circular(12),
                                  onTap: () =>
                                      update(() => protected = !protected),
                                  child: Container(
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 12,
                                    ),
                                decoration: BoxDecoration(
                                  color: protected
                                      ? (Theme.of(context).brightness ==
                                                Brightness.dark
                                            ? Theme.of(context)
                                                  .colorScheme
                                                  .primary
                                                  .withValues(alpha: 0.24)
                                            : const Color(0xffe8f5ee))
                                      : (Theme.of(context).brightness ==
                                                Brightness.dark
                                            ? const Color(0xff15271f)
                                            : const Color(0xfffafbf8)),
                                  borderRadius: BorderRadius.circular(12),
                                  border: Border.all(
                                    color: protected
                                        ? Theme.of(context).colorScheme.primary
                                        : Theme.of(
                                            context,
                                          ).colorScheme.outline,
                                    width: protected ? 1.5 : 1,
                                  ),
                                ),
                              child: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Icon(
                                    protected
                                        ? Icons.lock
                                        : Icons.lock_open_outlined,
                                    size: 16,
                                    color: protected
                                        ? Theme.of(context).colorScheme.primary
                                        : Theme.of(
                                            context,
                                          ).colorScheme.onSurface,
                                  ),
                                  const SizedBox(width: 6),
                                  Text(
                                    'Yêu cầu PIN',
                                    style: TextStyle(
                                      fontSize: 13,
                                      fontWeight: FontWeight.w600,
                                      color: protected
                                          ? Theme.of(
                                              context,
                                            ).colorScheme.primary
                                          : Theme.of(
                                              context,
                                            ).colorScheme.onSurface,
                                    ),
                                  ),
                                ],
                              ),
                            ),
                            ),
                          ),
                          ],
                        ),
                        ),
                      ],
                    ),
                    ),
                    if (protected) ...[
                      const SizedBox(height: 12),
                      _fieldLabel(
                        'PIN',
                        TextFormField(
                          controller: roomPin,
                          obscureText: true,
                          maxLength: 6,
                          keyboardType: TextInputType.number,
                          inputFormatters: [
                            FilteringTextInputFormatter.digitsOnly,
                          ],
                          decoration: const InputDecoration(
                            hintText: 'PIN gồm 4–6 chữ số',
                            counterText: '',
                          ),
                          validator: (v) =>
                              RegExp(r'^\d{4,6}$').hasMatch(v ?? '')
                              ? null
                              : 'PIN phải gồm 4–6 chữ số.',
                        ),
                      ),
                    ],
                    const SizedBox(height: 16),
                    _TypePicker(type, (v) => update(() => type = v)),
                    const SizedBox(height: 14),
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            'Mã phòng được máy chủ tạo tự động.',
                            style: TextStyle(
                              fontSize: 12,
                              color: _muted(context),
                            ),
                          ),
                        ),
                        const SizedBox(width: 10),
                        OutlinedButton(
                          style: OutlinedButton.styleFrom(
                            minimumSize: const Size(0, 40),
                            padding: const EdgeInsets.symmetric(horizontal: 14),
                            shape: const StadiumBorder(),
                          ),
                          onPressed: () => Navigator.pop(context),
                          child: const Text('Hủy'),
                        ),
                        const SizedBox(width: 8),
                        FilledButton(
                          style: FilledButton.styleFrom(
                            minimumSize: const Size(0, 40),
                            padding: const EdgeInsets.symmetric(horizontal: 16),
                            shape: const StadiumBorder(),
                          ),
                          onPressed: () {
                            if (_validateForm(form)) Navigator.pop(context, true);
                          },
                          child: const Text('Tạo phòng'),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ),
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
          capacity,
          roomType: type.code,
          emails: invitees,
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

  Widget _roomOptions(JsonMap r) => PopupMenuButton<String>(
    tooltip: 'Tùy chọn phòng',
    icon: const Icon(Icons.more_horiz_rounded),
    position: PopupMenuPosition.under,
    onSelected: (action) async {
      if (action == 'copy') {
        await Clipboard.setData(ClipboardData(text: r['code']));
        if (mounted) {
          app.success('Đã sao chép mã phòng.');
        }
      } else {
        final remove = await _glass<bool>(
          context: context,
          builder: (ctx) => AlertDialog(
            title: const Text('Xóa khỏi lịch sử?'),
            content: Text(
              "Xóa các lần tham gia ${r['name']} trên trình duyệt này. Phòng của bạn vẫn có thể xuất hiện trong danh sách.",
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(ctx, false),
                child: const Text('Hủy'),
              ),
              FilledButton(
                onPressed: () => Navigator.pop(ctx, true),
                child: const Text('Xóa'),
              ),
            ],
          ),
        );
        if (mounted && remove == true) {
          app.forgetMeeting(r['code']);
        }
      }
    },
    itemBuilder: (_) => [
      const PopupMenuItem(value: 'copy', child: Text('Sao chép mã phòng')),
      if (r['startedAt'] != null)
        const PopupMenuItem(value: 'remove', child: Text('Xóa khỏi lịch sử')),
    ],
  );

  Widget? _historyAction(JsonMap item, {required bool compact}) {
    final room = app.catalog
        .where((r) => r['code'] == item['code'])
        .firstOrNull;
    if (room != null) {
      return _owned(room) && _closed(room)
          ? _reopenButton(room, compact: compact)
          : null;
    }
    if (item['host'] != true || item['code'] is! String) return null;
    return _reopenButton(item, compact: compact);
  }

  Widget _history() {
    final compact = MediaQuery.sizeOf(context).width < 600;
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
                leading: compact
                    ? null
                    : const Icon(Icons.video_call_outlined, color: _accent),
                title: Text(item['name'] as String? ?? ''),
                trailing: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    ?_historyAction(item, compact: compact),
                    _roomOptions(item),
                  ],
                ),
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
                final clear = await _glass<bool>(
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

  String get libraryKey => "video-library-${app.user?['id']}";
  List<JsonMap> get library {
    try {
      return (jsonDecode(readPreference(libraryKey) ?? '[]') as List)
          .whereType<JsonMap>()
          .toList();
    } catch (_) {
      return [];
    }
  }

  final sessionFiles = <String, PickedFile>{};
  String filterVideo = '';
  DateTime? recordedDay;
  Future<void> chooseVideo() async {
    final key = libraryKey;
    final file = await pickFile(9007199254740991, accept: 'video/*');
    if (!mounted || file == null || key != libraryKey) return;
    if (!file.mimeType.startsWith('video/')) {
      app.warning('Hãy chọn tệp video.');
      return;
    }
    final id = '${file.name}:${file.size}';
    final rows = library..removeWhere((r) => r['key'] == id);
    rows.insert(0, {
      'key': id,
      'name': file.name,
      'size': file.size,
      'added': DateTime.now().toIso8601String(),
    });
    writePreference(key, jsonEncode(rows.take(100).toList()));
    setState(() {
      sessionFiles[id] = file;
      recordedDay = null;
    });
    await playVideo(file);
  }

  Future<void> playVideo(PickedFile file) => showDialog<void>(
    context: context,
    builder: (ctx) => Dialog(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 960),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            ListTile(
              title: Text(
                file.name,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
              trailing: IconButton(
                tooltip: 'Đóng video',
                icon: const Icon(Icons.close),
                onPressed: () => Navigator.pop(ctx),
              ),
            ),
            Flexible(
              child: AspectRatio(aspectRatio: 16 / 9, child: localVideo(file)),
            ),
          ],
        ),
      ),
    ),
  );
  Widget _videos() {
    final rows = library
        .where(
          (r) =>
              fold(r['name']).contains(fold(filterVideo)) &&
              (recordedDay == null ||
                  DateUtils.isSameDay(
                    recordedDay,
                    DateTime.tryParse(r['added']),
                  )),
        )
        .toList();
    return _page(
      title: 'Bản ghi',
      subtitle: 'Video cục bộ · Chọn lại tệp sau khi tải lại trang. Video không được tải lên máy chủ.',
      children: [
        Wrap(
          spacing: 12,
          runSpacing: 8,
          children: [
            SizedBox(
              width: 280,
              child: TextField(
                decoration: const InputDecoration(
                  prefixIcon: Icon(Icons.search),
                  hintText: 'Tìm video',
                ),
                controller: videoSearch,
                onChanged: (v) => setState(() => filterVideo = v),
              ),
            ),
            OutlinedButton.icon(
              icon: const Icon(Icons.calendar_today_outlined),
              label: Text(
                recordedDay == null
                    ? 'Ngày thêm'
                    : '${recordedDay!.day}/${recordedDay!.month} ×',
              ),
              onPressed: () async {
                final day = recordedDay != null
                    ? null
                    : await showDatePicker(
                        context: context,
                        firstDate: DateTime(2000),
                        lastDate: DateTime.now(),
                        initialDate: DateTime.now(),
                      );
                if (mounted) setState(() => recordedDay = day);
              },
            ),
            FilledButton.icon(
              onPressed: chooseVideo,
              icon: const Icon(Icons.video_file_outlined),
              label: const Text('Mở tệp video'),
            ),
          ],
        ),
        const SizedBox(height: 24),
        if (rows.isEmpty)
          _empty(
            Icons.video_library_outlined,
            'Chưa có video phù hợp',
            'Mở tệp đã ghi trên thiết bị để xem lại.',
          ),
        Wrap(
          spacing: 16,
          runSpacing: 16,
          children: [
            for (final r in rows)
              SizedBox(
                width: 310,
                child: Card(
                  clipBehavior: Clip.antiAlias,
                  child: Column(
                    children: [
                      AspectRatio(
                        aspectRatio: 16 / 9,
                        child: sessionFiles[r['key']] == null
                            ? ColoredBox(
                                color: _ink,
                                child: Center(
                                  child: TextButton.icon(
                                    icon: const Icon(
                                      Icons.folder_open,
                                      color: _lime,
                                    ),
                                    label: const Text(
                                      'Chọn lại tệp',
                                      style: TextStyle(color: _lime),
                                    ),
                                    onPressed: chooseVideo,
                                  ),
                                ),
                              )
                            : localVideo(sessionFiles[r['key']]!),
                      ),
                      ListTile(
                        title: Text(r['name'], overflow: TextOverflow.ellipsis),
                        subtitle: Text(
                          "${r['added'].split('T').first} · ${(r['size'] / 1048576).toStringAsFixed(1)} MiB",
                        ),
                        trailing: IconButton(
                          tooltip: 'Xóa khỏi thư viện',
                          icon: const Icon(Icons.delete_outline),
                          onPressed: () async {
                            if (await _glass<bool>(
                                      context: context,
                                      builder: (ctx) => AlertDialog(
                                        title: const Text('Xóa khỏi thư viện?'),
                                        content: const Text(
                                          'Tệp gốc vẫn ở trên thiết bị.',
                                        ),
                                        actions: [
                                          TextButton(
                                            onPressed: () => Navigator.pop(ctx),
                                            child: const Text('Hủy'),
                                          ),
                                          FilledButton(
                                            onPressed: () =>
                                                Navigator.pop(ctx, true),
                                            child: const Text('Xóa'),
                                          ),
                                        ],
                                      ),
                                    ) ==
                                    true &&
                                mounted) {
                              writePreference(
                                libraryKey,
                                jsonEncode(
                                  library
                                    ..removeWhere((v) => v['key'] == r['key']),
                                ),
                              );
                              setState(() => sessionFiles.remove(r['key']));
                            }
                          },
                        ),
                      ),
                    ],
                  ),
                ),
              ),
          ],
        ),
      ],
    );
  }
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
                      const SizedBox(height: 14),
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
                            const SizedBox(height: 14),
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
                  const SizedBox(height: 14),
                  const Text(
                    'Đã rời phòng',
                    style: TextStyle(fontSize: 26, fontWeight: FontWeight.w700),
                    textAlign: TextAlign.center,
                  ),
                  const SizedBox(height: 14),
                  Text(
                    'Cảm ơn bạn đã dành thời gian kết nối.',
                    style: TextStyle(color: _muted(context)),
                    textAlign: TextAlign.center,
                  ),
                  const SizedBox(height: 14),
                  Text(
                    meeting['name'] as String? ?? '',
                    style: const TextStyle(fontWeight: FontWeight.w700),
                    textAlign: TextAlign.center,
                  ),
                  const SizedBox(height: 14),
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
                  const SizedBox(height: 14),
                  FilledButton(
                    onPressed: app.dismissEnded,
                    child: const Text('Quay lại sảnh'),
                  ),
                  const SizedBox(height: 14),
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

class _RecentRoomsDialog extends StatefulWidget {
  final AppController app;
  final List<JsonMap> Function() rooms;
  final String Function(String) fold;
  const _RecentRoomsDialog({
    required this.app,
    required this.rooms,
    required this.fold,
  });
  @override
  State<_RecentRoomsDialog> createState() => _RecentRoomsDialogState();
}

class _RecentRoomsDialogState extends State<_RecentRoomsDialog> {
  final search = TextEditingController();
  @override
  void dispose() {
    search.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: widget.app,
    builder: (context, _) {
      final app = widget.app;
      final scheme = Theme.of(context).colorScheme;
      final query = widget.fold(search.text.trim());
      final all = widget.rooms();
      final rooms = all
          .where(
            (r) => widget.fold("${r['name']} ${r['code']}").contains(query),
          )
          .toList();
      final connected = app.signal.connected && !app.recovering;
      return Dialog(
        insetPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 24),
        clipBehavior: Clip.antiAlias,
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 820, maxHeight: 720),
          child: Padding(
            padding: const EdgeInsets.all(22),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(
                  children: [
                    const Expanded(
                      child: Text(
                        'Phòng gần đây',
                        style: TextStyle(
                          fontSize: 23,
                          fontWeight: FontWeight.w800,
                        ),
                      ),
                    ),
                    IconButton(
                      tooltip: 'Đóng danh sách phòng',
                      onPressed: () => Navigator.pop(context),
                      icon: const Icon(Icons.close_rounded),
                    ),
                  ],
                ),
                Text(
                  '${all.length} phòng',
                  style: TextStyle(
                    color: scheme.onSurfaceVariant,
                    fontSize: 13,
                  ),
                ),
                const SizedBox(height: 18),
                Row(
                  children: [
                    Expanded(
                      child: TextField(
                        key: const ValueKey('recent-dialog-search'),
                        controller: search,
                        onChanged: (_) => setState(() {}),
                        decoration: InputDecoration(
                          hintText: 'Tìm tên hoặc mã phòng',
                          prefixIcon: const Icon(Icons.search_rounded),
                          suffixIcon: search.text.isEmpty
                              ? null
                              : IconButton(
                                  tooltip: 'Xóa tìm kiếm',
                                  onPressed: () => setState(search.clear),
                                  icon: const Icon(Icons.close_rounded),
                                ),
                        ),
                      ),
                    ),
                    const SizedBox(width: 10),
                    IconButton.outlined(
                      tooltip: 'Làm mới danh sách phòng',
                      onPressed:
                          app.busy || app.catalogLoading || app.recovering
                          ? null
                          : () => app.perform(
                              connected ? app.watchCatalog : app.connect,
                            ),
                      icon: const Icon(Icons.refresh_rounded),
                    ),
                  ],
                ),
                if (app.catalogLoading)
                  const Padding(
                    padding: EdgeInsets.only(top: 12),
                    child: LinearProgressIndicator(),
                  ),
                if (app.catalogFailed || !connected)
                  Padding(
                    padding: const EdgeInsets.only(top: 12),
                    child: Text(
                      connected
                          ? 'Không tải được trạng thái phòng. Bấm làm mới để thử lại.'
                          : 'Đang hiển thị phòng đã lưu. Kết nối lại để cập nhật trạng thái.',
                      style: TextStyle(
                        color: scheme.onSurfaceVariant,
                        fontSize: 13,
                      ),
                    ),
                  ),
                const SizedBox(height: 16),
                Expanded(
                  child: rooms.isEmpty
                      ? Center(
                          child: Text(
                            query.isEmpty
                                ? 'Chưa có phòng gần đây'
                                : 'Không tìm thấy phòng phù hợp',
                            textAlign: TextAlign.center,
                          ),
                        )
                      : ListView.separated(
                          key: const ValueKey('recent-dialog-list'),
                          itemCount: rooms.length,
                          separatorBuilder: (_, _) =>
                              const SizedBox(height: 10),
                          itemBuilder: (context, index) {
                            final room = rooms[index];
                            final type = _RoomType.of(app, room);
                            final closed =
                                room['status'] == 'CLOSED' ||
                                room['status'] == 'DA_DONG';
                            final live = room['known'] == true && !closed;
                            final canOpen =
                                connected &&
                                !app.busy &&
                                !app.cleaningRooms.contains(room['id']) &&
                                (live ||
                                    closed &&
                                        room['hostId'] == app.user?['id']);
                            return Material(
                              color: scheme.surface.withValues(alpha: .36),
                              shape: RoundedRectangleBorder(
                                borderRadius: BorderRadius.circular(16),
                                side: BorderSide(
                                  color: live
                                      ? scheme.primary.withValues(alpha: .4)
                                      : _line(context),
                                ),
                              ),
                              child: Padding(
                                padding: const EdgeInsets.all(14),
                                child: Row(
                                  crossAxisAlignment: CrossAxisAlignment.center,
                                  children: [
                                    Container(
                                      width: 40,
                                      height: 40,
                                      decoration: BoxDecoration(
                                        color: type.color.withValues(
                                          alpha: .13,
                                        ),
                                        borderRadius: BorderRadius.circular(12),
                                      ),
                                      child: Icon(
                                        type.icon,
                                        color: type.color,
                                        size: 22,
                                      ),
                                    ),
                                    const SizedBox(width: 12),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment:
                                            CrossAxisAlignment.start,
                                        children: [
                                          Text(
                                            room['name'] as String? ?? '',
                                            maxLines: 2,
                                            overflow: TextOverflow.ellipsis,
                                            style: const TextStyle(
                                              fontWeight: FontWeight.w700,
                                            ),
                                          ),
                                          const SizedBox(height: 5),
                                          Text(
                                            live
                                                ? 'Đang diễn ra · ${room['people'] ?? 0} người'
                                                : closed
                                                ? 'Đã kết thúc'
                                                : 'Chưa xác định trạng thái',
                                            style: TextStyle(
                                              fontSize: 12,
                                              color: live
                                                  ? scheme.primary
                                                  : scheme.onSurfaceVariant,
                                            ),
                                          ),
                                        ],
                                      ),
                                    ),
                                    const SizedBox(width: 8),
                                    IconButton.filledTonal(
                                      tooltip: live ? 'Tham gia' : 'Mở lại',
                                      onPressed: canOpen
                                          ? () => Navigator.pop(context, room)
                                          : null,
                                      icon: const Icon(
                                        Icons.arrow_forward_rounded,
                                        size: 21,
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            );
                          },
                        ),
                ),
              ],
            ),
          ),
        ),
      );
    },
  );
}
