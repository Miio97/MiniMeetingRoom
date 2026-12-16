part of 'meeting_app.dart';

class _Workspace extends StatefulWidget {
  final AppController app;
  const _Workspace({required this.app});
  @override
  State<_Workspace> createState() => _WorkspaceState();
}

class _WorkspaceState extends State<_Workspace> {
  int page = 0, settingsTab = 0;
  bool collapsed = false;
  final code = TextEditingController(),
      pin = TextEditingController(),
      search = TextEditingController();
  AppController get app => widget.app;
  @override
  void dispose() {
    code.dispose();
    pin.dispose();
    search.dispose();
    super.dispose();
  }

  void _account() => showDialog<void>(
    context: context,
    builder: (_) => _AccountDialog(app: app),
  );
  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, c) {
      final mobile = c.maxWidth < 600;
      final content = switch (page) {
        1 => _history(),
        2 => _settings(),
        3 => effectStudio(app.user!['id'].toString(), app.signal.effectCatalog),
        _ => _lobby(),
      };
      return Column(
        children: [
          if (mobile)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 12, 12, 4),
              child: Row(
                children: [
                  const _Brand(),
                  const Spacer(),
                  IconButton(
                    tooltip: 'Tài khoản',
                    onPressed: _account,
                    icon: const Icon(Icons.account_circle_outlined),
                  ),
                ],
              ),
            ),
          Expanded(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (!mobile) _sidebar(c.maxWidth < 1024),
                Expanded(
                  child: Column(
                    children: [
                      if (!mobile) _topbar(),
                      Expanded(child: content),
                    ],
                  ),
                ),
              ],
            ),
          ),
          if (mobile)
            NavigationBar(
              selectedIndex: const [0, 3, 1, 2].indexOf(page),
              onDestinationSelected: (i) => setState(() => page = const [0, 3, 1, 2][i]),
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
  Widget _topbar() => Container(
    height: 76,
    padding: const EdgeInsets.symmetric(horizontal: 36),
    decoration: BoxDecoration(
      color: Theme.of(context).colorScheme.surface,
      border: Border(bottom: BorderSide(color: _line(context))),
    ),
    child: Row(
      children: [
        Text(
          'Không gian làm việc',
          style: TextStyle(color: _muted(context), fontSize: 12),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12),
          child: Icon(Icons.chevron_right, size: 15, color: _muted(context)),
        ),
        Text(
          ['Sảnh chính', 'Lịch sử', 'Cài đặt', 'Khám phá'][page],
          style: const TextStyle(fontSize: 12, fontWeight: FontWeight.w600),
        ),
        const Spacer(),
        IconButton(
          tooltip: app.darkMode ? 'Giao diện sáng' : 'Giao diện tối',
          onPressed: app.toggleTheme,
          icon: Icon(
            app.darkMode ? Icons.light_mode_outlined : Icons.dark_mode_outlined,
            size: 20,
          ),
        ),
        const SizedBox(width: 16),
        IconButton(
          tooltip: 'Tài khoản',
          onPressed: () => setState(() {
            page = 2;
            settingsTab = 1;
          }),
          icon: CircleAvatar(
            radius: 17,
            backgroundColor: const Color(0xffe6eddf),
            child: Text(
              _initials(app.user?['displayName'] as String? ?? ''),
              style: const TextStyle(
                color: _accent,
                fontSize: 11,
                fontWeight: FontWeight.w700,
              ),
            ),
          ),
        ),
      ],
    ),
  );

  Widget _sidebar(bool rail) => AnimatedContainer(
    duration: const Duration(milliseconds: 180),
    width: collapsed || rail ? 80 : 244,
    color: _ink,
    padding: const EdgeInsets.fromLTRB(16, 28, 16, 20),
    child: LayoutBuilder(
      builder: (context, bounds) {
        final compact = bounds.maxWidth < 180;
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (!compact)
              const Padding(
                padding: EdgeInsets.only(left: 4),
                child: _Brand(light: true),
              )
            else
              const Icon(Icons.videocam_rounded, color: _lime, size: 30),
            const SizedBox(height: 32),
            if (!compact)
              const Padding(
                padding: EdgeInsets.only(left: 14, bottom: 14),
                child: Text(
                  'KHÔNG GIAN CỦA BẠN',
                  style: TextStyle(
                    color: Color(0xff8fa99a),
                    fontSize: 9,
                    letterSpacing: 1.6,
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ),
            for (final item in [
              (0, Icons.grid_view_rounded, 'Sảnh chính'),
              (3, Icons.explore_outlined, 'Khám phá'),
              (1, Icons.history_rounded, 'Lịch sử'),
              (2, Icons.tune_rounded, 'Cài đặt'),
            ])
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Tooltip(
                  message: compact ? item.$3 : '',
                  child: TextButton(
                    onPressed: () => setState(() => page = item.$1),
                    style: TextButton.styleFrom(
                      minimumSize: const Size(44, 48),
                      padding: EdgeInsets.symmetric(
                        horizontal: compact ? 0 : 14,
                      ),
                      backgroundColor: page == item.$1
                          ? _lime
                          : Colors.transparent,
                      foregroundColor: page == item.$1
                          ? _ink
                          : const Color(0xffc0cfc5),
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(10),
                      ),
                    ),
                    child: Row(
                      mainAxisAlignment: compact
                          ? MainAxisAlignment.center
                          : MainAxisAlignment.start,
                      children: [
                        Icon(item.$2, size: 20),
                        if (!compact) ...[
                          const SizedBox(width: 12),
                          Text(
                            item.$3,
                            style: TextStyle(
                              fontSize: 13,
                              fontWeight: page == item.$1
                                  ? FontWeight.w700
                                  : FontWeight.w500,
                            ),
                          ),
                        ],
                      ],
                    ),
                  ),
                ),
              ),
            const Spacer(),
            if (!compact && MediaQuery.sizeOf(context).height > 720) ...[
              Container(
                padding: const EdgeInsets.all(18),
                decoration: BoxDecoration(
                  color: const Color(0xff263f33),
                  borderRadius: BorderRadius.circular(14),
                ),
                child: const Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Icon(Icons.auto_awesome_outlined, color: _lime, size: 22),
                    SizedBox(height: 14),
                    Text(
                      'Ý tưởng hay bắt đầu\ntừ một cuộc trò chuyện.',
                      style: TextStyle(
                        color: Colors.white,
                        fontSize: 13,
                        height: 1.7,
                      ),
                    ),
                    SizedBox(height: 8),
                    Text(
                      'Hẹn cả nhóm ở đây nhé.',
                      style: TextStyle(color: Color(0xffa8bfae), fontSize: 11),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 24),
            ],
            if (!rail)
              Align(
                alignment: compact ? Alignment.center : Alignment.centerRight,
                child: IconButton(
                  tooltip: collapsed
                      ? 'Mở thanh điều hướng'
                      : 'Thu gọn thanh điều hướng',
                  onPressed: () => setState(() => collapsed = !collapsed),
                  icon: Icon(
                    collapsed
                        ? Icons.keyboard_double_arrow_right
                        : Icons.keyboard_double_arrow_left,
                    color: const Color(0xffa8bfae),
                    size: 18,
                  ),
                ),
              ),
            const Divider(color: Color(0xff3b5143), height: 28),
            Row(
              children: [
                if (!compact) ...[
                  Expanded(
                    child: TextButton(
                      onPressed: () => setState(() {
                        page = 2;
                        settingsTab = 1;
                      }),
                      style: TextButton.styleFrom(
                        padding: const EdgeInsets.all(4),
                        foregroundColor: Colors.white,
                      ),
                      child: Row(
                        children: [
                          CircleAvatar(
                            radius: 17,
                            backgroundColor: const Color(0xffd2ddbf),
                            child: Text(
                              _initials(
                                app.user?['displayName'] as String? ?? '',
                              ),
                              style: const TextStyle(
                                color: _ink,
                                fontSize: 11,
                                fontWeight: FontWeight.w700,
                              ),
                            ),
                          ),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  app.user?['displayName'] as String? ?? '',
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(
                                    fontSize: 12,
                                    fontWeight: FontWeight.w600,
                                  ),
                                ),
                                Text(
                                  '@${app.user?['username'] ?? ''}',
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(
                                    fontSize: 10,
                                    color: Color(0xffa8bfae),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ],
                IconButton(
                  tooltip: 'Đăng xuất',
                  onPressed: app.busy ? null : () => app.perform(app.logout),
                  icon: const Icon(
                    Icons.logout_rounded,
                    size: 18,
                    color: Color(0xffa8bfae),
                  ),
                ),
              ],
            ),
          ],
        );
      },
    ),
  );
  Widget _page({
    required String title,
    required String subtitle,
    required List<Widget> children,
    String? eyebrow,
    Widget? trailing,
  }) => SingleChildScrollView(
    padding: EdgeInsets.all(MediaQuery.sizeOf(context).width < 600 ? 20 : 36),
    child: Align(
      alignment: Alignment.topCenter,
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 1280),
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
                        style: const TextStyle(
                          fontSize: 32,
                          letterSpacing: -1,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      const SizedBox(height: 8),
                      Text(subtitle, style: TextStyle(color: _muted(context))),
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
            const SizedBox(height: 28),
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
    final now = DateTime.now().toUtc().add(const Duration(hours: 7));
    const weekdays = [
      'Thứ Hai',
      'Thứ Ba',
      'Thứ Tư',
      'Thứ Năm',
      'Thứ Sáu',
      'Thứ Bảy',
      'Chủ Nhật',
    ];
    return _page(
      title: 'Xin chào, $name',
      subtitle: 'Hôm nay bạn muốn kết nối với ai?',
      eyebrow: '${weekdays[now.weekday - 1]}, ${now.day} thg ${now.month}',
      trailing: _Status(
        connected: app.signal.connected,
        recovering: app.recovering,
      ),
      children: [
        Align(
          alignment: Alignment.centerLeft,
          child: TextButton.icon(
            icon: const Icon(Icons.calendar_month),
            label: const Text('Lịch hẹn'),
            onPressed: () => showDialog<void>(
              context: context,
              builder: (_) => _ScheduleDialog(app: app),
            ),
          ),
        ),
        LayoutBuilder(
          builder: (context, c) {
            final create = Container(
              padding: const EdgeInsets.all(28),
              decoration: BoxDecoration(
                color: _ink,
                borderRadius: BorderRadius.circular(20),
              ),
              child: Row(
                children: [
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Row(
                          children: [
                            Icon(Icons.circle, size: 6, color: _lime),
                            SizedBox(width: 8),
                            Text(
                              'GẶP NHAU. LÀM NÊN ĐIỀU HAY.',
                              style: TextStyle(
                                color: _lime,
                                fontSize: 9,
                                letterSpacing: 1.1,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ],
                        ),
                        const SizedBox(height: 20),
                        const Text(
                          'Cuộc họp nhỏ.\nKết nối lớn.',
                          style: TextStyle(
                            color: Colors.white,
                            fontSize: 32,
                            height: 1.3,
                            letterSpacing: -1,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 14),
                        const Text(
                          'Một không gian riêng cho nhóm.\nMột điểm khởi đầu cho ý tưởng mới.',
                          style: TextStyle(
                            color: Color(0xffbfd0c5),
                            fontSize: 12,
                            height: 1.8,
                          ),
                        ),
                        const SizedBox(height: 24),
                        FilledButton.icon(
                          onPressed: app.busy || !app.signal.connected
                              ? null
                              : _createRoom,
                          style: FilledButton.styleFrom(
                            backgroundColor: _lime,
                            foregroundColor: _ink,
                            disabledBackgroundColor: const Color(0xff38513f),
                            disabledForegroundColor: const Color(0xff9caf9e),
                          ),
                          icon: const Icon(Icons.add_rounded, size: 19),
                          label: const Text('Tạo phòng mới'),
                        ),
                      ],
                    ),
                  ),
                  if (c.maxWidth > 1060 ||
                      (c.maxWidth >= 560 && c.maxWidth < 760)) ...[
                    const SizedBox(width: 20),
                    SizedBox(
                      width: c.maxWidth < 760 ? 220 : 250,
                      child: const _MeetingIllustration(),
                    ),
                  ],
                ],
              ),
            );
            final join = Container(
              padding: const EdgeInsets.all(28),
              decoration: BoxDecoration(
                color: Theme.of(context).colorScheme.surface,
                border: Border.all(color: _line(context)),
                borderRadius: BorderRadius.circular(20),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Row(
                    children: [
                      Container(
                        padding: const EdgeInsets.all(10),
                        decoration: BoxDecoration(
                          color: _elevated(context),
                          borderRadius: BorderRadius.circular(12),
                        ),
                        child: Icon(
                          Icons.login_rounded,
                          size: 22,
                          color: Theme.of(context).colorScheme.primary,
                        ),
                      ),
                      const SizedBox(width: 12),
                      const Expanded(
                        child: Text(
                          'Tham gia phòng',
                          style: TextStyle(
                            fontSize: 20,
                            fontWeight: FontWeight.w700,
                            letterSpacing: -.5,
                          ),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 14),
                  Text(
                    'Có lời mời? Nhập mã và gặp cả nhóm.',
                    style: TextStyle(color: _muted(context), fontSize: 12),
                  ),
                  const SizedBox(height: 22),
                  Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Expanded(
                        flex: 3,
                        child: _fieldLabel(
                          'Mã phòng',
                          TextField(
                            controller: code,
                            textCapitalization: TextCapitalization.characters,
                            decoration: const InputDecoration(
                              hintText: 'MMR-XXXXXXXX',
                            ),
                            onSubmitted: (_) => _prepare(),
                          ),
                        ),
                      ),
                      const SizedBox(width: 12),
                      Expanded(
                        flex: 2,
                        child: _fieldLabel(
                          'PIN',
                          TextField(
                            controller: pin,
                            obscureText: true,
                            keyboardType: TextInputType.number,
                            decoration: const InputDecoration(
                              hintText: '4–6 số',
                            ),
                            onSubmitted: (_) => _prepare(),
                          ),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 22),
                  FilledButton(
                    onPressed: app.busy || !app.signal.connected
                        ? null
                        : _prepare,
                    child: const Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        Text('Tham gia'),
                        SizedBox(width: 10),
                        Icon(Icons.arrow_forward_rounded, size: 18),
                      ],
                    ),
                  ),
                ],
              ),
            );
            return c.maxWidth >= 760
                ? Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Expanded(child: create),
                      const SizedBox(width: 22),
                      SizedBox(width: 370, child: join),
                    ],
                  )
                : Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [create, const SizedBox(height: 20), join],
                  );
          },
        ),
        const SizedBox(height: 24),
        Row(
          children: [
            const Expanded(
              child: Text(
                'Không gian đang mở',
                style: TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
              ),
            ),
            TextButton(
              onPressed: () => setState(() => page = 1),
              child: const Text('Lịch sử'),
            ),
            OutlinedButton(
              onPressed: app.busy || !app.signal.connected
                  ? null
                  : () => app.perform(app.watchCatalog),
              child: const Tooltip(
                message: 'Làm mới danh sách phòng',
                child: Icon(Icons.refresh_rounded, size: 18),
              ),
            ),
          ],
        ),
        const SizedBox(height: 24),
        if (!app.signal.connected)
          OutlinedButton.icon(
            onPressed: app.busy || app.recovering
                ? null
                : () => app.perform(app.connect),
            icon: const Icon(Icons.refresh),
            label: const Text('Kết nối lại'),
          ),
        if (app.catalog.isEmpty)
          _empty(
            Icons.meeting_room_outlined,
            'Chưa có phòng nào',
            'Tạo phòng đầu tiên hoặc nhập mã để tham gia.',
          ),
        for (final room in app.catalog)
          Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: _roomRow(room),
          ),
        const SizedBox(height: 32),
        LayoutBuilder(
          builder: (context, c) {
            final links = [
              _workspaceLink(
                Icons.tune_rounded,
                'Sẵn sàng trước giờ họp',
                'Kiểm tra camera, micro và loa của bạn.',
                () => setState(() {
                  page = 2;
                  settingsTab = 0;
                }),
              ),
              _workspaceLink(
                Icons.history_rounded,
                'Tiếp nối những ý tưởng',
                'Xem lại các cuộc họp bạn đã tham gia.',
                () => setState(() => page = 1),
              ),
            ];
            return c.maxWidth >= 680
                ? Row(
                    children: [
                      Expanded(child: links[0]),
                      const SizedBox(width: 20),
                      Expanded(child: links[1]),
                    ],
                  )
                : Column(
                    children: [links[0], const SizedBox(height: 12), links[1]],
                  );
          },
        ),
      ],
    );
  }

  Widget _workspaceLink(
    IconData icon,
    String title,
    String subtitle,
    VoidCallback onTap,
  ) => Material(
    color: Colors.transparent,
    child: InkWell(
      borderRadius: BorderRadius.circular(14),
      onTap: onTap,
      child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 20, horizontal: 12),
        child: Row(
          children: [
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: _elevated(context),
                borderRadius: BorderRadius.circular(12),
              ),
              child: Icon(icon, size: 22, color: _muted(context)),
            ),
            const SizedBox(width: 14),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    style: const TextStyle(
                      fontSize: 13,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  const SizedBox(height: 5),
                  Text(
                    subtitle,
                    style: TextStyle(fontSize: 11, color: _muted(context)),
                  ),
                ],
              ),
            ),
            const SizedBox(width: 8),
            Icon(Icons.arrow_outward_rounded, size: 18, color: _muted(context)),
          ],
        ),
      ),
    ),
  );

  Widget _roomRow(JsonMap room) {
    final closed = room['status'] == 'CLOSED' || room['status'] == 'DA_DONG';
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 20),
      decoration: BoxDecoration(
        color: Theme.of(context).colorScheme.surface,
        border: Border.all(color: _line(context)),
        borderRadius: BorderRadius.circular(12),
      ),
      child: Row(
        children: [
          CircleAvatar(
            radius: 20,
            backgroundColor: const Color(0xffe6eddf),
            foregroundColor: _accent,
            child: Text(
              _initials(room['name'] as String? ?? ''),
              style: const TextStyle(fontSize: 12),
            ),
          ),
          const SizedBox(width: 14),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Wrap(
                  spacing: 8,
                  crossAxisAlignment: WrapCrossAlignment.center,
                  children: [
                    Text(
                      room['name'] as String? ?? '',
                      style: const TextStyle(
                        fontSize: 14.5,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                    Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 8,
                        vertical: 4,
                      ),
                      decoration: BoxDecoration(
                        color: closed
                            ? _elevated(context)
                            : _teal.withValues(alpha: .1),
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Text(
                        closed
                            ? 'Đã kết thúc'
                            : room['locked'] == true
                            ? 'Đang khóa'
                            : 'Đang diễn ra',
                        style: TextStyle(
                          fontSize: 12,
                          color: closed
                              ? _muted(context)
                              : Theme.of(context).colorScheme.primary,
                        ),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 6),
                Text(
                  '${room['code']} · ${room['people']}/${room['capacity']} người',
                  style: TextStyle(fontSize: 12.5, color: _muted(context)),
                ),
              ],
            ),
          ),
          const SizedBox(width: 12),
          if (!closed)
            FilledButton(
              onPressed: app.busy || !app.signal.connected
                  ? null
                  : () {
                      code.text = room['code'] as String;
                      pin.clear();
                      _prepare();
                    },
              child: const Text('Tham gia'),
            ),
        ],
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
    final accepted = await showDialog<bool>(
      context: context,
      builder: (context) => StatefulBuilder(
        builder: (context, update) => AlertDialog(
          backgroundColor: Theme.of(context).scaffoldBackgroundColor,
          title: const Text(
            'Một không gian cho những ý tưởng mới',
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
                            : null,
                      ),
                    ),
                    const SizedBox(height: 16),
                    _fieldLabel(
                      'PIN',
                      TextFormField(
                        controller: roomPin,
                        obscureText: true,
                        keyboardType: TextInputType.number,
                        decoration: const InputDecoration(
                          hintText: 'PIN gồm 4–6 chữ số',
                        ),
                        validator: (v) => RegExp(r'^\d{4,6}$').hasMatch(v ?? '')
                            ? null
                            : 'PIN phải gồm 4–6 chữ số.',
                      ),
                    ),
                    const SizedBox(height: 16),
                    _fieldLabel(
                      'Số người tối đa (bao gồm chủ phòng)',
                      DropdownButtonFormField<int>(
                        initialValue: capacity,
                        style: Theme.of(context).textTheme.bodyMedium,
                        items: [
                          for (var i = 2; i <= app.signal.maxParticipants; i++)
                            DropdownMenuItem(value: i, child: Text('$i người')),
                        ],
                        onChanged: (v) => update(() => capacity = v!),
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
                if (form.currentState!.validate()) Navigator.pop(context, true);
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
    final roomName = name.text.trim(), secret = roomPin.text;
    // Wait until the dialog route has released its text fields.
    await Future<void>.delayed(const Duration(milliseconds: 250));
    name.dispose();
    roomPin.dispose();
    if (accepted == true) {
      app.startMic = false;
      app.startCamera = false;
      await app.perform(() => app.createRoom(roomName, secret, capacity));
    }
  }

  Future<void> _prepare() async {
    if (code.text.trim().isEmpty || pin.text.isEmpty) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('Nhập mã phòng và PIN để tiếp tục.')),
      );
      return;
    }
    final roomCode = code.text.trim().toUpperCase(), secret = pin.text;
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

  Widget _history() {
    final query = search.text.trim().toLowerCase();
    final entries = app.meetingHistory
        .where((r) => '${r['name']} ${r['code']}'.toLowerCase().contains(query))
        .toList();
    return _page(
      title: 'Lịch sử cuộc họp',
      subtitle: 'Những cuộc trò chuyện và kết nối của bạn. Lịch sử được lưu trên trình duyệt này.',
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
            'Chưa có cuộc họp',
            'Các cuộc họp bạn đã rời sẽ xuất hiện ở đây.',
          ),
        for (final item in entries)
          Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: Card(
              child: ListTile(
                contentPadding: const EdgeInsets.all(16),
                leading: const Icon(Icons.video_call_outlined, color: _accent),
                title: Text(item['name'] as String? ?? ''),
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
    subtitle: 'Thiết lập trải nghiệm họp theo cách của bạn.',
    children: [
      Row(
        children: [
          for (final tab in [(0, 'Thiết bị'), (1, 'Tài khoản')])
            Padding(
              padding: const EdgeInsets.only(right: 4),
              child: TextButton(
                onPressed: () => setState(() => settingsTab = tab.$1),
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
        Text(
          recovering
              ? 'Đang kết nối lại'
              : connected
              ? 'Sẵn sàng kết nối'
              : 'Chưa kết nối máy chủ',
          style: TextStyle(
            color: connected ? _teal : Colors.orange.shade800,
            fontSize: 12,
            fontWeight: FontWeight.w600,
          ),
        ),
      ],
    ),
  );
}

class _Prejoin extends StatefulWidget {
  final AppController app;
  final String code, pin;
  final JsonMap preview;
  const _Prejoin({
    required this.app,
    required this.code,
    required this.pin,
    required this.preview,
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
                      CircleAvatar(
                        radius: 48,
                        backgroundColor: _avatarColor(
                          widget.app.user?['displayName'] as String? ?? '',
                        ),
                        child: Text(
                          _initials(
                            widget.app.user?['displayName'] as String? ?? '',
                          ),
                          style: const TextStyle(
                            fontSize: 30,
                            color: Colors.white,
                          ),
                        ),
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
            label: Text(preview.microphone ? 'Tắt mic' : 'Bật mic'),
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
                              widget.app.startMic = preview.microphone;
                              widget.app.startCamera = preview.feed != null;
                              await preview.close();
                              if (!context.mounted) return;
                              Navigator.pop(context);
                              await widget.app.perform(
                                () => widget.app.joinRoom(
                                  widget.code,
                                  widget.pin,
                                ),
                              );
                            },
                      child: const Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text('Vào phòng họp'),
                          SizedBox(width: 10),
                          Icon(Icons.arrow_forward, size: 18),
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
