part of 'meeting_app.dart';

class _AuthView extends StatefulWidget {
  final AppController app;
  const _AuthView({required this.app});
  @override
  State<_AuthView> createState() => _AuthViewState();
}

class _AuthViewState extends State<_AuthView> {
  final fields = {
    for (final key in [
      'username',
      'password',
      'confirmPassword',
      'displayName',
      'email',
      'otp',
    ])
      key: TextEditingController(),
  };
  String mode = 'login';
  bool showPassword = false;
  String? challenge;
  String get title => switch (mode) {
    'register' => 'Tạo tài khoản',
    'verify' => 'Xác minh email',
    'reset' => 'Khôi phục mật khẩu',
    'resetConfirm' => 'Đặt mật khẩu mới',
    _ => 'Chào mừng trở lại',
  };
  @override
  void dispose() {
    for (final field in fields.values) {
      field.dispose();
    }
    super.dispose();
  }

  Future<void> submit() async {
    final app = widget.app;
    await app.perform(() async {
      final values = {
        for (final entry in fields.entries) entry.key: entry.value.text,
      };
      if (mode == 'login') {
        await app.login(values['username']!, values['password']!);
        return;
      }
      if (mode == 'register') {
        if (values['password'] != values['confirmPassword']) {
          throw StateError('Mật khẩu xác nhận không khớp.');
        }
        final result = await app.account('REGISTER', values);
        challenge = result['registrationChallenge'] as String?;
        if (mounted) setState(() => mode = 'verify');
      } else if (mode == 'verify') {
        await app.account('VERIFY_REGISTRATION', {
          'email': values['email'],
          'otp': values['otp'],
          'registrationChallenge': challenge,
        });
        if (mounted) setState(() => mode = 'login');
        app.info = 'Tài khoản đã được tạo. Bạn có thể đăng nhập.';
      } else if (mode == 'reset') {
        await app.account('REQUEST_PASSWORD_RESET', {'email': values['email']});
        if (mounted) setState(() => mode = 'resetConfirm');
        app.info = 'Nếu email hợp lệ, mã OTP sẽ được gửi tới hộp thư của bạn.';
      } else {
        await app.account('RESET_PASSWORD', {
          'email': values['email'],
          'otp': values['otp'],
          'password': values['password'],
        });
        if (mounted) setState(() => mode = 'login');
        app.info = 'Đã đặt lại mật khẩu. Vui lòng đăng nhập.';
      }
      fields['password']!.clear();
    });
  }

