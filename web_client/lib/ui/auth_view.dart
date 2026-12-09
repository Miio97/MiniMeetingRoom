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
            : 'Nhập đúng chữ hoa/thường',
      'displayName' => 'Ví dụ: Minh Anh',
      'email' => 'ban@example.com',
      'confirmPassword' => 'Xác nhận mật khẩu',
      'password' =>
        mode == 'register' ? '8–128 ký tự, gồm a, A, 0 và !' : 'Nhập mật khẩu',
      _ => 'Mã OTP 6 số',
    };
    return Padding(
      padding: const EdgeInsets.only(bottom: 10),
      child: _fieldLabel(
        label,
        TextField(
          controller: fields[key],
          obscureText: secret && !showPassword,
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
      final form = Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (mode != 'login' && mode != 'register') ...[
            Text(
              title,
              style: const TextStyle(fontSize: 20, fontWeight: FontWeight.bold),
            ),
            const SizedBox(height: 16),
          ],
          if (['login', 'register'].contains(mode))
            field('username', 'Tên đăng nhập'),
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
          const SizedBox(height: 6),
          FilledButton(
            onPressed: app.busy ? null : submit,
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  mode == 'login'
                      ? 'Đăng nhập'
                      : mode == 'register'
                      ? 'Tạo tài khoản'
                      : mode == 'reset'
                      ? 'Gửi mã OTP'
                      : 'Tiếp tục',
                ),
                if (mode == 'login') ...[
                  const SizedBox(width: 10),
                  const Icon(Icons.arrow_forward, size: 16),
                ],
              ],
            ),
          ),
          const SizedBox(height: 10),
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
          Align(
            alignment: Alignment.centerLeft,
            child: OutlinedButton(
              onPressed: app.busy
                  ? null
                  : () => setState(
                      () => mode = mode == 'login' ? 'reset' : 'login',
                    ),
              child: Text(mode == 'login' ? 'Quên mật khẩu?' : 'Về đăng nhập'),
            ),
          ),
        ],
      );
      final right = Padding(
        padding: EdgeInsets.fromLTRB(wide ? 40 : 24, 28, wide ? 40 : 24, 24),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (!wide) ...[const _Brand(), const SizedBox(height: 24)],
            const Row(
              children: [
                Flexible(
                  child: Text(
                    'Chào mừng bạn',
                    style: TextStyle(fontSize: 26, fontWeight: FontWeight.w700),
                  ),
                ),
                SizedBox(width: 10),
                Icon(Icons.waving_hand_rounded, size: 24),
              ],
            ),
            const SizedBox(height: 18),
            Text(
              'Một cuộc trò chuyện hay bắt đầu từ đây.',
              style: TextStyle(color: _muted(context)),
            ),
            const SizedBox(height: 18),
            Container(
              padding: const EdgeInsets.all(4),
              decoration: BoxDecoration(
                color: Theme.of(context).colorScheme.surface,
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
                          backgroundColor: mode == tab.$1
                              ? _elevated(context)
                              : Colors.transparent,
                          foregroundColor: mode == tab.$1
                              ? Theme.of(context).colorScheme.onSurface
                              : _muted(context),
                          shape: RoundedRectangleBorder(
                            borderRadius: BorderRadius.circular(10),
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
            const SizedBox(height: 18),
            Expanded(child: SingleChildScrollView(child: form)),
            const SizedBox(height: 18),
            Row(
              children: [
                Expanded(
                  child: Text(
                    'Kết nối bằng tài khoản của bạn',
                    style: TextStyle(fontSize: 12, color: _muted(context)),
                  ),
                ),
                OutlinedButton.icon(
                  onPressed: app.toggleTheme,
                  icon: Icon(
                    app.darkMode
                        ? Icons.light_mode_outlined
                        : Icons.dark_mode_outlined,
                    size: 15,
                  ),
                  label: Text(app.darkMode ? 'Sáng' : 'Tối'),
                ),
              ],
            ),
          ],
        ),
      );
      return wide
          ? Row(
              children: [
                const SizedBox(width: 430, child: _Welcome()),
                Expanded(child: right),
              ],
            )
          : right;
    },
  );
}

class _Welcome extends StatelessWidget {
  const _Welcome();
  @override
  Widget build(BuildContext context) => Container(
    decoration: const BoxDecoration(
      gradient: LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [Color(0xff5142ad), Color(0xff25345d), Color(0xff143e48)],
      ),
    ),
    padding: const EdgeInsets.fromLTRB(40, 48, 40, 40),
    child: const Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          children: [
            Icon(Icons.videocam_outlined, color: Color(0xffe2e5ee), size: 24),
            SizedBox(width: 12),
            Text(
              'mini meeting',
              style: TextStyle(
                color: Color(0xfff3f4f6),
                fontSize: 23,
                fontWeight: FontWeight.bold,
              ),
            ),
          ],
        ),
        Spacer(),
        Text(
          'Không gian nhỏ.\nÝ tưởng lớn.',
          style: TextStyle(
            color: Color(0xfff3f4f6),
            fontSize: 40,
            height: 1.35,
            fontWeight: FontWeight.w700,
          ),
        ),
        SizedBox(height: 24),
        Text(
          'Họp nhóm nhỏ, kết nối thật nhanh',
          style: TextStyle(color: Color(0xffd2d5eb), fontSize: 14),
        ),
        SizedBox(height: 24),
        Row(
          children: [
            Icon(Icons.people_outline, color: Color(0xffe2e5ee)),
            SizedBox(width: 12),
            Flexible(
              child: Text(
                'Cùng nhau, ở bất cứ đâu',
                style: TextStyle(color: Color(0xffd2d5eb), fontSize: 14),
              ),
            ),
          ],
        ),
        SizedBox(height: 24),
        Row(
          children: [
            Icon(Icons.share_outlined, color: Color(0xffe2e5ee)),
            SizedBox(width: 12),
            Flexible(
              child: Text(
                'Chia sẻ ý tưởng dễ dàng',
                style: TextStyle(color: Color(0xffd2d5eb), fontSize: 14),
              ),
            ),
          ],
        ),
        Spacer(),
        Text(
          'MINI MEETING ROOM',
          style: TextStyle(
            color: Color(0xffb8b9db),
            fontSize: 12,
            fontWeight: FontWeight.bold,
          ),
        ),
      ],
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
