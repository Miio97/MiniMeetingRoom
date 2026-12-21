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

class _AuthViewState extends State<_AuthView>
    with SingleTickerProviderStateMixin {
  late final AnimationController sweep =
      AnimationController(
        vsync: this,
        animationBehavior: AnimationBehavior.preserve,
        duration: const Duration(milliseconds: 1100),
      )..addListener(() {
        if (sweep.isForwardOrCompleted &&
            sweep.value >= .5 &&
            mode == 'login') {
          change('register');
        } else if (!sweep.isForwardOrCompleted &&
            sweep.value <= .5 &&
            mode == 'register') {
          change('login');
        }
      });

  void switchForm() {
    if (sweep.isAnimating) return;
    FocusScope.of(context).unfocus();
    visible.clear();
    fields['password']!.clear();
    fields['confirmPassword']!.clear();
    final register = mode == 'login';
    sweep.duration = Duration(
      milliseconds: MediaQuery.disableAnimationsOf(context) ? 480 : 1100,
    );
    if (register) {
      sweep.forward();
    } else {
      sweep.reverse();
    }
  }

  Widget reveal(Widget child, double order, bool signup, {bool brand = false}) {
    return AnimatedBuilder(
      animation: sweep,
      child: child,
      builder: (context, content) {
        final distance = signup ? 1 - sweep.value : sweep.value;
        final entering = signup == sweep.isForwardOrCompleted;
        final delay = .14 * (entering ? 1 - order : order);
        final opacity = 1 - _authEase((distance - delay) / .28);
        final direction = signup != brand ? 1.0 : -1.0;
        final travel = MediaQuery.disableAnimationsOf(context) ? 0.0 : 90.0;
        return Transform.translate(
          offset: Offset(direction * (1 - opacity) * travel, 0),
          child: Opacity(opacity: opacity, child: content),
        );
      },
    );
  }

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
      mode = next;
    });
    if (!sweep.isAnimating) {
      sweep.value = next == 'register' || next == 'verify' ? 1 : 0;
    }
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
  String get title => switch (mode) {
    'register' => 'Tạo tài khoản',
    'verify' => 'Xác minh email',
    'reset' => 'Khôi phục mật khẩu',
    'resetConfirm' => 'Đặt mật khẩu mới',
    _ => 'Chào mừng trở lại',
  };
  @override
  void dispose() {
    sweep.dispose();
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
    if (app.busy || sweep.isAnimating) return;
    app.clearError();
    app.clearInfo();
    if (!validate(active)) return;
    await app.perform(() async {
      try {
        final values = {for (final key in active) key: fields[key]!.text};
        if (mode == 'login') {
          await app.login(values['username']!, values['password']!);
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
          await app.account('VERIFY_REGISTRATION', {
            'email': values['email'],
            'otp': values['otp'],
            'registrationChallenge': challenge,
          });
          change('login');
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
    UnderlineInputBorder border(Color color, [double width = 1]) =>
        UnderlineInputBorder(
          borderSide: BorderSide(color: color, width: width),
        );
    return Padding(
      padding: EdgeInsets.only(bottom: mode == 'login' && !last ? 22 : 10),
      child: Semantics(
        label: label,
        child: TextField(
          onTapOutside: (_) => FocusManager.instance.primaryFocus?.unfocus(),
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
            filled: false,
            contentPadding: const EdgeInsets.symmetric(
              horizontal: 2,
              vertical: 17,
            ),
            enabledBorder: border(theme.colorScheme.outlineVariant),
            focusedBorder: border(green, 2),
            errorBorder: border(theme.colorScheme.error),
            focusedErrorBorder: border(theme.colorScheme.error, 2),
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
                : Icon(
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
          onSubmitted: last ? (_) => submit() : null,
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
      final signup = mode == 'register' || mode == 'verify';
      final rows = <Widget>[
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
        if (!login && mode != 'register') ...[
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
        SizedBox(height: login ? 32 : 16),
        if (login || mode == 'register') ...[
          field('username', 'Tên đăng nhập'),
        ],
        if (mode == 'register') ...[field('displayName', 'Tên hiển thị')],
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
                minimumSize: const Size(double.infinity, 50),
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
                onPressed: app.busy ? null : switchForm,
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
      ];
      final form = AutofillGroup(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final (index, row) in rows.indexed)
              reveal(row, index / (rows.length - 1), signup),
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
                constraints: const BoxConstraints(maxWidth: 360),
                child: form,
              ),
            ),
          ),
        ),
      );
      return Stack(
        fit: StackFit.expand,
        children: [
          ColoredBox(
            color: app.darkMode
                ? const Color(0xff081711)
                : const Color(0xffedf6ef),
          ),
          Padding(
            padding: EdgeInsets.symmetric(
              horizontal: wide ? 24 : 12,
              vertical: 60,
            ),
            child: Center(
              child: Container(
                key: const ValueKey('login-card'),
                constraints: BoxConstraints(
                  maxWidth: wide ? 960 : 480,
                  maxHeight: 590,
                ),
                clipBehavior: Clip.antiAlias,
                decoration: BoxDecoration(
                  color: app.darkMode ? const Color(0xff101f1a) : Colors.white,
                  borderRadius: BorderRadius.circular(15),
                  border: Border.all(color: const Color(0xff36ae80)),
                  boxShadow: const [
                    BoxShadow(
                      color: Color(0x40169762),
                      blurRadius: 42,
                      offset: Offset(0, 8),
                    ),
                  ],
                ),
                child: AnimatedBuilder(
                  animation: sweep,
                  child: formPane,
                  builder: (context, pane) {
                    return IgnorePointer(
                      ignoring: sweep.isAnimating,
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          Align(
                            alignment: signup
                                ? Alignment.centerRight
                                : Alignment.centerLeft,
                            child: FractionallySizedBox(
                              widthFactor: wide ? .51 : 1,
                              heightFactor: 1,
                              child: pane,
                            ),
                          ),
                          if (wide) ...[
                            ClipPath(
                              clipper: _AuthSlice(sweep.value),
                              child: const DecoratedBox(
                                decoration: BoxDecoration(
                                  gradient: LinearGradient(
                                    begin: Alignment(.02, -1),
                                    end: Alignment.bottomRight,
                                    colors: [
                                      Color(0xff189968),
                                      Color(0xff0d604b),
                                      Color(0xff08382e),
                                    ],
                                  ),
                                ),
                              ),
                            ),
                            Align(
                              alignment: Alignment(signup ? -.824 : 1, 0),
                              child: FractionallySizedBox(
                                widthFactor: .32,
                                child: FittedBox(
                                  fit: BoxFit.scaleDown,
                                  alignment: Alignment.centerLeft,
                                  child: Column(
                                    mainAxisSize: MainAxisSize.min,
                                    crossAxisAlignment:
                                        CrossAxisAlignment.start,
                                    children:
                                        <Widget>[
                                              Text(
                                                'MiniMeeting',
                                                style: TextStyle(
                                                  color: Color(0xffdcf89a),
                                                  fontWeight: FontWeight.bold,
                                                  fontSize: 19,
                                                ),
                                              ),
                                              SizedBox(height: 14),
                                              Text(
                                                signup
                                                    ? 'Chào mừng\ntrở lại!'
                                                    : 'Kết nối\ndễ dàng.',
                                                style: TextStyle(
                                                  color: Colors.white,
                                                  fontWeight: FontWeight.w800,
                                                  fontSize: 46,
                                                  height: 1.12,
                                                ),
                                              ),
                                              SizedBox(height: 14),
                                              Text(
                                                signup
                                                    ? 'Hẹn gặp bạn trong phòng họp.'
                                                    : 'Gặp gỡ mọi nơi.',
                                                style: TextStyle(
                                                  color: Color(0xffe1fff1),
                                                  fontSize: 19,
                                                ),
                                              ),
                                            ].indexed
                                            .map(
                                              (e) => reveal(
                                                e.$2,
                                                e.$1 / 4,
                                                signup,
                                                brand: true,
                                              ),
                                            )
                                            .toList(),
                                  ),
                                ),
                              ),
                            ),
                          ],
                        ],
                      ),
                    );
                  },
                ),
              ),
            ),
          ),
          Positioned(
            right: 20,
            bottom: 6,
            child: SafeArea(
              child: IconButton.filledTonal(
                tooltip: app.darkMode ? 'Giao diện sáng' : 'Giao diện tối',
                onPressed: app.toggleTheme,
                icon: Icon(
                  app.darkMode
                      ? Icons.light_mode_outlined
                      : Icons.dark_mode_outlined,
                  size: 19,
                ),
              ),
            ),
          ),
        ],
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
            children: [_profileImage(widget.app)],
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

double _authEase(double value) {
  final t = value.clamp(0.0, 1.0);
  return t * t * (3 - 2 * t);
}

class _AuthSlice extends CustomClipper<Path> {
  const _AuthSlice(this.t);
  final double t;
  @override
  Path getClip(Size size) {
    // The two diagonal edges cross separately, covering the card at midpoint.
    final left = 1 - _authEase((t - .08) / .38);
    final right = _authEase((t - .54) / .38);
    return Path()
      ..moveTo(size.width * .51 * left, 0)
      ..lineTo(size.width * (1 - .73 * right), 0)
      ..lineTo(size.width * (1 - .51 * right), size.height)
      ..lineTo(size.width * .72 * left, size.height)
      ..close();
  }

  @override
  bool shouldReclip(_AuthSlice oldClipper) => oldClipper.t != t;
}