  Widget field(String key, String label, {bool secret = false}) {
    final hint = switch (key) {
      'username' =>
        mode == 'register'
            ? 'Không có khoảng trắng; phân biệt hoa/thường'
            : 'Tên đăng nhập của bạn',
      'displayName' => 'Ví dụ: Minh Anh',
      'email' => 'ban@example.com',
      'confirmPassword' => 'Xác nhận mật khẩu',
      'password' =>
        mode == 'register' ? '8–128 ký tự, gồm a, A, 0 và !' : 'Nhập mật khẩu',
      _ => 'Mã OTP 6 số',
    };
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: _fieldLabel(
        label,
        TextField(
          controller: fields[key],
          obscureText: secret && !showPassword,
          autofillHints: key == 'username'
              ? const [AutofillHints.username]
              : key == 'password'
              ? [
                  mode == 'register'
                      ? AutofillHints.newPassword
                      : AutofillHints.password,
                ]
              : key == 'email'
              ? const [AutofillHints.email]
              : null,
          textInputAction: secret ? TextInputAction.done : TextInputAction.next,
          autocorrect: !secret,
          enableSuggestions: !secret,
          keyboardType: key == 'email'
              ? TextInputType.emailAddress
              : key == 'otp'
              ? TextInputType.number
              : TextInputType.text,
          decoration: InputDecoration(
            hintText: hint,
            suffixIconConstraints: const BoxConstraints(
              minWidth: 52,
              minHeight: 36,
              maxHeight: 40,
            ),
            suffixIcon: secret
                ? TextButton(
                    onPressed: () =>
                        setState(() => showPassword = !showPassword),
                    child: Text(showPassword ? 'Ẩn' : 'Hiện'),
                  )
                : null,
          ),
          onSubmitted: (_) => submit(),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, constraints) {
      final wide = constraints.maxWidth >= 900;
      final app = widget.app;
      final login = mode == 'login';
      final form = AutofillGroup(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              login ? 'Chào mừng bạn' : title,
              style: const TextStyle(
                fontSize: 32,
                height: 1.3,
                fontWeight: FontWeight.w700,
                letterSpacing: -1,
              ),
            ),
            const SizedBox(height: 12),
            Text(
              login
                  ? 'Đăng nhập để gặp gỡ, chia sẻ và cùng nhau làm nên điều hay.'
                  : mode == 'register'
                  ? 'Tạo không gian kết nối của riêng bạn. Chỉ mất một phút.'
                  : 'Kết nối lại với không gian làm việc của bạn.',
              style: TextStyle(color: _muted(context), height: 1.7),
            ),
            const SizedBox(height: 28),
            if (['login', 'register'].contains(mode)) ...[
              Container(
                padding: const EdgeInsets.all(5),
                decoration: BoxDecoration(
                  color: _elevated(context),
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Row(
                  children: [
                    for (final tab in [
                      ('login', 'Đăng nhập'),
                      ('register', 'Đăng ký'),
                    ])
                      Expanded(
                        child: TextButton(
                          onPressed: app.busy
                              ? null
                              : () => setState(() => mode = tab.$1),
                          style: TextButton.styleFrom(
                            padding: const EdgeInsets.symmetric(vertical: 15),
                            backgroundColor: mode == tab.$1
                                ? Theme.of(context).colorScheme.surface
                                : Colors.transparent,
                            foregroundColor: mode == tab.$1
                                ? Theme.of(context).colorScheme.onSurface
                                : _muted(context),
                            shape: RoundedRectangleBorder(
                              borderRadius: BorderRadius.circular(8),
                            ),
                          ),
                          child: Text(
                            tab.$2,
                            style: const TextStyle(fontWeight: FontWeight.w700),
                          ),
                        ),
                      ),
                  ],
                ),
              ),
              const SizedBox(height: 28),
              field('username', 'Tên đăng nhập'),
            ],
            if (mode == 'register') field('displayName', 'Tên hiển thị'),
            if (mode != 'login') field('email', 'Email'),
            if (['verify', 'resetConfirm'].contains(mode))
              field('otp', 'Mã OTP 6 số'),
            if (['login', 'register', 'resetConfirm'].contains(mode))
              field(
                'password',
                mode == 'resetConfirm' ? 'Mật khẩu mới' : 'Mật khẩu',
                secret: true,
              ),
            if (mode == 'register')
              field('confirmPassword', 'Nhập lại mật khẩu', secret: true),
            if (login)
              Align(
                alignment: Alignment.centerRight,
                child: TextButton(
                  onPressed: app.busy
                      ? null
                      : () => setState(() => mode = 'reset'),
                  child: const Text('Quên mật khẩu?'),
                ),
              ),
            const SizedBox(height: 14),
            FilledButton(
              onPressed: app.busy ? null : submit,
              child: Row(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Text(
                    login
                        ? 'Đăng nhập'
                        : mode == 'register'
                        ? 'Tạo tài khoản'
                        : mode == 'reset'
                        ? 'Gửi mã OTP'
                        : 'Tiếp tục',
                  ),
                  const SizedBox(width: 12),
                  const Icon(Icons.arrow_forward_rounded, size: 18),
                ],
              ),
            ),
            if (mode == 'verify')
              TextButton(
                onPressed: app.busy
                    ? null
                    : () => app.perform(() async {
                        await app.account('RESEND_REGISTRATION_OTP', {
                          'email': fields['email']!.text,
                          'registrationChallenge': challenge,
                        });
                        app.info = 'Đã yêu cầu gửi lại mã OTP.';
                      }),
                child: const Text('Gửi lại mã OTP'),
              ),
            if (!login) ...[
              const SizedBox(height: 12),
              TextButton(
                onPressed: app.busy
                    ? null
                    : () => setState(() => mode = 'login'),
                child: const Text('Về đăng nhập'),
              ),
            ],
            const SizedBox(height: 28),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(
                  Icons.lock_outline_rounded,
                  size: 15,
                  color: _muted(context),
                ),
                const SizedBox(width: 8),
                Flexible(
                  child: Text(
                    'Không gian riêng. Kết nối an tâm.',
                    style: TextStyle(fontSize: 12, color: _muted(context)),
                  ),
                ),
              ],
            ),
          ],
        ),
      );
      final right = ColoredBox(
        color: Theme.of(context).colorScheme.surface,
        child: Column(
          children: [
            Padding(
              padding: EdgeInsets.fromLTRB(
                wide ? 36 : 22,
                22,
                wide ? 36 : 22,
                8,
              ),
              child: Row(
                children: [
                  if (!wide) const _Brand(),
                  const Spacer(),
                  IconButton.outlined(
                    tooltip: app.darkMode ? 'Giao diện sáng' : 'Giao diện tối',
                    onPressed: app.toggleTheme,
                    icon: Icon(
                      app.darkMode
                          ? Icons.light_mode_outlined
                          : Icons.dark_mode_outlined,
                      size: 19,
                    ),
                  ),
                ],
              ),
            ),
            Expanded(
              child: LayoutBuilder(
                builder: (context, bounds) => SingleChildScrollView(
                  padding: EdgeInsets.symmetric(
                    horizontal: wide ? 48 : 24,
                    vertical: 30,
                  ),
                  child: ConstrainedBox(
                    constraints: BoxConstraints(
                      minHeight: math.max(0, bounds.maxHeight - 60),
                    ),
                    child: Center(
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 400),
                        child: form,
                      ),
                    ),
                  ),
                ),
              ),
            ),
            Padding(
              padding: const EdgeInsets.all(22),
              child: Text(
                'MINIMEETING  /  CÙNG NHAU, DÙ Ở ĐÂU',
                style: TextStyle(
                  fontSize: 10,
                  letterSpacing: 1.5,
                  color: _muted(context),
                ),
              ),
            ),
          ],
        ),
      );
      return wide
          ? Row(
              children: [
                const Expanded(flex: 51, child: _Welcome()),
                Expanded(flex: 49, child: right),
              ],
            )
          : right;
    },
  );
}

