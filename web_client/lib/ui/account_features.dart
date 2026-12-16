part of 'meeting_app.dart';

Future<Uint8List?> _pickAvatar() async {
  try {
    final file = await pickFile(5 * 1024 * 1024);
    if (file == null) return null;
    if (!RegExp(r'\.(png|jpe?g)$', caseSensitive: false).hasMatch(file.name)) {
      throw const MeetingException('INVALID_AVATAR');
    }
    return await file.read(0, file.size);
  } catch (_) {
    throw const MeetingException('INVALID_AVATAR');
  }
}

Widget _portrait(AppController app, int? id, String name, double radius) {
  if (id != null && !app.avatars.containsKey(id)) {
    unawaited(app.loadAvatar(id));
  }
  final image = app.avatars[id];
  return CircleAvatar(
    radius: radius,
    backgroundColor: _avatarColor(name),
    foregroundColor: Colors.white,
    foregroundImage: image == null ? null : MemoryImage(image),
    child: Text(_initials(name), style: TextStyle(fontSize: radius * .7)),
  );
}

Widget _profileImage(AppController app) => Wrap(
  crossAxisAlignment: WrapCrossAlignment.center,
  spacing: 8,
  children: [
    _portrait(app, app.user?['id'], app.user?['displayName'] ?? '', 28),
    TextButton.icon(
      onPressed: app.busy
          ? null
          : () => app.perform(() async {
              final bytes = await _pickAvatar();
              if (bytes != null) await app.setAvatar(bytes);
            }),
      icon: const Icon(Icons.add_a_photo_outlined),
      label: const Text('Đổi ảnh đại diện'),
    ),
    if (app.avatars[app.user?['id']] != null)
      IconButton(
        tooltip: 'Xóa ảnh đại diện',
        onPressed: app.busy
            ? null
            : () => app.perform(() => app.setAvatar(null)),
        icon: const Icon(Icons.delete_outline),
      ),
  ],
);

Widget _inviteField(TextEditingController emails) => TextField(
  controller: emails,
  minLines: 1,
  maxLines: 3,
  maxLength: 8192,
  decoration: const InputDecoration(
    labelText: 'Mời qua email (tùy chọn)',
    counterText: '',
    helperText: 'Tối đa 100 email, cách bằng dấu phẩy hoặc xuống dòng.',
    helperMaxLines: 2,
  ),
);

Future<void> _inviteDialog(BuildContext context, AppController app) async {
  final emails = TextEditingController();
  final send = await showDialog<bool>(
    context: context,
    builder: (ctx) => AlertDialog(
      title: const Text('Mời thành viên'),
      content: SizedBox(width: 420, child: _inviteField(emails)),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(ctx),
          child: const Text('Hủy'),
        ),
        FilledButton(
          onPressed: () => Navigator.pop(ctx, true),
          child: const Text('Gửi lời mời'),
        ),
      ],
    ),
  );
  final text = emails.text.trim();
  await Future<void>.delayed(const Duration(milliseconds: 250));
  emails.dispose();
  if (send == true && text.isNotEmpty) {
    await app.perform(() => app.invite(text));
  }
}

