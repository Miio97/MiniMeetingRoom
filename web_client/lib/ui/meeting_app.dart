import 'dart:async';
import 'dart:convert';
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter/gestures.dart' show DragStartBehavior;

import 'room_type_picker.dart';
import '../core/api_client.dart';
import '../files/file_service.dart';
import '../media/meeting_media.dart';

import '../platform/platform.dart';
import '../signaling/signaling_client.dart';
import '../state/app_controller.dart';

part 'auth_view.dart';
part 'account_features.dart';
part 'support_view.dart';
part 'auth_art.dart';
part 'workspace_view.dart';
part 'room_type.dart';
part 'schedule_quick.dart';
part 'schedule_view.dart';
part 'schedule_week.dart';
part 'meeting_view.dart';
part 'screen_ink_view.dart';
part 'mini_game.dart';
part 'game_art.dart';
part 'meeting_notifications.dart';
part 'recording_view.dart';
part 'collaboration_view.dart';
part 'motion_widgets.dart';

// Shared layout and control tokens in logical pixels.
abstract final class _Layout {
  static const mobile = 600.0, split = 900.0;
  static const gutter = 16.0, gap = 8.0;
  static const controlRadius = BorderRadius.all(Radius.circular(12));
  static const action = TextStyle(
    fontFamily: 'Noto Sans',
    fontSize: 13,
    fontWeight: FontWeight.w700,
  );
}

bool _validateForm(GlobalKey<FormState> key) {
  final invalid = key.currentState!.validateGranularly();
  if (invalid.isEmpty) return true;
  final target = invalid.first.context;
  final focus = FocusScope.of(target).traversalDescendants
      .where(
        (node) =>
            node.context?.findAncestorStateOfType<FormFieldState<String>>() ==
            invalid.first,
      )
      .firstOrNull;
  focus?.requestFocus();
  WidgetsBinding.instance.addPostFrameCallback((_) {
    if (target.mounted) Scrollable.ensureVisible(target, alignment: .3);
  });
  return false;
}

const _background = Color(0xfff6f7f3);
const _surface = Color(0xffffffff);
const _accent = Color(0xff16735b);
const _teal = Color(0xff16735b);
const _ink = Color(0xff182e29);
const _lime = Color(0xffd6ed96);
const _tileSurface = Color(0xff203831);
Color _muted(BuildContext context) =>
    Theme.of(context).colorScheme.onSurfaceVariant;
Color _line(BuildContext context) =>
    Theme.of(context).colorScheme.outlineVariant;
Color _elevated(BuildContext context) =>
    Theme.of(context).brightness == Brightness.dark
    ? const Color(0xff22352f)
    : const Color(0xfff0f3ed);
Color _avatarColor(String name) {
  var hash = 0;
  for (final unit in name.codeUnits) {
    hash = (31 * hash + unit).toSigned(32);
  }
  const colors = [
    Color(0xff448b70),
    Color(0xff268a80),
    Color(0xff9b587d),
    Color(0xff517da6),
    Color(0xff957346),
    Color(0xff568567),
  ];
  return colors[hash % colors.length];
}

Widget _fieldLabel(String label, Widget child) => Column(
  crossAxisAlignment: CrossAxisAlignment.stretch,
  mainAxisSize: MainAxisSize.min,
  children: [
    Text(
      label,
      style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 13),
    ),
    const SizedBox(height: _Layout.gap),
    child,
  ],
);
Widget _themeSelector(AppController app) => Builder(
  builder: (context) => Container(
    padding: const EdgeInsets.all(3),
    decoration: BoxDecoration(
      color: Theme.of(context).brightness == Brightness.dark
          ? _elevated(context)
          : const Color(0xffe7ece8),
      borderRadius: BorderRadius.circular(999),
    ),
    child: Wrap(
      spacing: 2,
      children: [
        for (final choice in [(false, 'Sáng'), (true, 'Tối')])
          TextButton.icon(
            onPressed: () {
              if (app.darkMode != choice.$1) app.toggleTheme();
            },
            style: TextButton.styleFrom(
              minimumSize: const Size(0, 34),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
              backgroundColor: app.darkMode == choice.$1
                  ? _accent
                  : Colors.transparent,
              foregroundColor: app.darkMode == choice.$1
                  ? Colors.white
                  : _muted(context),
              shape: const StadiumBorder(),
            ),
            icon: Icon(
              choice.$1 ? Icons.dark_mode_outlined : Icons.light_mode_outlined,
              size: 15,
            ),
            label: Text(choice.$2),
          ),
      ],
    ),
  ),
);
String _initials(String name) => name.trim().isEmpty
    ? '?'
    : name
          .trim()
          .split(RegExp(r'\s+'))
          .take(2)
          .map((s) => s.characters.first)
          .join()
          .toUpperCase();