class _Welcome extends StatelessWidget {
  const _Welcome();
  @override
  Widget build(BuildContext context) => ColoredBox(
    color: _ink,
    child: LayoutBuilder(
      builder: (context, bounds) {
        final padding = bounds.maxWidth > 600 ? 60.0 : 36.0;
        return SingleChildScrollView(
          child: ConstrainedBox(
            constraints: BoxConstraints(minHeight: bounds.maxHeight),
            child: Padding(
              padding: EdgeInsets.all(padding),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const _Brand(light: true),
                  SizedBox(height: bounds.maxHeight > 750 ? 70 : 32),
                  const Text(
                    'ÍT KHOẢNG CÁCH. THÊM KẾT NỐI.',
                    style: TextStyle(
                      color: _lime,
                      fontSize: 10,
                      letterSpacing: 2,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  const SizedBox(height: 20),
                  Text(
                    'Không gian nhỏ.',
                    style: TextStyle(
                      color: Colors.white,
                      fontSize: bounds.maxWidth > 600 ? 50 : 38,
                      letterSpacing: -2,
                      height: 1.25,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  Text(
                    'Ý tưởng lớn.',
                    style: TextStyle(
                      color: _lime,
                      fontSize: bounds.maxWidth > 600 ? 50 : 38,
                      letterSpacing: -2,
                      height: 1.3,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  const SizedBox(height: 20),
                  const Text(
                    'Một nơi để gặp nhau, khơi mở ý tưởng\nvà đưa cả nhóm tiến về phía trước.',
                    style: TextStyle(
                      color: Color(0xffb9c9c0),
                      fontSize: 14,
                      height: 1.8,
                    ),
                  ),
                  const SizedBox(height: 34),
                  Center(
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 500),
                      child: const _MeetingIllustration(),
                    ),
                  ),
                  const SizedBox(height: 32),
                  const Wrap(
                    spacing: 24,
                    runSpacing: 12,
                    children: [
                      _WelcomeFeature(
                        Icons.videocam_outlined,
                        'Gặp gỡ trực tuyến',
                      ),
                      _WelcomeFeature(Icons.gesture_rounded, 'Tự do cộng tác'),
                    ],
                  ),
                ],
              ),
            ),
          ),
        );
      },
    ),
  );
}

class _WelcomeFeature extends StatelessWidget {
  final IconData icon;
  final String text;
  const _WelcomeFeature(this.icon, this.text);
  @override
  Widget build(BuildContext context) => Row(
    mainAxisSize: MainAxisSize.min,
    children: [
      Icon(icon, size: 17, color: _lime),
      const SizedBox(width: 8),
      Text(
        text,
        style: const TextStyle(color: Color(0xffcfdbd1), fontSize: 11),
      ),
    ],
  );
}

/// A decorative illustration, excluded from the meeting controls.
class _MeetingIllustration extends StatelessWidget {
  const _MeetingIllustration();
  @override
  Widget build(BuildContext context) => ExcludeSemantics(
    child: AspectRatio(
      aspectRatio: 1.65,
      child: Container(
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: const Color(0xff2a4137),
          borderRadius: BorderRadius.circular(18),
          border: Border.all(color: const Color(0xff4a6050)),
          boxShadow: const [
            BoxShadow(
              color: Color(0x25000000),
              blurRadius: 28,
              offset: Offset(0, 18),
            ),
          ],
        ),
        child: Column(
          children: [
            Row(
              children: [
                for (var i = 0; i < 3; i++)
                  Container(
                    width: 5,
                    height: 5,
                    margin: const EdgeInsets.only(right: 5),
                    decoration: BoxDecoration(
                      color: Colors.white.withValues(alpha: .3),
                      shape: BoxShape.circle,
                    ),
                  ),
                const Spacer(),
                const Icon(
                  Icons.videocam_outlined,
                  size: 14,
                  color: Color(0xffb8cfb7),
                ),
              ],
            ),
            const SizedBox(height: 12),
            Expanded(
              child: Row(
                children: [
                  for (final tile in [
                    (Color(0xffd9e7bb), Color(0xff6a8555)),
                    (Color(0xffe5c7ad), Color(0xff916953)),
                    (Color(0xffb8d4cf), Color(0xff4f7c76)),
                  ]) ...[
                    if (tile.$1 != const Color(0xffd9e7bb))
                      const SizedBox(width: 8),
                    Expanded(
                      child: LayoutBuilder(
                        builder: (context, c) => Container(
                          clipBehavior: Clip.antiAlias,
                          decoration: BoxDecoration(
                            color: tile.$1,
                            borderRadius: BorderRadius.circular(10),
                          ),
                          child: Stack(
                            alignment: Alignment.center,
                            children: [
                              Positioned(
                                right: -18,
                                top: -18,
                                child: Container(
                                  width: 70,
                                  height: 70,
                                  decoration: BoxDecoration(
                                    shape: BoxShape.circle,
                                    color: tile.$2.withValues(alpha: .12),
                                  ),
                                ),
                              ),
                              Icon(
                                Icons.person_rounded,
                                size: math.min(c.maxWidth, c.maxHeight) * .85,
                                color: tile.$2,
                              ),
                              const Positioned(
                                bottom: 8,
                                right: 8,
                                child: Icon(
                                  Icons.mic_off_rounded,
                                  size: 12,
                                  color: _ink,
                                ),
                              ),
                            ],
                          ),
                        ),
                      ),
                    ),
                  ],
                ],
              ),
            ),
            const SizedBox(height: 12),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                for (final icon in [
                  Icons.mic_none_rounded,
                  Icons.videocam_outlined,
                  Icons.screen_share_outlined,
                  Icons.call_end_rounded,
                ])
                  Container(
                    width: 29,
                    height: 26,
                    margin: const EdgeInsets.symmetric(horizontal: 4),
                    decoration: BoxDecoration(
                      color: icon == Icons.call_end_rounded
                          ? const Color(0xffd37a64)
                          : const Color(0xff40594a),
                      borderRadius: BorderRadius.circular(8),
                    ),
                    child: Icon(icon, size: 13, color: Colors.white),
                  ),
              ],
            ),
          ],
        ),
      ),
    ),
  );
}

