part of 'meeting_app.dart';

const _passwordHelp =
    '8–128 ký tự, gồm chữ thường, chữ hoa, chữ số và ký tự đặc\u00a0biệt.';
const _usernameHelp =
    '1–50 ký tự, không có khoảng trắng. Phân biệt chữ hoa và chữ\u00a0thường.';

String? _credentialError(
  String key,
  String value, {
  bool login = false,
  bool profile = false,
  String? password,
}) {
  if (profile && key == 'email' && value.isEmpty) return null;
  if (value.isEmpty ||
      (!key.toLowerCase().contains('password') && value.trim().isEmpty)) {
    return 'Vui lòng điền trường này.';
  }
  switch (key) {
    case 'username':
      if (value.length > 50 ||
          (!login && RegExp(r'[\s\x1c-\x1f]').hasMatch(value))) {
        return _usernameHelp;
      }
    case 'displayName':
      if (value.length > 100) return 'Tên hiển thị tối đa 100 ký tự.';
    case 'email':
      if (value.length > 255 ||
          !RegExp(r'^[^\s@]+@[^\s@]+\.[^\s@]+$').hasMatch(value)) {
        return 'Địa chỉ email không hợp lệ.';
      }
    case 'otp':
      if (!RegExp(r'^[0-9]{6}$').hasMatch(value)) return 'Mã OTP gồm 6 chữ số.';
    case 'confirmPassword':
      if (value != password) return 'Mật khẩu xác nhận không khớp.';
    case 'password':
    case 'newPassword':
      if (key == 'password' && (login || profile)) {
        return value.length > 128 ? 'Mật khẩu tối đa 128 ký tự.' : null;
      }
      if (value.length < 8 ||
          value.length > 128 ||
          ![
            r'\p{Lowercase}',
            r'\p{Uppercase}',
            r'\p{Nd}',
            r'[\p{P}\p{S}]',
          ].every(
            (pattern) => RegExp(pattern, unicode: true).hasMatch(value),
          )) {
        return _passwordHelp;
      }
  }
  return null;
}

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
  final visible = <String>{};
  final errors = <String, String>{};
  late final nodes = {for (final key in fields.keys) key: FocusNode()};
  final scroll = ScrollController();
  final gaze = ValueNotifier(Offset.zero);
  final pandaKey = GlobalKey();
  int failures = 0;
  bool signedIn = false;

  @override
  void initState() {
    super.initState();
    for (final node in nodes.values) {
      node.addListener(_focusChanged);
    }
  }

  void _focusChanged() => setState(() {});

  void _lookAt(Offset position) {
    final box = pandaKey.currentContext?.findRenderObject() as RenderBox?;
    if (box == null || !box.hasSize) return;
    final delta = box.globalToLocal(position) - box.size.center(Offset.zero);
    gaze.value = delta / math.max(85.0, delta.distance);
  }

  List<String> get active => switch (mode) {
    'login' => ['username', 'password'],
    'register' => [
      'username',
      'displayName',
      'email',
      'password',
      'confirmPassword',
    ],
    'reset' => ['email'],
    'verify' => ['email', 'otp'],
    _ => ['email', 'otp', 'password'],
  };

  void change(String next) {
    if (!mounted || mode == next) return;
    FocusScope.of(context).unfocus();
    widget.app.clearError();
    widget.app.clearInfo();
    if (scroll.hasClients) scroll.jumpTo(0);
    setState(() {
      for (final key in ['password', 'confirmPassword', 'otp']) {
        fields[key]!.clear();
      }
      visible.clear();
      errors.clear();
      if (next != 'verify') challenge = null;
      if (next == 'login') selectedAvatar = null;
      mode = next;
      gaze.value = Offset.zero;
    });
  }

  bool validate(List<String> keys) {
    errors.clear();
    for (final key in keys) {
      final error = _credentialError(
        key,
        fields[key]!.text,
        login: mode == 'login',
        password: fields['password']!.text,
      );
      if (error != null) errors[key] = error;
    }
    setState(() {});
    if (errors.isEmpty) return true;
    _focusError(errors.keys.first);
    return false;
  }

  void _focusError(String key) {
    final first = nodes[key]!;
    first.requestFocus();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && first.context != null && errors.isNotEmpty) {
        Scrollable.ensureVisible(first.context!, alignment: .35);
      }
    });
  }

  String? challenge;
  Uint8List? selectedAvatar;
  String get title => switch (mode) {
    'register' => 'Tạo tài khoản',
    'verify' => 'Xác minh email',
    'reset' => 'Khôi phục mật khẩu',
    'resetConfirm' => 'Đặt mật khẩu mới',
    _ => 'Chào mừng trở lại',
  };
  @override
  void dispose() {
    gaze.dispose();
    scroll.dispose();
    for (final node in nodes.values) {
      node.dispose();
    }
    for (final field in fields.values) {
      field.dispose();
    }
    super.dispose();
  }

  Future<void> submit() async {
    final app = widget.app;
    if (app.busy) return;
    app.clearError();
    app.clearInfo();
    if (!validate(active)) return;
    await app.perform(() async {
      try {
        final values = {for (final key in active) key: fields[key]!.text};
        if (mode == 'login') {
          await app.login(values['username']!, values['password']!);
          if (mounted && app.user != null) setState(() => signedIn = true);
          return;
        }
        if (mode == 'register') {
          final result = await app.account('REGISTER', values);
          challenge = result['registrationChallenge'] as String?;
          if (challenge == null && result['user'] != null) {
            change('login');
            app.success('Đã tạo tài khoản. Bạn có thể đăng nhập.');
          } else {
            change('verify');
          }
        } else if (mode == 'verify') {
          final verified = await app.account('VERIFY_REGISTRATION', {
            'email': values['email'],
            'otp': values['otp'],
            'registrationChallenge': challenge,
          });
          final image = selectedAvatar;
          change('login');
          if (image != null) {
            try {
              await app.api.avatar(
                'upload',
                ticket: verified['registrationChallenge'],
                image: image,
              );
            } catch (_) {
              app.warning(
                'Đã tạo tài khoản. Hãy tải lại ảnh trong Cài đặt sau khi đăng nhập.',
              );
              return;
            }
          }
          app.success('Tài khoản đã được tạo. Bạn có thể đăng nhập.');
        } else if (mode == 'reset') {
          await app.account('REQUEST_PASSWORD_RESET', {
            'email': values['email'],
          });
          change('resetConfirm');
          app.success(
            'Nếu email hợp lệ, mã OTP sẽ được gửi tới hộp thư của bạn.',
          );
        } else {
          await app.account('RESET_PASSWORD', {
            'email': values['email'],
            'otp': values['otp'],
            'password': values['password'],
          });
          change('login');
          app.success('Đã đặt lại mật khẩu. Vui lòng đăng nhập.');
        }
      } on MeetingException catch (e) {
        if (mounted && mode == 'login') setState(() => failures++);
        final key = switch (e.code) {
          'INVALID_CREDENTIALS' => 'password',
          'OTP_INVALID' => 'otp',
          'USERNAME_TAKEN' => 'username',
          'EMAIL_TAKEN' => 'email',
          _ => null,
        };
        if (!mounted || key == null || !active.contains(key)) rethrow;
        setState(() => errors[key] = app.describe(e));
        _focusError(key);
      }
    });
  }

  Widget field(String key, String label, {bool secret = false}) {
    final shown = visible.contains(key);
    final last = key == active.last;
    final theme = Theme.of(context);
    final green = theme.brightness == Brightness.dark
        ? const Color(0xff86efac)
        : const Color(0xff15803d);
    OutlineInputBorder border(Color color, [double width = 1]) =>
        OutlineInputBorder(
          borderRadius: BorderRadius.circular(32),
          borderSide: BorderSide(color: color, width: width),
        );
    return Padding(
      padding: EdgeInsets.only(bottom: mode == 'login' && !last ? 22 : 10),
      child: DecoratedBox(
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(32),
          boxShadow: mode == 'login' && !errors.containsKey(key)
              ? [
                  BoxShadow(
                    color: green.withValues(
                      alpha: nodes[key]!.hasFocus ? .13 : .055,
                    ),
                    offset: const Offset(0, 4),
                    blurRadius: 16,
                  ),
                ]
              : null,
        ),
        child: Semantics(
          label: label,
          child: TextField(
            controller: fields[key],
            key: ValueKey(key),
            focusNode: nodes[key],
            readOnly: widget.app.busy,
            onChanged: (_) {
              if (errors.isNotEmpty) {
                setState(() {
                  errors.remove(key);
                  if (key == 'password') errors.remove('confirmPassword');
                });
              }
            },
            obscureText: secret && !shown,
            autofillHints: key == 'username'
                ? const [AutofillHints.username]
                : key == 'password'
                ? [
                    mode != 'login'
                        ? AutofillHints.newPassword
                        : AutofillHints.password,
                  ]
                : key == 'email'
                ? const [AutofillHints.email]
                : null,
            textInputAction: last ? TextInputAction.done : TextInputAction.next,
            autocorrect: !secret,
            enableSuggestions: !secret,
            keyboardType: key == 'email'
                ? TextInputType.emailAddress
                : key == 'otp'
                ? TextInputType.number
                : TextInputType.text,
            decoration: InputDecoration(
              hintText: label,
              fillColor: theme.colorScheme.surface,
              contentPadding: const EdgeInsets.symmetric(
                horizontal: 20,
                vertical: 17,
              ),
              enabledBorder: border(theme.colorScheme.outlineVariant),
              focusedBorder: border(green, 2),
              errorBorder: border(theme.colorScheme.error),
              focusedErrorBorder: border(theme.colorScheme.error, 2),
              prefixIcon: Padding(
                padding: const EdgeInsets.only(left: 18, right: 14),
                child: Icon(
                  switch (key) {
                    'email' => Icons.mail_outline_rounded,
                    'otp' => Icons.pin_outlined,
                    'displayName' => Icons.badge_outlined,
                    'username' => Icons.person_outline_rounded,
                    _ => Icons.lock_outline_rounded,
                  },
                  color: green,
                  size: 21,
                ),
              ),
              suffixIconColor: green,
              errorText: errors[key],
              errorMaxLines: 6,
              helperMaxLines: 6,
              helperText: key == 'username' && mode == 'register'
                  ? _usernameHelp
                  : key == 'password' && mode != 'login'
                  ? _passwordHelp
                  : null,
              suffixIcon: secret
                  ? IconButton(
                      tooltip:
                          (shown ? 'Ẩn ' : 'Hiện ') +
                          (key == 'confirmPassword'
                              ? 'mật khẩu xác nhận'
                              : label.toLowerCase()),
                      icon: Icon(
                        shown
                            ? Icons.visibility_off_outlined
                            : Icons.visibility_outlined,
                        size: 20,
                      ),
                      onPressed: () => setState(() {
                        if (!visible.remove(key)) visible.add(key);
                      }),
                    )
                  : null,
            ),
            onSubmitted: last ? (_) => submit() : null,
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, constraints) {
      final wide = constraints.maxWidth >= _Layout.split;
      final app = widget.app;
      final login = mode == 'login';
      final focused = active.where((key) => nodes[key]!.hasFocus).firstOrNull;
      final secret = focused == 'password' || focused == 'confirmPassword';
      final compact = mode == 'register' || constraints.maxHeight < 670;
      final form = AutofillGroup(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              login ? 'Chào mừng bạn' : title,
              textAlign: TextAlign.center,
              style: const TextStyle(
                fontSize: 28,
                height: 1.3,
                fontWeight: FontWeight.w700,
                letterSpacing: -1,
              ),
            ),
            if (mode != 'register') ...[
              const SizedBox(height: 8),
              Text(
                switch (mode) {
                  'login' => 'Đăng nhập để bắt đầu hoặc tham gia cuộc họp.',
                  'reset' => 'Nhập email đã đăng ký để nhận mã OTP.',
                  'verify' => 'Nhập mã OTP đã gửi đến email của bạn.',
                  _ => 'Nhập mã OTP và chọn mật khẩu mới.',
                },
                textAlign: TextAlign.center,
                style: TextStyle(color: _muted(context)),
              ),
            ],
            SizedBox(height: compact ? 8 : 24),
            Center(
              child: SizedBox(
                key: pandaKey,
                height: compact ? 76 : 112,
                child: AspectRatio(
                  aspectRatio: 1.22,
                  child: _Panda(
                    gaze: gaze,
                    lookingDown: focused != null,
                    cover: !secret
                        ? 0
                        : visible.contains(focused)
                        ? .59
                        : 1,
                    failures: failures,
                    smiling: signedIn,
                  ),
                ),
              ),
            ),
            if (login || mode == 'register') ...[
              field('username', 'Tên đăng nhập'),
            ],
            if (mode == 'register') ...[
              field('displayName', 'Tên hiển thị'),
              TextButton.icon(
                icon: selectedAvatar == null
                    ? const Icon(Icons.add_a_photo_outlined)
                    : CircleAvatar(
                        backgroundImage: MemoryImage(selectedAvatar!),
                      ),
                label: Text(
                  selectedAvatar == null
                      ? 'Ảnh đại diện (tùy chọn, tối đa 5 MB)'
                      : 'Dùng ảnh mặc định',
                ),
                onPressed: () => app.perform(() async {
                  final bytes = selectedAvatar == null
                      ? await _pickAvatar()
                      : null;
                  if (mounted) setState(() => selectedAvatar = bytes);
                }),
              ),
            ],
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
                  onPressed: app.busy ? null : () => change('reset'),
                  child: const Text('Quên mật khẩu?'),
                ),
              ),
            SizedBox(height: login ? 14 : 6),
            Center(
              child: DecoratedBox(
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(40),
                  gradient: const LinearGradient(
                    colors: [Color(0xff15803d), Color(0xff14532d)],
                  ),
                  boxShadow: const [
                    BoxShadow(
                      color: Color(0x3015803d),
                      offset: Offset(0, 7),
                      blurRadius: 16,
                    ),
                  ],
                ),
                child: FilledButton(
                  onPressed: app.busy ? null : submit,
                  style: FilledButton.styleFrom(
                    backgroundColor: Colors.transparent,
                    foregroundColor: Colors.white,
                    shadowColor: Colors.transparent,
                    shape: const StadiumBorder(),
                    minimumSize: const Size(214, 50),
                  ),
                  child: app.busy
                      ? const SizedBox.square(
                          dimension: 20,
                          child: CircularProgressIndicator(
                            strokeWidth: 2,
                            color: Colors.white,
                          ),
                        )
                      : Text(switch (mode) {
                          'login' => 'Đăng nhập',
                          'register' => 'Tạo tài khoản',
                          'reset' => 'Gửi mã OTP',
                          _ => 'Tiếp tục',
                        }),
                ),
              ),
            ),
            const SizedBox(height: 12),
            if (login || mode == 'register')
              Wrap(
                alignment: WrapAlignment.center,
                crossAxisAlignment: WrapCrossAlignment.center,
                children: [
                  Text(
                    login ? 'Chưa có tài khoản?' : 'Đã có tài khoản?',
                    style: TextStyle(color: _muted(context)),
                  ),
                  TextButton(
                    onPressed: app.busy
                        ? null
                        : () => change(login ? 'register' : 'login'),
                    child: Text(login ? 'Đăng ký' : 'Đăng nhập'),
                  ),
                ],
              ),
            if (mode == 'verify')
              TextButton(
                onPressed: app.busy
                    ? null
                    : () {
                        if (!validate(['email'])) return;
                        app.perform(() async {
                          await app.account('RESEND_REGISTRATION_OTP', {
                            'email': fields['email']!.text,
                            'registrationChallenge': challenge,
                          });
                          app.success('Đã yêu cầu gửi lại mã OTP.');
                        });
                      },
                child: const Text('Gửi lại mã OTP'),
              ),
            if (!login && mode != 'register') ...[
              const SizedBox(height: 12),
              TextButton(
                onPressed: app.busy ? null : () => change('login'),
                child: const Text('Về đăng nhập'),
              ),
            ],
          ],
        ),
      );
      final formPane = LayoutBuilder(
        builder: (context, bounds) => SingleChildScrollView(
          controller: scroll,
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 16),
          child: ConstrainedBox(
            constraints: BoxConstraints(
              minHeight: math.max(0, bounds.maxHeight - 32),
            ),
            child: Center(
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 384),
                child: form,
              ),
            ),
          ),
        ),
      );
      return MouseRegion(
        onHover: MediaQuery.disableAnimationsOf(context) || focused != null
            ? null
            : (event) => _lookAt(event.position),
        onExit: (_) {
          if (mounted) gaze.value = Offset.zero;
        },
        child: Stack(
          fit: StackFit.expand,
          children: [
            _BambooForest(dark: app.darkMode),
            Column(
              children: [
                Padding(
                  padding: EdgeInsets.symmetric(
                    horizontal: wide ? 32 : 16,
                    vertical: 8,
                  ),
                  child: Row(
                    children: [
                      const Expanded(
                        child: Align(
                          alignment: Alignment.centerLeft,
                          child: _Brand(),
                        ),
                      ),
                      IconButton.filledTonal(
                        tooltip: app.darkMode
                            ? 'Giao diện sáng'
                            : 'Giao diện tối',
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
                  child: Center(
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 1120),
                      child: wide
                          ? Row(
                              children: [
                                Expanded(child: formPane),
                                Expanded(
                                  child: Padding(
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 44,
                                    ),
                                    child: SingleChildScrollView(
                                      child: Column(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          const Text(
                                            'MiniMeeting',
                                            textAlign: TextAlign.center,
                                            style: TextStyle(
                                              fontSize: 32,
                                              fontWeight: FontWeight.w800,
                                              letterSpacing: -1,
                                            ),
                                          ),
                                          const SizedBox(height: 14),
                                          Text(
                                            'Kết nối dễ dàng. Gặp gỡ mọi nơi.',
                                            textAlign: TextAlign.center,
                                            style: TextStyle(
                                              fontSize: 16,
                                              color: _muted(context),
                                            ),
                                          ),
                                        ],
                                      ),
                                    ),
                                  ),
                                ),
                              ],
                            )
                          : formPane,
                    ),
                  ),
                ),
              ],
            ),
          ],
        ),
      );
    },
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
    emailFocus.dispose();
    otp.dispose();
    current.dispose();
    replacement.dispose();
    for (final field in fields.values) {
      field.dispose();
    }
    super.dispose();
  }

  final form = GlobalKey<FormState>();
  final emailFocus = FocusNode();
  String? emailError;
  String? action;
  final otp = TextEditingController(),
      current = TextEditingController(),
      replacement = TextEditingController();
  void select(String next) {
    setState(() {
      action = next == action ? null : next;
      otp.clear();
      current.clear();
      replacement.clear();
    });
  }

  Future<void> save(String operation) async {
    final profile = operation == 'UPDATE_PROFILE';
    final needsEmail = !profile && operation != 'CHANGE_PASSWORD';
    if (needsEmail &&
        (_credentialError('email', fields['email']!.text) != null ||
            fields['email']!.text.trim() != widget.app.user?['email'])) {
      setState(
        () => emailError =
            'Hãy lưu email hợp lệ trước khi yêu cầu hoặc xác thực mã OTP.',
      );
      emailFocus.requestFocus();
      return;
    }
    if (!operation.startsWith('REQUEST_') &&
        !_validateForm(profile ? form : security)) {
      return;
    }
    await widget.app.perform(() async {
      await widget.app.account(operation, {
        if (needsEmail) 'email': fields['email']!.text.trim(),
        if (profile)
          for (final entry in fields.entries) entry.key: entry.value.text,
        if (operation == 'VERIFY_EMAIL' ||
            operation == 'RESET_ACCOUNT_PASSWORD')
          'otp': otp.text,
        if (operation == 'CHANGE_PASSWORD') ...{
          'password': current.text,
          'newPassword': replacement.text,
        },
        if (operation == 'RESET_ACCOUNT_PASSWORD') 'password': replacement.text,
      });
      if (!mounted) return;
      if (profile) setState(() => emailError = null);
      final request = operation.startsWith('REQUEST_');
      widget.app.success(
        request
            ? 'Đã yêu cầu gửi mã OTP.'
            : profile
            ? 'Đã lưu thay đổi.'
            : operation == 'VERIFY_EMAIL'
            ? 'Đã xác thực email.'
            : 'Đã đổi mật khẩu.',
      );
      if (!request && !profile) select(operation);
    });
  }

  final security = GlobalKey<FormState>();
  Widget securityField(
    String key,
    String label,
    TextEditingController controller,
  ) {
    final secret = key != 'otp';
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: _fieldLabel(
        label,
        TextFormField(
          controller: controller,
          obscureText: secret,
          keyboardType: secret ? TextInputType.text : TextInputType.number,
          validator: (v) => _credentialError(key, v!, profile: true),
          decoration: InputDecoration(
            errorMaxLines: 6,
            helperMaxLines: 6,
            helperText: key == 'newPassword' ? _passwordHelp : null,
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) => Card(
    child: Padding(
      padding: const EdgeInsets.all(_Layout.gutter),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Wrap(
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            runSpacing: 8,
            children: [
              _profileImage(widget.app),
              OutlinedButton.icon(
                onPressed: widget.app.busy
                    ? null
                    : () => widget.app.perform(widget.app.logout),
                icon: const Icon(Icons.logout),
                label: const Text('Đăng xuất'),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Form(
            key: form,
            child: Column(
              children: [
                for (final entry in [
                  ('username', 'Tên đăng nhập'),
                  ('displayName', 'Tên hiển thị'),
                  ('email', 'Email'),
                ])
                  Padding(
                    padding: const EdgeInsets.only(bottom: 12),
                    child: _fieldLabel(
                      entry.$2,
                      TextFormField(
                        controller: fields[entry.$1],
                        focusNode: entry.$1 == 'email' ? emailFocus : null,
                        onChanged: (_) {
                          if (emailError != null) {
                            setState(() => emailError = null);
                          }
                        },
                        validator: (v) =>
                            _credentialError(entry.$1, v!, profile: true),
                        decoration: InputDecoration(
                          errorMaxLines: 6,
                          errorText: entry.$1 == 'email' ? emailError : null,
                        ),
                      ),
                    ),
                  ),
              ],
            ),
          ),
          Align(
            alignment: Alignment.centerLeft,
            child: FilledButton(
              onPressed: widget.app.busy ? null : () => save('UPDATE_PROFILE'),
              child: const Text('Lưu thay đổi'),
            ),
          ),
          const Divider(height: 32),
          Text(
            widget.app.user?['emailVerified'] == true
                ? 'Email đã xác thực'
                : 'Email chưa xác thực',
          ),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              for (final option in [
                ('VERIFY_EMAIL', 'Xác thực email'),
                ('CHANGE_PASSWORD', 'Đổi mật khẩu'),
                ('RESET_ACCOUNT_PASSWORD', 'Quên mật khẩu'),
              ])
                TextButton(
                  onPressed: widget.app.busy ? null : () => select(option.$1),
                  style: TextButton.styleFrom(
                    backgroundColor: action == option.$1
                        ? Theme.of(context).colorScheme.primaryContainer
                        : null,
                  ),
                  child: Text(option.$2),
                ),
            ],
          ),
          if (action != null)
            Form(
              key: security,
              child: Column(
                key: ValueKey(action),
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  if (action != 'CHANGE_PASSWORD') ...[
                    OutlinedButton(
                      onPressed: widget.app.busy
                          ? null
                          : () => save(
                              action == 'VERIFY_EMAIL'
                                  ? 'REQUEST_EMAIL_VERIFICATION'
                                  : 'REQUEST_ACCOUNT_PASSWORD_RESET',
                            ),
                      child: const Text('Gửi mã OTP'),
                    ),
                    securityField('otp', 'Mã OTP', otp),
                  ] else
                    securityField('password', 'Mật khẩu hiện tại', current),
                  if (action != 'VERIFY_EMAIL')
                    securityField('newPassword', 'Mật khẩu mới', replacement),
                  FilledButton(
                    onPressed: widget.app.busy ? null : () => save(action!),
                    child: const Text('Xác nhận'),
                  ),
                ],
              ),
            ),
          const SizedBox(height: 16),
          Text(
            'Tên đăng nhập mới sẽ được dùng cho những lần đăng nhập tiếp theo.',
            style: TextStyle(color: _muted(context), fontSize: 12),
          ),
        ],
      ),
    ),
  );
}