String _duration(int seconds) => [
  seconds ~/ 3600,
  seconds ~/ 60 % 60,
  seconds % 60,
].map((v) => v.toString().padLeft(2, '0')).join(':');
String _date(String? value) {
  final d = DateTime.tryParse(value ?? '')?.toLocal();
  if (d == null) return '—';
  String pad(int n) => '$n'.padLeft(2, '0');
  return '${pad(d.day)}/${pad(d.month)}/${d.year}, ${pad(d.hour)}:${pad(d.minute)}';
}

class MeetingApp extends StatelessWidget {
  final AppController controller;
  const MeetingApp({super.key, required this.controller});
  static final _lightTheme = _theme(false), _darkTheme = _theme(true);
  static ThemeData _theme(bool dark) {
    final scheme =
        ColorScheme.fromSeed(
          seedColor: _accent,
          brightness: dark ? Brightness.dark : Brightness.light,
          primary: dark ? const Color(0xffa4dcb5) : _accent,
          surface: dark ? const Color(0xff192a24) : _surface,
        ).copyWith(
          onSurface: dark ? const Color(0xffedf3ee) : _ink,
          onSurfaceVariant: dark
              ? const Color(0xffc1d0c8)
              : const Color(0xff506359),
          outline: dark ? const Color(0xff8aab9a) : const Color(0xff73877d),
          outlineVariant: dark
              ? const Color(0xff35473e)
              : const Color(0xffe0e6dd),
          primaryContainer: dark
              ? const Color(0xff284c3c)
              : const Color(0xffe7f0e4),
          onPrimaryContainer: dark ? _lime : const Color(0xff215c43),
          surfaceContainerHighest: dark
              ? const Color(0xff22352f)
              : const Color(0xfff0f3ed),
          onPrimary: dark ? _ink : Colors.white,
        );
    return ThemeData(
      useMaterial3: true,
      colorScheme: scheme,
      scaffoldBackgroundColor: dark ? const Color(0xff101f1a) : _background,
      fontFamily: 'Noto Sans',
      fontFamilyFallback: const ['Noto Sans'],
      textTheme: const TextTheme(
        bodyMedium: TextStyle(fontSize: 14, height: 1.55, letterSpacing: 0),
        bodyLarge: TextStyle(fontSize: 14, height: 1.55, letterSpacing: 0),
        bodySmall: TextStyle(fontSize: 12, letterSpacing: 0),
        labelLarge: TextStyle(
          fontSize: 13,
          letterSpacing: 0,
          fontWeight: FontWeight.w700,
        ),
      ),
      appBarTheme: AppBarTheme(
        backgroundColor: scheme.surface,
        scrolledUnderElevation: 0,
      ),
      textButtonTheme: TextButtonThemeData(
        style: ButtonStyle(
          side: WidgetStateProperty.resolveWith(
            (states) => states.contains(WidgetState.focused)
                ? BorderSide(color: scheme.primary, width: 2)
                : null,
          ),
        ),
      ),
      inputDecorationTheme: InputDecorationTheme(
        helperStyle: TextStyle(color: scheme.onSurfaceVariant, height: 1.4),
        errorMaxLines: 5,
        isDense: true,
        filled: true,
        fillColor: dark ? const Color(0xff15271f) : const Color(0xfffafbf8),
        contentPadding: const EdgeInsets.symmetric(
          horizontal: 16,
          vertical: 12,
        ),
        border: OutlineInputBorder(
          borderRadius: _Layout.controlRadius,
          borderSide: BorderSide(color: scheme.outline),
        ),
        enabledBorder: OutlineInputBorder(
          borderRadius: _Layout.controlRadius,
          borderSide: BorderSide(color: scheme.outline),
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: _Layout.controlRadius,
          borderSide: BorderSide(color: dark ? _lime : _accent, width: 2),
        ),
        hintStyle: TextStyle(color: scheme.onSurfaceVariant, fontSize: 13),
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          minimumSize: const Size(48, 48),
          padding: const EdgeInsets.symmetric(horizontal: 22, vertical: 15),
          textStyle: _Layout.action,
          shape: RoundedRectangleBorder(borderRadius: _Layout.controlRadius),
        ),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          minimumSize: const Size(48, 48),
          backgroundColor: Colors.transparent,
          foregroundColor: scheme.onSurface,
          side: BorderSide(color: scheme.outline),
          textStyle: _Layout.action,
          shape: RoundedRectangleBorder(borderRadius: _Layout.controlRadius),
        ),
      ),
      cardTheme: CardThemeData(
        margin: EdgeInsets.zero,
        elevation: 0,
        color: scheme.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(16),
          side: BorderSide(color: scheme.outlineVariant),
        ),
      ),
      dialogTheme: DialogThemeData(
        backgroundColor: scheme.surface,
        surfaceTintColor: Colors.transparent,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
      ),
      dividerTheme: DividerThemeData(
        color: scheme.outlineVariant,
        thickness: 1,
      ),
    );
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: controller,
    builder: (context, _) => MaterialApp(
      title: controller.applicationName,
      debugShowCheckedModeBanner: false,
      theme: _lightTheme,
      darkTheme: _darkTheme,
      themeMode: controller.darkMode ? ThemeMode.dark : ThemeMode.light,
      builder: (context, child) {
        final inMeeting =
            controller.user != null &&
            !controller.waiting &&
            controller.room != null;
        return Stack(
          fit: StackFit.expand,
          children: [
            child!,
            if (!inMeeting)
              SafeArea(
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(16, 72, 16, 16),
                  child: Align(
                    alignment: Alignment.topRight,
                    child: Material(
                      type: MaterialType.transparency,
                      child: _MeetingNotifications(
                        app: controller,
                        inRoom: false,
                      ),
                    ),
                  ),
                ),
              ),
          ],
        );
      },
      home: _Home(app: controller),
    ),
  );
}