class _AccountDialog extends StatefulWidget {
  final AppController app;
  const _AccountDialog({required this.app});
  @override
  State<_AccountDialog> createState() => _AccountDialogState();
}

class _AccountDialogState extends State<_AccountDialog> {
  late final fields = {
    for (final key in [
      'username',
      'displayName',
      'email',
      'password',
      'newPassword',
      'otp',
    ])
      key: TextEditingController(text: widget.app.user?[key] as String? ?? ''),
  };
  @override
  void dispose() {
    for (final field in fields.values) {
      field.dispose();
    }
    super.dispose();
  }

  Future<void> _action(String action) async {
    await widget.app.perform(() async {
      final values = <String, dynamic>{
        for (final entry in fields.entries) entry.key: entry.value.text,
      };
      if (action == 'RESET_ACCOUNT_PASSWORD') {
        values['password'] = fields['newPassword']!.text;
      }
      await widget.app.account(action, values);
      widget.app.info = 'Đã xử lý yêu cầu tài khoản.';
    });
    if (mounted) setState(() {});
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Tài khoản'),
    content: SizedBox(
      width: 430,
      child: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (widget.app.error != null)
              _Notice(widget.app.error!, error: true),
            for (final entry in [
              ('username', 'Tên đăng nhập'),
              ('displayName', 'Tên hiển thị'),
              ('email', 'Email'),
            ])
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: TextField(
                  controller: fields[entry.$1],
                  decoration: InputDecoration(labelText: entry.$2),
                ),
              ),
            FilledButton(
              onPressed: widget.app.busy
                  ? null
                  : () => _action('UPDATE_PROFILE'),
              child: const Text('Lưu hồ sơ'),
            ),
            const Divider(height: 32),
            Text(
              widget.app.user?['emailVerified'] == true
                  ? 'Email đã xác thực'
                  : 'Email chưa xác thực',
            ),
            Wrap(
              spacing: 8,
              children: [
                TextButton(
                  onPressed: widget.app.busy
                      ? null
                      : () => _action('REQUEST_EMAIL_VERIFICATION'),
                  child: const Text('Gửi OTP xác thực'),
                ),
                TextButton(
                  onPressed: widget.app.busy
                      ? null
                      : () => _action('REQUEST_ACCOUNT_PASSWORD_RESET'),
                  child: const Text('Gửi OTP đặt lại mật khẩu'),
                ),
              ],
            ),
            TextField(
              controller: fields['otp'],
              decoration: const InputDecoration(labelText: 'Mã OTP'),
            ),
            TextButton(
              onPressed: widget.app.busy ? null : () => _action('VERIFY_EMAIL'),
              child: const Text('Xác thực email'),
            ),
            TextField(
              controller: fields['password'],
              obscureText: true,
              decoration: const InputDecoration(labelText: 'Mật khẩu hiện tại'),
            ),
            const SizedBox(height: 12),
            TextField(
              controller: fields['newPassword'],
              obscureText: true,
              decoration: const InputDecoration(labelText: 'Mật khẩu mới'),
            ),
            const SizedBox(height: 12),
            Wrap(
              spacing: 8,
              children: [
                OutlinedButton(
                  onPressed: widget.app.busy
                      ? null
                      : () => _action('CHANGE_PASSWORD'),
                  child: const Text('Đổi mật khẩu'),
                ),
                OutlinedButton(
                  onPressed: widget.app.busy
                      ? null
                      : () => _action('RESET_ACCOUNT_PASSWORD'),
                  child: const Text('Đặt lại bằng OTP'),
                ),
              ],
            ),
          ],
        ),
      ),
    ),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text('Đóng'),
      ),
    ],
  );
}