Future<T?> _headerMenu<T>(
  BuildContext source,
  double width,
  WidgetBuilder builder,
) {
  final box = source.findRenderObject() as RenderBox;
  final anchor = box.localToGlobal(box.size.bottomRight(Offset.zero));
  return showGeneralDialog<T>(
    context: source,
    barrierDismissible: true,
    barrierLabel: 'Đóng',
    barrierColor: Colors.transparent,
    transitionDuration: MediaQuery.disableAnimationsOf(source)
        ? Duration.zero
        : const Duration(milliseconds: 160),
    transitionBuilder: (_, animation, _, child) => FadeTransition(
      opacity: animation,
      child: ScaleTransition(
        alignment: Alignment.topRight,
        scale: Tween(begin: .97, end: 1.0).animate(animation),
        child: child,
      ),
    ),
    pageBuilder: (context, _, _) => LayoutBuilder(
      builder: (context, constraints) {
        final screen = constraints.biggest;
        final theme = Theme.of(context);
        final solid = MediaQuery.highContrastOf(context);
        final dark = theme.brightness == Brightness.dark;
        final right = (screen.width - anchor.dx).clamp(
          8.0,
          math.max(8.0, screen.width - width - 8),
        );
        return SafeArea(
          minimum: EdgeInsets.fromLTRB(
            8,
            math.min(anchor.dy + 8, screen.height * .25),
            right.toDouble(),
            8,
          ),
          child: Align(
            alignment: Alignment.topRight,
            child: SizedBox(
              width: width,
              child: DecoratedBox(
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(20),
                  boxShadow: [
                    BoxShadow(
                      color: _ink.withValues(alpha: .17),
                      blurRadius: 22,
                      offset: const Offset(0, 6),
                    ),
                  ],
                ),
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(20),
                  child: BackdropFilter(
                    enabled: !solid,
                    filter: ui.ImageFilter.blur(sigmaX: 16, sigmaY: 16),
                    child: Material(
                      key: const ValueKey('header-menu'),
                      color: theme.colorScheme.surface.withValues(
                        alpha: solid ? 1 : (dark ? .78 : .68),
                      ),
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(20),
                        side: BorderSide(
                          color: Colors.white.withValues(
                            alpha: dark ? .24 : .8,
                          ),
                        ),
                      ),
                      child: Builder(builder: builder),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
      },
    ),
  );
}

Widget _bell(BuildContext context, AppController app) => Builder(
  builder: (context) => IconButton(
    tooltip: 'Thông báo (${app.unread} chưa đọc)',
    onPressed: () => _openInbox(context, app),
    icon: Badge.count(
      count: app.unread,
      isLabelVisible: app.unread > 0,
      child: const Icon(Icons.notifications_outlined),
    ),
  ),
);

Future<void> _openInbox(
  BuildContext context,
  AppController app, {
  bool manage = false,
}) async {
  unawaited(app.syncInbox());
  Widget inbox(BuildContext ctx) => ListenableBuilder(
    listenable: app,
    builder: (_, _) {
      final scheme = Theme.of(ctx).colorScheme;
      final dark = Theme.of(ctx).brightness == Brightness.dark;
      final title = Wrap(
        alignment: WrapAlignment.spaceBetween,
        crossAxisAlignment: WrapCrossAlignment.center,
        spacing: 8,
        children: [
          Text(
            manage ? 'Quản lý thông báo' : 'Thông báo',
            style: const TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
          ),
          TextButton(
            onPressed: app.unread == 0 || app.busy
                ? null
                : () => app.perform(() => app.updateInbox()),
            child: const Text('Đánh dấu đã đọc tất cả'),
          ),
        ],
      );
      final entries = ConstrainedBox(
        constraints: BoxConstraints.tightFor(width: manage ? 584 : 384)
            .copyWith(maxHeight: manage ? 420 : 340),
        child: ListView(
          shrinkWrap: true,
          children: [
            if (app.inboxFailed)
              TextButton(
                onPressed: app.syncInbox,
                child: const Text('Không thể tải. Thử lại'),
              )
            else if (app.inboxItems.isEmpty)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 32),
                child: Center(child: Text('Chưa có thông báo')),
              ),
            for (final item in app.inboxItems)
              Container(
                margin: const EdgeInsets.only(bottom: 8),
                decoration: BoxDecoration(
                  color: item['read'] == true
                      ? scheme.surface.withValues(alpha: dark ? 0.35 : 0.62)
                      : scheme.surface.withValues(alpha: dark ? 0.55 : 0.88),
                  borderRadius: BorderRadius.circular(14),
                  border: Border.all(
                    color: Colors.white.withValues(alpha: dark ? 0.16 : 0.72),
                  ),
                ),
                child: Material(
                  type: MaterialType.transparency,
                  borderRadius: BorderRadius.circular(14),
                  clipBehavior: Clip.antiAlias,
                  child: ListTile(
                    contentPadding: const EdgeInsets.symmetric(
                      horizontal: 12,
                      vertical: 4,
                    ),
                    leading: Icon(switch (item['kind']) {
                      'INVITATION' => Icons.mail_outline,
                      'SECURITY' => Icons.shield_outlined,
                      _ => Icons.event_outlined,
                    }, color: item['read'] == true ? _muted(ctx) : _accent),
                    title: Text(
                      item['detail'],
                      style: TextStyle(
                        fontSize: 13.5,
                        fontWeight: item['read'] == true
                            ? FontWeight.normal
                            : FontWeight.bold,
                      ),
                    ),
                    subtitle: Text(
                      '${DateTime.fromMillisecondsSinceEpoch(item['created']).toString().substring(0, 16)}${item['invitationId'] == null ? '' : ' · Xem trước'}',
                      style: TextStyle(fontSize: 12, color: _muted(ctx)),
                    ),
                    onTap: () {
                      if (item['read'] != true) {
                        unawaited(
                          app.perform(() => app.updateInbox(id: item['id'])),
                        );
                      }
                      if (item['invitationId'] != null) {
                        Navigator.pop(ctx, item);
                      }
                    },
                    trailing: manage
                        ? IconButton(
                            tooltip: 'Xóa thông báo',
                            icon: const Icon(Icons.delete_outline),
                            onPressed: () => app.perform(
                              () =>
                                  app.updateInbox(id: item['id'], delete: true),
                            ),
                          )
                        : null,
                  ),
                ),
              ),
            if (app.moreInbox)
              TextButton(
                onPressed: () => app.syncInbox(older: true),
                child: const Text('Xem thêm'),
              ),
          ],
        ),
      );
      if (!manage) {
        return Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              SizedBox(width: double.infinity, child: title),
              const SizedBox(height: 10),
              Flexible(child: entries),
            ],
          ),
        );
      }
      return AlertDialog(
        insetPadding: const EdgeInsets.all(_Layout.gutter),
        titlePadding: const EdgeInsets.fromLTRB(18, 14, 18, 0),
        contentPadding: const EdgeInsets.fromLTRB(18, 12, 18, 14),
        actionsPadding: const EdgeInsets.fromLTRB(18, 0, 18, 18),
        title: title,
        content: entries,
        actions: [
          if (app.inboxItems.isNotEmpty)
            OutlinedButton(
              style: OutlinedButton.styleFrom(
                minimumSize: const Size(0, 38),
                padding: const EdgeInsets.symmetric(horizontal: 14),
                shape: const StadiumBorder(),
              ),
              onPressed: () async {
                final yes = await _glass<bool>(
                  context: ctx,
                  builder: (confirm) => AlertDialog(
                    title: const Text('Xóa toàn bộ thông báo?'),
                    actions: [
                      OutlinedButton(
                        style: OutlinedButton.styleFrom(
                          minimumSize: const Size(0, 38),
                          shape: const StadiumBorder(),
                        ),
                        onPressed: () => Navigator.pop(confirm),
                        child: const Text('Hủy'),
                      ),
                      FilledButton(
                        style: FilledButton.styleFrom(
                          minimumSize: const Size(0, 38),
                          shape: const StadiumBorder(),
                        ),
                        onPressed: () => Navigator.pop(confirm, true),
                        child: const Text('Xóa'),
                      ),
                    ],
                  ),
                );
                if (yes == true) {
                  await app.perform(() => app.updateInbox(delete: true));
                }
              },
              child: const Text('Xóa tất cả'),
            ),
          FilledButton(
            style: FilledButton.styleFrom(
              minimumSize: const Size(0, 38),
              padding: const EdgeInsets.symmetric(horizontal: 18),
              shape: const StadiumBorder(),
            ),
            onPressed: () => Navigator.pop(ctx),
            child: const Text('Đóng'),
          ),
        ],
      );
    },
  );
  final chosen = manage
      ? await _glass<JsonMap>(context: context, builder: inbox)
      : await _headerMenu<JsonMap>(context, 420, inbox);
  if (chosen == null || !context.mounted) return;
  if (app.room != null || app.waiting) {
    ScaffoldMessenger.of(context).showSnackBar(
      const SnackBar(
        content: Text('Hãy rời phòng hiện tại trước khi tham gia phòng khác.'),
      ),
    );
    return;
  }
  final code = chosen['joinCode'] as String;
  final invitation = chosen['invitationId'] as String;
  try {
    final result = await app.api.request(
      'rooms',
      body: {
        'action': 'LOOKUP_ROOM',
        'joinCode': code,
        'pin': '',
        'invitationId': invitation,
      },
    );
    if (context.mounted) {
      await showDialog<void>(
        context: context,
        builder: (_) => _Prejoin(
          app: app,
          code: code,
          pin: '',
          invitationId: invitation,
          preview: result['preview'],
        ),
      );
    }
  } catch (e) {
    if (context.mounted) {
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text(app.describe(e))));
    }
  }
}