class _Home extends StatelessWidget {
  final AppController app;
  const _Home({required this.app});
  @override
  Widget build(BuildContext context) {
    final inMeeting = app.user != null && !app.waiting && app.room != null;

    return Scaffold(
      body: SafeArea(
        child: Stack(
          fit: StackFit.expand,
          children: [
            Column(
              children: [
                if (app.user != null && app.application['maintenance'] == true)
                  ColoredBox(
                    color: Theme.of(context).colorScheme.tertiaryContainer,
                    child: ListTile(
                      dense: true,
                      leading: const Icon(Icons.campaign_outlined),
                      title: Text('Bảo trì · ${app.application['notice']}',
                          maxLines: 2, overflow: TextOverflow.ellipsis),
                    ),
                  ),
                if (!inMeeting && app.user != null && _webUpdate(app.application))
                  ListTile(
                    title: Text('Đã có phiên bản ${app.application['webVersion']}'),
                    trailing: TextButton(
                      onPressed: refreshApplication, child: const Text('Tải lại')),
                  ),
                if (!inMeeting && (app.busy || app.recovering))
                  const LinearProgressIndicator(minHeight: 2),
                Expanded(
                  child: app.user == null
                      ? _auth(context)
                      : app.waiting
                      ? _waiting()
                      : app.room != null
                      ? _Meeting(app: app)
                      : app.lastMeeting != null
                      ? _Ended(app: app)
                      : _Workspace(app: app),
                ),
              ],
            ),
            if (inMeeting && (app.busy || app.recovering))
              const Positioned(
                top: 0,
                left: 0,
                right: 0,
                child: LinearProgressIndicator(minHeight: 2),
              ),
          ],
        ),
      ),
    );
  }

  Widget _auth(BuildContext context) => _AuthView(app: app);
  Widget _waiting() => Center(
    child: SingleChildScrollView(
      padding: const EdgeInsets.all(24),
      child: SizedBox(
        width: 460,
        child: Card(
          child: Padding(
            padding: const EdgeInsets.all(32),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Icon(
                  Icons.hourglass_top_rounded,
                  size: 48,
                  color: _accent,
                ),
                const SizedBox(height: 24),
                const Text(
                  'Đang chờ chủ phòng duyệt',
                  style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold),
                  textAlign: TextAlign.center,
                ),
                const SizedBox(height: 12),
                const Text(
                  'Yêu cầu đã được gửi. Bạn sẽ tự động vào phòng khi được chấp nhận.',
                  textAlign: TextAlign.center,
                ),
                const SizedBox(height: 24),
                const LinearProgressIndicator(),
                const SizedBox(height: 24),
                OutlinedButton(
                  onPressed: app.busy || !app.signal.connected
                      ? null
                      : () => app.perform(() => app.leave()),
                  child: const Text('Hủy yêu cầu'),
                ),
              ],
            ),
          ),
        ),
      ),
    ),
  );
}