class _AccountPane extends StatefulWidget {
  final AppController app;
  const _AccountPane({required this.app});
  @override
  State<_AccountPane> createState() => _AccountPaneState();
}

class _AccountPaneState extends State<_AccountPane> {
  late final fields = {
    for (final key in ['username', 'displayName', 'email'])
      key: TextEditingController(text: widget.app.user?[key] as String? ?? ''),
  };
  @override
  void dispose() {
    for (final field in fields.values) {
      field.dispose();
    }
    super.dispose();
  }

  void _security() => showDialog<void>(
    context: context,
    builder: (_) => _AccountDialog(app: widget.app),
  );
  @override
  Widget build(BuildContext context) => Card(
    child: Padding(
      padding: const EdgeInsets.all(22),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          for (final entry in [
            ('username', 'Tên đăng nhập'),
            ('displayName', 'Tên hiển thị'),
          ]) ...[
            _fieldLabel(entry.$2, TextField(controller: fields[entry.$1])),
            const SizedBox(height: 20),
          ],
          _fieldLabel(
            'Email',
            LayoutBuilder(
              builder: (context, c) {
                final input = TextField(
                  controller: fields['email'],
                  keyboardType: TextInputType.emailAddress,
                );
                final verify = OutlinedButton(
                  onPressed: widget.app.busy ? null : _security,
                  child: const Text('Xác thực email (OTP)'),
                );
                return c.maxWidth > 520
                    ? Row(
                        children: [
                          Expanded(child: input),
                          const SizedBox(width: 12),
                          verify,
                        ],
                      )
                    : Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [input, const SizedBox(height: 8), verify],
                      );
              },
            ),
          ),
          const SizedBox(height: 8),
          Text(
            widget.app.user?['emailVerified'] == true
                ? 'Email đã xác thực.'
                : 'Xác thực email để sử dụng chức năng đổi mật khẩu.',
            style: TextStyle(color: _muted(context), fontSize: 12),
          ),
          const SizedBox(height: 20),
          Wrap(
            spacing: 12,
            runSpacing: 12,
            children: [
              OutlinedButton(
                onPressed: widget.app.busy ? null : _security,
                child: const Text('Đổi mật khẩu'),
              ),
              OutlinedButton(
                onPressed: widget.app.busy ? null : _security,
                child: const Text('Quên mật khẩu'),
              ),
              FilledButton(
                onPressed: widget.app.busy
                    ? null
                    : () => widget.app.perform(() async {
                        await widget.app.account('UPDATE_PROFILE', {
                          for (final entry in fields.entries)
                            entry.key: entry.value.text,
                        });
                        widget.app.info = 'Đã lưu thay đổi.';
                      }),
                child: const Text('Lưu thay đổi'),
              ),
            ],
          ),
          const SizedBox(height: 48),
          Text(
            'Tên đăng nhập mới sẽ được dùng cho những lần đăng nhập tiếp theo.',
            style: TextStyle(color: _muted(context), fontSize: 12),
          ),
        ],
      ),
    ),
  );
}
