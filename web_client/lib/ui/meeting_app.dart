import 'dart:async';
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter/rendering.dart';

import '../core/api_client.dart';
import '../media/meeting_media.dart';
import '../platform/platform.dart';
import '../signaling/signaling_client.dart';
import '../state/app_controller.dart';

part 'auth_view.dart';
part 'workspace_view.dart';
part 'schedule_view.dart';
part 'meeting_view.dart';
part 'mini_game.dart';
part 'game_art.dart';
part 'collaboration_view.dart';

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
    const SizedBox(height: 8),
    child,
  ],
);
Widget _themeSelector(AppController app) => Builder(
  builder: (context) => Container(
    padding: const EdgeInsets.all(4),
    decoration: BoxDecoration(
      color: _elevated(context),
      borderRadius: BorderRadius.circular(12),
    ),
    child: Row(
      children: [
        for (final choice in [(false, 'Sáng'), (true, 'Tối')])
          TextButton.icon(
            onPressed: () {
              if (app.darkMode != choice.$1) app.toggleTheme();
            },
            style: TextButton.styleFrom(
              backgroundColor: app.darkMode == choice.$1
                  ? _accent
                  : Colors.transparent,
              foregroundColor: app.darkMode == choice.$1
                  ? Colors.white
                  : _muted(context),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(9),
              ),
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
  ThemeData _theme(bool dark) {
    final scheme =
        ColorScheme.fromSeed(
          seedColor: _accent,
          brightness: dark ? Brightness.dark : Brightness.light,
          primary: dark ? const Color(0xffa4dcb5) : _accent,
          surface: dark ? const Color(0xff192a24) : _surface,
        ).copyWith(
          onSurface: dark ? const Color(0xffedf3ee) : _ink,
          onSurfaceVariant: dark
              ? const Color(0xffacbcb3)
              : const Color(0xff6c7972),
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
      inputDecorationTheme: InputDecorationTheme(
        isDense: true,
        filled: true,
        fillColor: dark ? const Color(0xff15271f) : const Color(0xfffafbf8),
        contentPadding: const EdgeInsets.symmetric(
          horizontal: 14,
          vertical: 16,
        ),
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(10),
          borderSide: BorderSide(color: scheme.outlineVariant),
        ),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(10),
          borderSide: BorderSide(color: scheme.outlineVariant),
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(10),
          borderSide: BorderSide(color: dark ? _lime : _accent, width: 2),
        ),
        hintStyle: TextStyle(color: scheme.onSurfaceVariant, fontSize: 13),
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          minimumSize: const Size(48, 48),
          padding: const EdgeInsets.symmetric(horizontal: 22, vertical: 15),
          textStyle: const TextStyle(
            fontFamily: 'Noto Sans',
            fontSize: 13,
            fontWeight: FontWeight.w700,
          ),
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(10),
          ),
        ),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          minimumSize: const Size(48, 46),
          backgroundColor: Colors.transparent,
          foregroundColor: scheme.onSurface,
          side: BorderSide(color: scheme.outlineVariant),
          textStyle: const TextStyle(
            fontFamily: 'Noto Sans',
            fontSize: 13,
            fontWeight: FontWeight.w700,
          ),
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(10),
          ),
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
      title: 'Mini Meeting Room',
      debugShowCheckedModeBanner: false,
      theme: _theme(false),
      darkTheme: _theme(true),
      themeMode: controller.darkMode ? ThemeMode.dark : ThemeMode.light,
      home: _Home(app: controller),
    ),
  );
}

class _Home extends StatelessWidget {
  final AppController app;
  const _Home({required this.app});
  @override
  Widget build(BuildContext context) => Scaffold(
    body: SafeArea(
      child: Column(
        children: [
          if (app.busy || app.recovering)
            const LinearProgressIndicator(minHeight: 2),
          if (app.error != null)
            _Notice(app.error!, error: true, onClose: app.clearError),
          if (app.info != null) _Notice(app.info!),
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
    ),
  );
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
  final bool light;
  const _Brand({this.light = false});
  @override
  Widget build(BuildContext context) => Row(
    mainAxisSize: MainAxisSize.min,
    children: [
      const DecoratedBox(
        decoration: BoxDecoration(
          color: _lime,
          borderRadius: BorderRadius.all(Radius.circular(12)),
        ),
        child: Padding(
          padding: EdgeInsets.all(8),
          child: Icon(Icons.videocam_rounded, color: _ink, size: 24),
        ),
      ),
      const SizedBox(width: 10),
      Flexible(
        child: Text(
          'minimeeting',
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: TextStyle(
            fontFamily: 'Instrument Sans',
            fontSize: 23,
            letterSpacing: -.8,
            color: light ? Colors.white : null,
            fontWeight: FontWeight.w700,
          ),
        ),
      ),
    ],
  );
}

class _Notice extends StatelessWidget {
  final String text;
  final bool error;
  final VoidCallback? onClose;
  const _Notice(this.text, {this.error = false, this.onClose});
  @override
  Widget build(BuildContext context) => Container(
    width: double.infinity,
    color: error
        ? Theme.of(context).colorScheme.errorContainer
        : Theme.of(context).colorScheme.secondaryContainer,
    padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 8),
    child: Row(
      children: [
        Icon(error ? Icons.error_outline : Icons.info_outline, size: 20),
        const SizedBox(width: 12),
        Expanded(child: Text(text)),
        if (onClose != null)
          IconButton(
            tooltip: 'Đóng thông báo',
            onPressed: onClose,
            icon: const Icon(Icons.close),
          ),
      ],
    ),
  );
}