class _Brand extends StatelessWidget {
  const _Brand();
  @override
  Widget build(BuildContext context) => Row(
    mainAxisSize: MainAxisSize.min,
    children: [
      if (DateTime.now().month == 12)
        Image.asset(
          'assets/holiday.png',
          width: 44,
          height: 42,
          fit: BoxFit.cover,
        )
      else
        const Icon(Icons.videocam_rounded, color: _accent, size: 38),
      const SizedBox(width: 10),
      Flexible(
        child: Text(
          'MiniMeeting',
          key: const ValueKey('brand-wordmark'),
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: const TextStyle(
            fontFamily: 'Instrument Sans',
            fontSize: 23,
            letterSpacing: -.8,
            fontWeight: FontWeight.w700,
          ),
        ),
      ),
    ],
  );
}

class _LobbyPhotoBackdrop extends StatelessWidget {
  final Widget child;
  final bool showPhoto;
  const _LobbyPhotoBackdrop({required this.child, required this.showPhoto});
  @override
  Widget build(BuildContext context) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    return Stack(
      children: [
        if (showPhoto)
          Positioned.fill(
            child: Image.asset(
              'assets/lobby-interior.jpg',
              fit: BoxFit.cover,
              alignment: Alignment.center,
              excludeFromSemantics: true,
              filterQuality: FilterQuality.medium,
              errorBuilder: (_, _, _) =>
                  ColoredBox(color: Theme.of(context).scaffoldBackgroundColor),
            ),
          ),
        if (showPhoto)
          Positioned.fill(
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: dark
                      ? [
                          const Color(0xff08251d).withValues(alpha: .76),
                          const Color(0xff102e26).withValues(alpha: .48),
                        ]
                      : [
                          const Color(0xffe9f2e9).withValues(alpha: .58),
                          const Color(0xffc6ddc4).withValues(alpha: .24),
                        ],
                ),
              ),
            ),
          ),
        // Keep navigation legible over the photo without a hard header edge.
        if (showPhoto)
          Positioned(
            top: 0,
            left: 0,
            right: 0,
            height: 124,
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: [
                    Theme.of(context).colorScheme.surface
                        .withValues(alpha: .68),
                    Colors.transparent,
                  ],
                ),
              ),
            ),
          ),
        child,
      ],
    );
  }
}

Future<T?> _glass<T>({
  required BuildContext context,
  required WidgetBuilder builder,
  bool barrierDismissible = true,
}) => showGeneralDialog<T>(
  context: context,
  barrierDismissible: barrierDismissible,
  barrierLabel: 'Đóng',
  barrierColor: const Color(0xff10261f).withValues(alpha: .16),
  transitionDuration: MediaQuery.disableAnimationsOf(context)
      ? Duration.zero
      : const Duration(milliseconds: 190),
  pageBuilder: (ctx, _, _) {
    // Reduced motion affects the entrance animation, not the glass surface.
    final solid = MediaQuery.highContrastOf(ctx);
    final theme = Theme.of(ctx);
    final surface = theme.colorScheme.surface.withValues(
      alpha: solid ? 1 : (theme.brightness == Brightness.dark ? .50 : .40),
    );
    final dialog = Theme(
      data: theme.copyWith(
        dialogTheme: theme.dialogTheme.copyWith(
          backgroundColor: surface,
          surfaceTintColor: Colors.transparent,
          elevation: 8,
          shadowColor: const Color(0xff092e26).withValues(alpha: .22),
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(28),
            side: BorderSide(
              color: Colors.white.withValues(
                alpha: theme.brightness == Brightness.dark ? .35 : .85,
              ),
              width: 1.2,
            ),
          ),
        ),
        scaffoldBackgroundColor: surface,
      ),
      child: Builder(builder: builder),
    );
    if (solid) return dialog;
    return Stack(
      fit: StackFit.expand,
      children: [
        IgnorePointer(
          child: BackdropFilter(
            filter: ui.ImageFilter.blur(sigmaX: 10, sigmaY: 10),
            child: const SizedBox.expand(),
          ),
        ),
        dialog,
      ],
    );
  },
  transitionBuilder: (ctx, a, _, child) => FadeTransition(
    opacity: a,
    child: ScaleTransition(
      scale: Tween<double>(begin: .96, end: 1).animate(a),
      child: child,
    ),
  ),
);
