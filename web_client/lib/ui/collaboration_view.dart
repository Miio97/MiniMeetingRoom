part of 'meeting_app.dart';

enum _DeviceGroup { all, audio, camera }

// Keep the glass on the backdrop. A nested panel must not inherit the
// translucent dialog surface of the meeting settings underneath it.
Future<void> _settingDetails({
  required BuildContext context,
  required AppController app,
  required IconData icon,
  required String title,
  required String closeLabel,
  required WidgetBuilder content,
}) => _glass<void>(
  context: context,
  builder: (dialog) {
    final scheme = Theme.of(dialog).colorScheme;
    final padding = MediaQuery.sizeOf(dialog).width < 480 ? 16.0 : 24.0;
    return SafeArea(
      child: Dialog(
        key: const ValueKey('settings-detail'),
        backgroundColor: scheme.surface,
        insetPadding: const EdgeInsets.all(16),
        clipBehavior: Clip.antiAlias,
        child: SizedBox(
          width: 500,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Padding(
                padding: EdgeInsets.fromLTRB(padding, 18, padding, 14),
                child: Row(
                  children: [
                    Icon(icon, color: scheme.primary, size: 22),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Text(
                        title,
                        style: TextStyle(
                          fontSize: 20,
                          fontWeight: FontWeight.w700,
                          color: scheme.onSurface,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
              const Divider(height: 1),
              Flexible(
                child: SingleChildScrollView(
                  padding: EdgeInsets.symmetric(
                    horizontal: padding,
                    vertical: 12,
                  ),
                  child: ListenableBuilder(
                    listenable: app,
                    builder: (context, _) => content(context),
                  ),
                ),
              ),
              const Divider(height: 1),
              Padding(
                padding: EdgeInsets.symmetric(
                  horizontal: padding,
                  vertical: 12,
                ),
                child: Align(
                  alignment: Alignment.centerRight,
                  child: FilledButton(
                    onPressed: () => Navigator.pop(dialog),
                    child: Text(closeLabel),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  },
);

class _DeviceSettings extends StatefulWidget {
  final AppController app;
  final _DeviceGroup group;
  final bool workspace;
  final bool prejoin;
  const _DeviceSettings({
    required this.app,
    this.group = _DeviceGroup.all,
    this.workspace = false,
    this.prejoin = false,
  });
  @override
  State<_DeviceSettings> createState() => _DeviceSettingsState();
}

class _DeviceSettingsState extends State<_DeviceSettings> {
  List<MediaDevice> devices = [];
  bool loading = true;
  String? error;
  MediaPreview? preview;
  bool testing = false;

  @override
  void initState() {
    super.initState();
    if (widget.workspace) preview = createPreview();
    _load();
  }

  @override
  void dispose() {
    final p = preview;
    if (p != null) {
      unawaited(p.close());
      p.dispose();
    }
    super.dispose();
  }

  Future<void> _togglePreview(bool camera) async {
    final p = preview;
    if (p == null || testing) return;
    setState(() {
      testing = true;
      error = null;
    });
    try {
      if (camera) {
        await p.toggleCamera();
      } else {
        await p.toggleMicrophone();
      }
      await _load();
    } catch (_) {
      if (mounted) {
        setState(
          () => error = 'Không mở được thiết bị. Kiểm tra quyền camera/micro trong trình duyệt.',
        );
      }
    } finally {
      if (mounted) setState(() => testing = false);
    }
  }

  Future<void> _load() async {
    try {
      final values = await widget.app.media.devices();
      if (mounted) {
        setState(() {
          devices = values;
          loading = false;
          error = null;
        });
      }
    } catch (_) {
      if (mounted) {
        setState(() {
          loading = false;
          error = 'Không đọc được danh sách thiết bị. Kiểm tra quyền truy cập trình duyệt.';
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final dark = Theme.of(context).brightness == Brightness.dark;
    Widget deviceField(
      (String, String, String, IconData) item, {
      bool withLabel = true,
    }) {
      final dropdown = DropdownButtonFormField<String>(
        autofocus: widget.group != _DeviceGroup.all && item.$1 != 'OUTPUT',
        style: Theme.of(context).textTheme.bodyMedium,
        key: ValueKey(
          '${item.$1}-${widget.app.media.deviceId(item.$1)}-${devices.length}',
        ),
        isExpanded: true,
        initialValue:
            devices.any(
              (d) =>
                  d.kind == item.$2 &&
                  d.id == widget.app.media.deviceId(item.$1),
            )
            ? widget.app.media.deviceId(item.$1)
            : '',
        decoration: InputDecoration(
          fillColor: widget.workspace ? null : _elevated(context),
          prefixIcon: widget.workspace
              ? Icon(item.$4, size: 18, color: _muted(context))
              : null,
        ),
        items: [
          const DropdownMenuItem(
            value: '',
            child: Text('Mặc định của hệ thống'),
          ),
          for (final device in {
            for (final d in devices.where(
              (d) => d.kind == item.$2 && d.id.isNotEmpty,
            ))
              d.id: d,
          }.values)
            DropdownMenuItem(
              value: device.id,
              child: Text(device.label, overflow: TextOverflow.ellipsis),
            ),
        ],
        onChanged: loading || widget.app.busy
            ? null
            : (v) async {
                await widget.app.perform(
                  () => widget.app.media.selectDevice(item.$1, v ?? ''),
                );
                if (mounted) setState(() {});
              },
      );
      return withLabel ? _fieldLabel(item.$3, dropdown) : dropdown;
    }

    Widget actionPill(
      String label,
      VoidCallback? onPressed, {
      bool active = false,
    }) => OutlinedButton(
      style: OutlinedButton.styleFrom(
        minimumSize: const Size(112, 44),
        padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 10),
        shape: const StadiumBorder(),
        backgroundColor: active
            ? scheme.primary.withValues(alpha: dark ? 0.24 : 0.14)
            : (dark ? _elevated(context) : const Color(0xfff1f7f3)),
        foregroundColor: scheme.primary,
        side: BorderSide(
          color: active
              ? scheme.primary
              : scheme.outlineVariant.withValues(alpha: 0.8),
        ),
      ),
      onPressed: onPressed,
      child: Text(label, style: const TextStyle(fontWeight: FontWeight.w700)),
    );

    final camItem = (
      'VIDEO',
      'videoinput',
      'Camera trên máy của bạn',
      Icons.videocam_outlined,
    );
    final micItem = ('AUDIO', 'audioinput', 'Micro', Icons.mic_outlined);
    final outItem = ('OUTPUT', 'audiooutput', 'Loa', Icons.volume_up_outlined);

    if (widget.workspace) {
      final p = preview;
      final previewBox = AspectRatio(
        aspectRatio: 16 / 10,
        child: Container(
          clipBehavior: Clip.antiAlias,
          decoration: BoxDecoration(
            color: dark ? const Color(0xff0b241b) : const Color(0xff10382a),
            borderRadius: BorderRadius.circular(14),
          ),
          child: p?.feed != null
              ? mediaView(p!.feed!)
              : Center(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      CircleAvatar(
                        radius: 22,
                        backgroundColor: Colors.white.withValues(alpha: 0.14),
                        child: const Icon(
                          Icons.videocam_outlined,
                          color: Colors.white,
                          size: 20,
                        ),
                      ),
                      const SizedBox(height: 10),
                      const Text(
                        'Camera đang tắt',
                        style: TextStyle(
                          color: Colors.white,
                          fontSize: 13,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ],
                  ),
                ),
        ),
      );
      final camControls = Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          deviceField(camItem),
          const SizedBox(height: 12),
          actionPill(
            p?.feed != null ? 'Tắt camera' : 'Thử camera',
            testing || widget.app.busy ? null : () => _togglePreview(true),
            active: p?.feed != null,
          ),
        ],
      );
      return _SettingsCard(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            const Text(
              'Thiết lập thiết bị',
              style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
            ),
            const SizedBox(height: 4),
            Text(
              'Chọn camera, micro và loa mặc định.',
              style: TextStyle(color: _muted(context), fontSize: 13),
            ),
            const SizedBox(height: 16),
            if (!widget.prejoin) ...[_assistantButton(context, widget.app), const SizedBox(height: 16)],
            if (loading)
              const Padding(
                padding: EdgeInsets.only(bottom: 12),
                child: LinearProgressIndicator(),
              ),
            if (error != null)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Text(error!, style: TextStyle(color: scheme.error)),
              ),
            LayoutBuilder(
              builder: (context, area) => area.maxWidth >= 440
                  ? Row(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        SizedBox(width: 230, child: previewBox),
                        const SizedBox(width: 18),
                        Expanded(child: camControls),
                      ],
                    )
                  : Column(
                      children: [
                        previewBox,
                        const SizedBox(height: 14),
                        camControls,
                      ],
                    ),
            ),

            const SizedBox(height: 18),
            _fieldLabel(
              micItem.$3,
              Row(
                children: [
                  Expanded(child: deviceField(micItem, withLabel: false)),
                  const SizedBox(width: 10),
                  actionPill(
                    p?.microphone == true ? 'Dừng mic' : 'Test mic',
                    testing || widget.app.busy
                        ? null
                        : () => _togglePreview(false),
                    active: p?.microphone == true,
                  ),
                ],
              ),
            ),
            const SizedBox(height: 16),
            _fieldLabel(
              outItem.$3,
              Row(
                children: [
                  Expanded(child: deviceField(outItem, withLabel: false)),
                  const SizedBox(width: 10),
                  actionPill(
                    'Test loa',
                    widget.app.busy
                        ? null
                        : () => widget.app.perform(
                            widget.app.media.enablePlayback,
                          ),
                  ),
                ],
              ),
            ),
          ],
        ),
      );
    }

    return Card(
      child: Padding(
        padding: EdgeInsets.all(widget.prejoin ? 20 : 14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            if (widget.prejoin) ...[
              Text(
                'Thiết lập thiết bị',
                style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
              ),
              const SizedBox(height: 8),
            ],
            Text(
              'Cho phép truy cập camera/micro để hiển thị đầy đủ tên thiết bị.',
              style: TextStyle(color: _muted(context), fontSize: 13),
            ),
            const SizedBox(height: 10),
            if (loading)
              const Padding(
                padding: EdgeInsets.only(bottom: 12),
                child: LinearProgressIndicator(),
              ),
            if (error != null)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Text(error!, style: TextStyle(color: scheme.error)),
              ),
            if (widget.group != _DeviceGroup.audio) ...[
              deviceField(camItem),
              if (widget.group != _DeviceGroup.camera)
                const SizedBox(height: 10),
            ],
            if (widget.group != _DeviceGroup.camera) ...[
              LayoutBuilder(builder: (context, bounds) {
                final mic = deviceField(micItem);
                final speaker = deviceField(outItem);
                if (!widget.prejoin && bounds.maxWidth >= 470 &&
                    MediaQuery.textScalerOf(context).scale(14) <= 18) {
                  return Row(children: [
                    Expanded(child: mic),
                    const SizedBox(width: 12),
                    Expanded(child: speaker),
                  ]);
                }
                return Column(children: [mic, const SizedBox(height: 10), speaker]);
              }),
            ],
            if (!widget.prejoin) ...[
              const SizedBox(height: 10),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  if (widget.group == _DeviceGroup.all && widget.app.room != null)
                    _catchUpButton(context, widget.app),
                  OutlinedButton.icon(
                    onPressed: _load,
                    icon: const Icon(Icons.refresh),
                    label: const Text('Làm mới thiết bị'),
                  ),
                  if (widget.group != _DeviceGroup.camera)
                    OutlinedButton.icon(
                      onPressed: () =>
                          widget.app.perform(widget.app.media.enablePlayback),
                      icon: const Icon(Icons.volume_up),
                      label: const Text('Bật âm thanh'),
                    ),
                ],
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class _Whiteboard extends StatefulWidget {
  final AppController app;
  final VoidCallback onClose;
  const _Whiteboard({required this.app, required this.onClose});
  @override
  State<_Whiteboard> createState() => _WhiteboardState();
}

class _WhiteboardState extends State<_Whiteboard> {
  late final VoidCallback stopPaste;
  final images = <String, ui.Image>{};
  final loadingImages = <String>{};
  @override
  void initState() {
    super.initState();
    app.boardCursor.addListener(_receivePointer);
    writable = app.canDraw;
    textFocus.addListener(() {
      if (!textFocus.hasFocus && mounted && textAnchor != null) _finishText();
    });
    stopPaste = listenBoardPaste((file) {
      if (mounted &&
          app.roomForeground &&
          ModalRoute.of(context)?.isCurrent == true &&
          FocusManager.instance.primaryFocus?.context
                  ?.findAncestorWidgetOfExactType<EditableText>() ==
              null &&
          app.canDraw &&
          !app.busy &&
          !app.recovering &&
          !sending) {
        _send(() => _paste(file));
      }
    });
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) app.boardVisible(true);
    });
    _loadImages();
  }

  @override
  void didUpdateWidget(_Whiteboard oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!app.canDraw && writable) {
      _cancelDraft();
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && app.roomForeground && !app.canDraw) {
          ScaffoldMessenger.maybeOf(context)?.showSnackBar(
            const SnackBar(
              content: Text('Quyền vẽ đã bị thu hồi. Bạn chỉ có thể xem bảng.'),
            ),
          );
        }
      });
    }
    writable = app.canDraw;
    if (!app.roomForeground) spaceHeld = false;
    _loadImages();
  }

  @override
  void dispose() {
    app.boardCursor.removeListener(_receivePointer);
    for (final timer in expiry.values) {
      timer.cancel();
    }
    pointers.dispose();
    textInput.dispose();
    textFocus.dispose();
    imageFocus.dispose();
    previewRevision.dispose();
    view.dispose();
    stopPaste();
    app.boardVisible(false);
    for (final image in images.values) {
      image.dispose();
    }
    super.dispose();
  }

  Future<void> _loadImages() async {
    if (!app.roomForeground) return;
    final needed = {
      for (final stroke in app.strokes)
        if (stroke['kind'] == 'IMAGE') stroke['text'],
    };
    for (final id in images.keys.where((id) => !needed.contains(id)).toList()) {
      images.remove(id)?.dispose();
      loadingImages.remove(id);
    }
    for (final stroke in List.of(
      app.strokes,
    ).where((s) => s['kind'] == 'IMAGE')) {
      final id = stroke['text'] as String? ?? '';
      final file = app.roomFiles.where((f) => '${f['id']}' == id).firstOrNull;
      if (file == null || images.containsKey(id) || !loadingImages.add(id)) {
        continue;
      }
      try {
        final bytes = await app.files.download(file);
        if (!mounted) return;
        final codec = await ui.instantiateImageCodec(
          bytes,
          targetWidth: 1600,
          allowUpscaling: false,
        );
        final frame = await codec.getNextFrame();
        codec.dispose();
        if (!mounted ||
            !app.strokes.any((s) => s['kind'] == 'IMAGE' && s['text'] == id)) {
          frame.image.dispose();
          loadingImages.remove(id);
          if (!mounted) return;
          continue;
        }
        setState(() => images[id] = frame.image);
      } catch (_) {
        /* Preserve the visible reference if the file is unavailable. */
      }
    }
  }

  Future<void> _paste(PickedFile image) async {
    final room = app.signal.roomId;
    if (room == null || app.databaseRoom == null) return;
    if (!app.signal.fileBackup) {
      throw const MeetingException('FILES_DISABLED', 'Quản trị viên đã tắt lưu ảnh trên máy chủ.');
    }
    if (image.size > FileService.inlineMaximum) throw const MeetingException('FILE_TOO_LARGE', 'Ảnh vượt 64 MiB.');
    final allow = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Chia sẻ ảnh bảng trắng'),
        content: const Text('Cho phép lưu ảnh trên máy chủ cho cả phòng đến khi đóng phòng?'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context), child: const Text('Hủy')),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Chia sẻ')),
        ],
      ),
    );
    if (allow != true || !mounted || room != app.signal.roomId || !app.canDraw) return;
    final file = await app.files.upload(
      app.databaseRoom!,
      room,
      image,
      transferId: newId(),
      batches: app.config?['webUploadBatches'] == true,
      current: () => mounted && room == app.signal.roomId && app.canDraw,
    );
    if (!mounted || room != app.signal.roomId || !app.canDraw) return;
    await app.refreshFiles();
    if (!mounted || room != app.signal.roomId || !app.canDraw) return;
    redo.clear();
    final center = _center;
    final half = .125 / zoom;
    final id = newId();
    await app.boardAction('WB_STROKE', {
      'id': id,
      'kind': 'IMAGE',
      'text': '${file['id']}',
      'pts': [
        center.dx - half,
        center.dy - half,
        center.dx + half,
        center.dy + half,
      ],
      'width': 2,
      'color': color,
    });
    if (!mounted || room != app.signal.roomId || !app.canDraw) return;
    setState(() {
      tool = 'SELECT';
      eraser = false;
      options = false;
      selectedImage = id;
    });
    imageFocus.requestFocus();
  }

  String? selectedImage;
  final imageFocus = FocusNode(debugLabel: 'Whiteboard image');

  KeyEventResult _imageKey(FocusNode node, KeyEvent event) {
    if (node.hasPrimaryFocus &&
        app.roomForeground &&
        textAnchor == null &&
        ModalRoute.of(context)?.isCurrent == true) {
      if (event.logicalKey == LogicalKeyboardKey.space) {
        final down = event is! KeyUpEvent;
        if (spaceHeld != down && points.isEmpty && moving == null) {
          setState(() => spaceHeld = down);
        }
        return KeyEventResult.handled;
      }
      if (event is KeyDownEvent &&
          event.logicalKey == LogicalKeyboardKey.escape) {
        setState(_cancelDraft);
        return KeyEventResult.handled;
      }
    }
    final id = selectedImage;
    if (event is! KeyDownEvent ||
        event.logicalKey != LogicalKeyboardKey.delete ||
        !node.hasPrimaryFocus ||
        id == null ||
        tool != 'SELECT' ||
        moving != null ||
        sending ||
        app.busy ||
        app.recovering ||
        !app.canDraw ||
        ModalRoute.of(context)?.isCurrent != true) {
      return KeyEventResult.ignored;
    }
    final editable = app.strokes.any(
      (s) =>
          s['id'] == id &&
          s['kind'] == 'IMAGE' &&
          (app.host || s['owner'] == app.self),
    );
    if (!editable) return KeyEventResult.ignored;
    unawaited(
      _send(() async {
        await app.boardAction('WB_ERASE', {'id': id});
        if (mounted && selectedImage == id) selectedImage = null;
      }),
    );
    return KeyEventResult.handled;
  }

  String tool = 'PEN', color = '#000000';
  int width = 4, fontSize = 24;
  bool fill = false;
  List<Offset> points = [];
  bool eraser = false, sending = false;
  AppController get app => widget.app;
  Offset _point(Offset p, Size size) =>
      Offset((p.dx / size.width).clamp(0, 1), (p.dy / size.height).clamp(0, 1));
  JsonMap _stroke() => {
    'id': newId(),
    'kind': tool,
    'color': color,
    'width': width,
    'fill': fill && (tool == 'RECT' || tool == 'ELLIPSE'),
    'eraser': eraser,
    'pts': [
      for (final p in points) ...[p.dx, p.dy],
    ],
    'layer': 'board',
  };
  final previewRevision = ValueNotifier<int>(0);

  Future<void> _send(Future<void> Function() action) async {
    if (!mounted || sending) return;
    setState(() => sending = true);
    try {
      await app.performBoardEdit(action);
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }

  Future<void> _finish() async {
    if (points.isEmpty) return;
    redo.clear();
    final stroke = _stroke();
    await _send(() async {
      final pts = stroke['pts'] as List;
      for (var i = 0; i < pts.length; i += 400) {
        if (!mounted || !app.canDraw) return;
        await app.boardAction('WB_STROKE', {
          ...stroke,
          'pts': pts.sublist(i, math.min(i + 400, pts.length)),
        });
      }
    });
    if (mounted) {
      setState(() {
        points = [];
      });
    }
  }

  final textInput = TextEditingController();
  final textFocus = FocusNode();
  Offset? textAnchor;
  JsonMap? originalText;
  late int draftSize;
  late String draftColor;

  bool spaceHeld = false, writable = false, cursorBusy = false;
  final pointers = ValueNotifier<Map<String, (Offset, String)>>({});
  final expiry = <String, Timer>{};
  final cursorClock = Stopwatch()..start();

  void _cancelDraft() {
    textAnchor = null;
    originalText = null;
    points = [];
    moving = null;
    drag = null;
    options = false;
    selectedImage = null;
    spaceHeld = false;
  }

  Future<void> _publishPointer(Offset position, Size size) async {
    if (!app.roomForeground ||
        !app.canDraw ||
        !app.boardOpen ||
        cursorBusy ||
        cursorClock.elapsedMilliseconds < 120) {
      return;
    }
    cursorClock.reset();
    cursorBusy = true;
    final p = _point(position, size);
    try {
      await app.signal.request('WB_CURSOR', {'x': p.dx, 'y': p.dy});
    } catch (_) {
      // Presence is transient. Never retry old positions after reconnecting.
    } finally {
      cursorBusy = false;
    }
  }

  void _receivePointer() {
    final data = app.boardCursor.value;
    final id = data?['participantId'];
    if (data == null || id is! String || id == app.self) return;
    final member = app.participants
        .where((p) => p['participantId'] == id)
        .firstOrNull;
    if (member == null) return;
    final p = Offset(
      (data['x'] as num).toDouble(),
      (data['y'] as num).toDouble(),
    );
    pointers.value = {
      ...pointers.value,
      id: (p, member['displayName'] as String? ?? 'Thành viên'),
    };
    expiry.remove(id)?.cancel();
    expiry[id] = Timer(const Duration(seconds: 2), () {
      expiry.remove(id);
      pointers.value = {...pointers.value}..remove(id);
    });
  }

  Widget _pointerLayer(Size size) => IgnorePointer(
    child: ValueListenableBuilder(
      valueListenable: pointers,
      builder: (_, values, child) => Stack(
        children: [
          for (final entry in values.values)
            Positioned(
              left: entry.$1.dx * size.width,
              top: entry.$1.dy * size.height,
              child: Transform.scale(
                scale: 1 / zoom,
                alignment: Alignment.topLeft,
                child: Container(
                  constraints: const BoxConstraints(maxWidth: 150),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 7,
                    vertical: 3,
                  ),
                  decoration: const BoxDecoration(
                    color: Color(0xff12664f),
                    borderRadius: BorderRadius.only(
                      topRight: Radius.circular(9),
                      bottomLeft: Radius.circular(9),
                      bottomRight: Radius.circular(9),
                    ),
                  ),
                  child: Text(
                    '↖ ${entry.$2}',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(color: Colors.white, fontSize: 13),
                  ),
                ),
              ),
            ),
        ],
      ),
    ),
  );

  void fitContent() {
    if (viewport.isEmpty) return;
    Rect? bounds;
    for (final s in app.strokes) {
      if (s['eraser'] == true) continue;
      final pts = s['pts'] as List? ?? [];
      final width = (s['width'] as num? ?? 4).toDouble();
      final pad = width / 3840;
      final ratio = viewport.width / viewport.height;
      double extra = 0, below = pad * ratio;
      if (s['kind'] == 'TEXT') {
        final measure = TextPainter(
          text: TextSpan(
            text: s['text'] as String?,
            style: TextStyle(fontSize: width),
          ),
          textDirection: TextDirection.ltr,
        )..layout();
        extra = measure.width / 1920;
        below = measure.height * ratio / 1920;
        measure.dispose();
      }
      for (int i = 0; i + 1 < pts.length; i += 2) {
        final x = (pts[i] as num).toDouble(),
            y = (pts[i + 1] as num).toDouble();
        final rect = Rect.fromLTRB(
          x - pad,
          y - pad * ratio,
          x + pad + extra,
          y + below,
        );
        bounds = bounds?.expandToInclude(rect) ?? rect;
      }
    }
    if (bounds == null) {
      resetView();
      return;
    }
    final factor =
        (minZoom *
                math.min(
                  (1 - 96 / viewport.width) / math.max(.001, bounds.width),
                  (1 - 128 / viewport.height) / math.max(.001, bounds.height),
                ))
            .clamp(minZoom, 4.0);
    view.value = _matrix(
      viewport,
      bounds.center - Offset(24 * minZoom / (factor * viewport.width), 0),
      factor,
    );
    setState(() {
      zoom = factor;
      options = false;
    });
  }

  void _editText(Offset position, Size size) {
    selectAt(position, size);
    final existing = moving?['kind'] == 'TEXT' ? moving : null;
    moving = null;
    if (existing != null && !app.host && existing['owner'] != app.self) return;
    final pts = existing?['pts'] as List?;
    draftSize = existing?['width'] as int? ?? fontSize;
    draftColor = existing?['color'] as String? ?? color;
    final px = math.max(10.0, draftSize * size.width / 1920);
    final anchor = pts == null
        ? _point(
            Offset(
              position.dx.clamp(
                visibleBoard.left + 9,
                math.max(visibleBoard.left + 9, visibleBoard.right - 231),
              ),
              (position.dy - px).clamp(
                visibleBoard.top + 7,
                math.max(
                  visibleBoard.top + 7,
                  visibleBoard.bottom - px * 1.3 - 10,
                ),
              ),
            ),
            size,
          )
        : Offset((pts[0] as num).toDouble(), (pts[1] as num).toDouble());
    final value = existing?['text'] as String? ?? '';
    textInput.value = TextEditingValue(
      text: value,
      selection: TextSelection.collapsed(offset: value.length),
    );
    setState(() {
      options = false;
      originalText = existing;
      textAnchor = anchor;
    });
    textFocus.requestFocus();
  }

  void _finishText({bool save = true}) {
    final anchor = textAnchor;
    if (!mounted || anchor == null) return;
    final existing = originalText;
    final value = textInput.text.trim();
    setState(() {
      textAnchor = null;
      originalText = null;
    });
    textFocus.unfocus();
    if (!save || !app.canDraw || value.isEmpty || value == existing?['text']) {
      return;
    }
    if (existing != null && !app.strokes.contains(existing)) return;
    redo.clear();
    _send(
      () => existing == null
          ? app.boardAction('WB_STROKE', {
              'id': newId(),
              'kind': 'TEXT',
              'text': value,
              'pts': [anchor.dx, anchor.dy],
              'width': draftSize,
              'color': draftColor,
            })
          : app.boardAction('WB_TEXT_UPDATE', {
              'id': existing['id'],
              'text': value,
              'x': anchor.dx,
              'y': anchor.dy,
            }),
    );
  }

  Widget _inlineText(Size size) {
    final anchor = textAnchor!;
    final left = math.max(0.0, anchor.dx * size.width - 9);
    final top = math.max(0.0, anchor.dy * size.height - 7);
    const outline = OutlineInputBorder(
      borderSide: BorderSide(color: Color(0xff8675ff)),
      borderRadius: BorderRadius.all(Radius.circular(4)),
    );
    return Positioned(
      left: left,
      top: top,
      child: ConstrainedBox(
        constraints: BoxConstraints(
          minWidth: math.min(240.0, size.width - left),
          maxWidth: size.width - left,
          maxHeight: size.height - top,
        ),
        child: IntrinsicWidth(
          child: CallbackShortcuts(
            bindings: {
              const SingleActivator(LogicalKeyboardKey.escape): () =>
                  _finishText(save: false),
              const SingleActivator(
                LogicalKeyboardKey.enter,
                control: true,
              ): () =>
                  _finishText(),
              const SingleActivator(LogicalKeyboardKey.enter, meta: true): () =>
                  _finishText(),
            },
            child: TextField(
              key: const ValueKey('whiteboard-text-editor'),
              controller: textInput,
              focusNode: textFocus,
              onTapOutside: (_) => _finishText(),
              maxLines: null,
              keyboardType: TextInputType.multiline,
              inputFormatters: [
                TextInputFormatter.withFunction(
                  (old, next) => next.text.length <= 200 ? next : old,
                ),
              ],
              style: TextStyle(
                color: Color(
                  int.parse('ff${draftColor.substring(1)}', radix: 16),
                ),
                fontSize: math.max(10.0, draftSize * size.width / 1920),
              ),
              decoration: const InputDecoration(
                isDense: true,
                filled: true,
                fillColor: Colors.white,
                contentPadding: EdgeInsets.symmetric(
                  horizontal: 8,
                  vertical: 6,
                ),
                enabledBorder: outline,
                focusedBorder: outline,
              ),
            ),
          ),
        ),
      ),
    );
  }

  var view = TransformationController();
  Size viewport = Size.zero;
  final redo = <JsonMap>[];
  bool options = false;
  JsonMap? moving;
  Offset? origin;
  double zoom = 1;
  // As on JavaFX, 50% fits the full normalized board in the viewport.
  static const minZoom = .5;
  Rect get visibleBoard => Rect.fromPoints(
    view.toScene(Offset.zero),
    view.toScene(viewport.bottomRight(Offset.zero)),
  );

  Matrix4 _matrix(Size area, Offset center, double factor) {
    final extent = factor / minZoom;
    final x = (.5 - center.dx * extent).clamp(1 - extent, 0.0);
    final y = (.5 - center.dy * extent).clamp(1 - extent, 0.0);
    return Matrix4.identity()
      ..translateByDouble(x * area.width, y * area.height, 0, 1)
      ..scaleByDouble(factor, factor, 1, 1);
  }

  Offset get _center => viewport.isEmpty
      ? const Offset(.5, .5)
      : _point(visibleBoard.center, viewport / minZoom);

  void _resizeViewport(Size area) {
    if (area == viewport || area.isEmpty) return;
    final old = view;
    view = TransformationController(_matrix(area, _center, zoom));
    viewport = area;
    WidgetsBinding.instance.addPostFrameCallback((_) => old.dispose());
  }

  void scale(double factor) {
    final next = (zoom * factor).clamp(minZoom, 4.0);
    view.value = _matrix(viewport, _center, next);
    setState(() => zoom = next);
  }

  void resetView() {
    view.value = _matrix(viewport, const Offset(.5, .5), 1);
    setState(() => zoom = 1);
  }

  Future<void> undoStroke() async {
    final snapshot = [...app.strokes];
    await app.boardAction('WB_UNDO');
    if (!mounted) return;
    final removed = snapshot
        .where((s) => s['id'] == app.lastBoardUndo)
        .firstOrNull;
    if (removed != null) setState(() => redo.add(removed));
  }

  Future<void> restoreStroke() async {
    final item = redo.last;
    final id = newId();
    final pts = item['pts'] as List;
    for (int i = 0; i < pts.length; i += 400) {
      if (!mounted || !app.canDraw) return;
      await app.boardAction('WB_STROKE', {
        'id': id,
        for (final k in ['kind', 'fill', 'color', 'eraser', 'width', 'text'])
          if (item[k] != null) k: item[k],
        'pts': pts.sublist(i, math.min(i + 400, pts.length)),
      });
    }
    if (mounted) setState(() => redo.remove(item));
  }

  void selectAt(Offset p, Size size) {
    origin = p;
    moving = null;
    selectedImage = null;
    for (final s in app.strokes.reversed) {
      if (!app.host && s['owner'] != app.self) continue;
      final pts = s['pts'] as List;
      if (pts.length < 2) continue;
      final a = Offset(pts[0] * size.width, pts[1] * size.height);
      if (s['kind'] == 'IMAGE' &&
          pts.length >= 4 &&
          Rect.fromPoints(
            a,
            Offset(pts[2] * size.width, pts[3] * size.height),
          ).contains(p)) {
        moving = s;
        selectedImage = s['id'] as String;
        imageFocus.requestFocus();
        break;
      }
      if (s['kind'] == 'TEXT') {
        final painter = TextPainter(
          text: TextSpan(
            text: s['text'],
            style: TextStyle(
              fontSize: math.max(10.0, (s['width'] ?? 24) * size.width / 1920),
            ),
          ),
          textDirection: TextDirection.ltr,
        )..layout(maxWidth: math.max(1, size.width - a.dx));
        final hit = (a & painter.size).inflate(4).contains(p);
        painter.dispose();
        if (hit) {
          moving = s;
          break;
        }
      }
    }
  }

  JsonMap shifted(Offset p, Size size) {
    final s = moving!;
    final pts = s['pts'] as List;
    final image = s['kind'] == 'IMAGE';
    final w = image ? pts[2] - pts[0] : 0.0, h = image ? pts[3] - pts[1] : 0.0;
    final delta = p - origin!;
    final x = (pts[0] + delta.dx / size.width).clamp(
      0.0,
      math.max(0.0, 1.0 - w),
    );
    final y = (pts[1] + delta.dy / size.height).clamp(
      0.0,
      math.max(0.0, 1.0 - h),
    );
    return {
      'id': s['id'],
      'text': s['text'],
      'x': x,
      'y': y,
      if (image) ...{'w': w, 'h': h},
    };
  }

  Offset? drag;
  JsonMap preview(JsonMap s, Size size) {
    if (s != moving || drag == null) return s;
    final m = shifted(drag!, size);
    return {
      ...s,
      'pts': [
        m['x'],
        m['y'],
        if (m['w'] != null) ...[m['x'] + m['w'], m['y'] + m['h']],
      ],
    };
  }

  Widget panel(Widget child) => Material(
    elevation: 2,
    shadowColor: Colors.black12,
    color: Theme.of(context).colorScheme.surface,
    shape: RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(16),
      side: BorderSide(color: _line(context)),
    ),
    child: Padding(padding: const EdgeInsets.all(4), child: child),
  );
  Widget button(
    String label,
    IconData icon,
    VoidCallback? action, {
    bool active = false,
  }) => IconButton(
    tooltip: label,
    onPressed: action,
    style: IconButton.styleFrom(
      backgroundColor: active ? const Color(0xff12664f) : null,
      foregroundColor: active
          ? Colors.white
          : Theme.of(context).colorScheme.onSurface,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
    ),
    icon: Icon(icon, size: 21),
  );
  bool showingColors = false;

  void toggleOptions(bool colors) => setState(() {
    options = !options || showingColors != colors;
    showingColors = colors;
  });

  Widget palette() => panel(
    Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        if (showingColors) ...[
          for (final hex in [
            '#000000',
            '#17b9ba',
            '#ff86bf',
            '#9da9ff',
            '#ffbf13',
          ])
            IconButton(
              tooltip: hex,
              style: IconButton.styleFrom(
                tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                minimumSize: const Size(32, 36),
              ),
              constraints: const BoxConstraints.tightFor(width: 32, height: 36),
              padding: EdgeInsets.zero,
              onPressed: () => setState(() => color = hex),
              icon: Icon(
                hex == color ? Icons.check_circle : Icons.circle,
                color: Color(int.parse('ff${hex.substring(1)}', radix: 16)),
                size: 24,
              ),
            ),
          if (tool == 'RECT' || tool == 'ELLIPSE')
            FilterChip(
              label: const Text('Tô đặc'),
              selected: fill,
              onSelected: (v) => setState(() => fill = v),
            ),
        ] else ...[
          if (tool == 'TEXT')
            Text(
              'Aa',
              style: TextStyle(
                fontSize: math.min(32, fontSize).toDouble(),
                color: Color(int.parse('ff${color.substring(1)}', radix: 16)),
              ),
            ),
          DropdownButton<int>(
            underline: const SizedBox(),
            value: tool == 'TEXT' ? fontSize : width,
            items: [
              for (final n
                  in tool == 'TEXT'
                      ? [10, 12, 14, 16, 18, 20, 24, 28, 32, 36, 48, 64, 72, 96]
                      : [1, 2, 3, 4, 5, 6, 8, 10, 12, 16, 20, 24, 32, 40])
                DropdownMenuItem(value: n, child: Text('$n px')),
            ],
            onChanged: (n) {
              if (n != null) {
                setState(() {
                  if (tool == 'TEXT') {
                    fontSize = n;
                  } else {
                    width = n;
                  }
                });
              }
            },
          ),
        ],
      ],
    ),
  );
  static const tools = [
    ('SELECT', Icons.near_me_outlined, 'Chọn và di chuyển chữ hoặc ảnh'),
    ('HAND', Icons.pan_tool_outlined, 'Di chuyển bảng'),
    ('PEN', Icons.edit_outlined, 'Bút vẽ'),
    ('LINE', Icons.horizontal_rule, 'Đường thẳng'),
    ('ARROW', Icons.north_east, 'Mũi tên'),
    ('RECT', Icons.crop_square, 'Hình chữ nhật'),
    ('ELLIPSE', Icons.circle_outlined, 'Hình elip'),
    ('TEXT', Icons.title, 'Văn bản'),
    ('ERASE', Icons.auto_fix_normal, 'Tẩy'),
  ];
  @override
  Widget build(BuildContext context) {
    final enabled = app.canDraw && !app.busy && !app.recovering && !sending;
    final selected = eraser ? 'ERASE' : tool;
    final hand = spaceHeld || tool == 'HAND' || !app.canDraw;
    final select = tool == 'SELECT';
    final drawing = enabled && !hand && tool != 'TEXT';
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
          child: Row(
            children: [
              Expanded(
                child: Text(
                  'Bảng trắng',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    fontWeight: FontWeight.bold,
                    fontSize: 17,
                  ),
                ),
              ),
              if (!app.canDraw)
                const Tooltip(
                  message: 'Chủ phòng đang giới hạn quyền vẽ',
                  child: Icon(Icons.visibility_outlined),
                ),
              if (app.host)
                PopupMenuButton<JsonMap>(
                  tooltip: 'Phân quyền',
                  onSelected: (v) =>
                      _send(() => app.boardAction('WB_PERMISSION', v)),
                  itemBuilder: (_) {
                    final open = app.boardPermission['open'] == true;
                    final editors =
                        app.boardPermission['editors'] as List? ?? [];
                    return [
                      CheckedPopupMenuItem(
                        value: {'open': !open},
                        checked: open,
                        child: const Text('Cho phép mọi người vẽ'),
                      ),
                      for (final p in app.participants)
                        if (p['participantId'] != app.self)
                          CheckedPopupMenuItem(
                            enabled: !open,
                            checked: editors.contains(p['participantId']),
                            value: {
                              'targetParticipantId': p['participantId'],
                              'allowed': !editors.contains(p['participantId']),
                            },
                            child: Text(
                              p['displayName'] as String? ?? 'Thành viên',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                    ];
                  },
                  child: Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 7,
                    ),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(12),
                      border: Border.all(color: _muted(context)),
                    ),
                    child: const Row(
                      children: [
                        Icon(Icons.people_outline, size: 19),
                        Text(' Phân quyền'),
                      ],
                    ),
                  ),
                ),
              button('Đặt lại góc nhìn', Icons.restart_alt, resetView),
              button('Đóng bảng', Icons.close, widget.onClose),
            ],
          ),
        ),
        Expanded(
          child: LayoutBuilder(
            builder: (context, c) {
              _resizeViewport(c.biggest);
              final size = c.biggest / minZoom;
              return Stack(
                clipBehavior: Clip.hardEdge,
                children: [
                  Positioned.fill(
                    child: InteractiveViewer(
                      transformationController: view,
                      panEnabled: hand,
                      scaleEnabled: false,
                      constrained: false,
                      minScale: minZoom,
                      maxScale: 4,
                      child: SizedBox.fromSize(
                        size: size,
                        child: Stack(
                          fit: StackFit.expand,
                          children: [
                            Listener(
                              onPointerHover: (e) =>
                                  _publishPointer(e.localPosition, size),
                              onPointerMove: (e) =>
                                  _publishPointer(e.localPosition, size),
                              child: GestureDetector(
                                behavior: HitTestBehavior.opaque,
                                dragStartBehavior: select
                                    ? DragStartBehavior.down
                                    : DragStartBehavior.start,
                                onTapDown: (_) => imageFocus.requestFocus(),
                                onTapUp: enabled && !hand
                                    ? (d) {
                                        if (tool == 'TEXT') {
                                          _editText(d.localPosition, size);
                                        } else if (select) {
                                          setState(() {
                                            selectAt(d.localPosition, size);
                                            moving = null;
                                          });
                                        } else {
                                          setState(() => options = false);
                                        }
                                      }
                                    : null,
                                onPanStart: !drawing
                                    ? null
                                    : (d) => setState(() {
                                        options = false;
                                        if (select) {
                                          selectAt(d.localPosition, size);
                                          return;
                                        }
                                        final p = _point(d.localPosition, size);
                                        points = tool == 'PEN' ? [p] : [p, p];
                                      }),
                                onPanUpdate: !drawing
                                    ? null
                                    : (d) {
                                        if (select) {
                                          drag = d.localPosition;
                                          previewRevision.value++;
                                          return;
                                        }
                                        final p = _point(d.localPosition, size);
                                        if (tool == 'PEN') {
                                          if (points.length < 2000 &&
                                              (points.isEmpty ||
                                                  (p - points.last).distance >
                                                      .0005)) {
                                            points.add(p);
                                          }
                                        } else if (points.length > 1) {
                                          points[1] = p;
                                        }
                                        previewRevision.value++;
                                      },
                                onPanEnd: !drawing
                                    ? null
                                    : (_) async {
                                        if (!select) {
                                          _finish();
                                          return;
                                        }
                                        if (moving != null && drag != null) {
                                          final body = shifted(drag!, size);
                                          await _send(
                                            () => app.boardAction(
                                              'WB_TEXT_UPDATE',
                                              body,
                                            ),
                                          );
                                          if (!mounted) return;
                                        }
                                        setState(() {
                                          moving = null;
                                          drag = null;
                                        });
                                      },
                                onPanCancel: !drawing
                                    ? null
                                    : () => setState(() {
                                        points = [];
                                        moving = null;
                                        drag = null;
                                      }),
                                child: Focus(
                                  focusNode: imageFocus,
                                  onFocusChange: (focused) {
                                    if (!focused && mounted && spaceHeld) {
                                      setState(() => spaceHeld = false);
                                    }
                                  },
                                  skipTraversal: true,
                                  onKeyEvent: _imageKey,
                                  child: Stack(
                                    fit: StackFit.expand,
                                    children: [
                                      RepaintBoundary(
                                        child: CustomPaint(
                                          painter: _BoardPainter(
                                            originalText == null &&
                                                    moving == null
                                                ? app.strokes
                                                : [
                                                    for (final s in app.strokes)
                                                      if (s != originalText &&
                                                          s != moving)
                                                        s,
                                                  ],
                                            images,
                                            select && app.canDraw
                                                ? selectedImage
                                                : null,
                                            revision: app.boardRevision,
                                            excluded: originalText ?? moving,
                                          ),
                                        ),
                                      ),
                                      RepaintBoundary(
                                        child: ValueListenableBuilder<int>(
                                          valueListenable: previewRevision,
                                          builder: (context, revision, child) =>
                                              CustomPaint(
                                                painter: _BoardPainter(
                                                  [
                                                    if (moving != null)
                                                      preview(moving!, size),
                                                    if (points.isNotEmpty)
                                                      _stroke(),
                                                  ],
                                                  images,
                                                  selectedImage,
                                                  draft: true,
                                                ),
                                              ),
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            ),
                            _pointerLayer(size),
                            if (textAnchor != null) ...[
                              const AbsorbPointer(),
                              _inlineText(size),
                            ],
                          ],
                        ),
                      ),
                    ),
                  ),
                  if (!app.canDraw)
                    Positioned(
                      left: 10,
                      top: 8,
                      child: panel(
                        const Tooltip(
                          message: 'Chỉ xem · Kéo để di chuyển',
                          child: Padding(
                            padding: EdgeInsets.all(8),
                            child: Icon(Icons.pan_tool_outlined),
                          ),
                        ),
                      ),
                    ),
                  if (app.canDraw) ...[
                    Positioned(
                      left: 10,
                      top: 8,
                      child: panel(
                        Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            button(
                              'Hoàn tác nét của bạn',
                              Icons.undo,
                              enabled ? () => _send(undoStroke) : null,
                            ),
                            button(
                              'Làm lại',
                              Icons.redo,
                              enabled && redo.isNotEmpty
                                  ? () => _send(restoreStroke)
                                  : null,
                            ),
                          ],
                        ),
                      ),
                    ),
                    Positioned(
                      left: 10,
                      top: 64,
                      bottom: 62,
                      child: Align(
                        alignment: Alignment.centerLeft,
                        child: panel(
                          SingleChildScrollView(
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                for (final t in tools)
                                  button(
                                    t.$3,
                                    t.$2,
                                    () => setState(() {
                                      imageFocus.requestFocus();
                                      options = false;
                                      eraser = t.$1 == 'ERASE';
                                      selectedImage = null;
                                      tool = eraser ? 'PEN' : t.$1;
                                    }),
                                    active: selected == t.$1,
                                  ),
                                button(
                                  'Chèn ảnh',
                                  Icons.add_photo_alternate_outlined,
                                  enabled
                                      ? () => _send(() async {
                                          final file = await pickFile(
                                            FileService.inlineMaximum,
                                          );
                                          if (file == null || !mounted) return;
                                          if (!file.mimeType.startsWith(
                                            'image/',
                                          )) {
                                            throw const MeetingException(
                                              'INVALID_IMAGE',
                                            );
                                          }
                                          await _paste(file);
                                        })
                                      : null,
                                ),
                                if (!hand && !select && !eraser)
                                  IconButton(
                                    tooltip: 'Màu nét',
                                    onPressed: () => toggleOptions(true),
                                    icon: Icon(
                                      Icons.circle,
                                      size: 21,
                                      color: Color(
                                        int.parse(
                                          'ff${color.substring(1)}',
                                          radix: 16,
                                        ),
                                      ),
                                    ),
                                  ),
                                if (!hand && !select)
                                  button(
                                    tool == 'TEXT' ? 'Cỡ chữ' : 'Độ dày nét',
                                    Icons.line_weight,
                                    () => toggleOptions(false),
                                  ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                    if (options && !hand && !select)
                      Positioned(
                        left: 74,
                        bottom: math.max(62.0, (c.maxHeight - 528) / 2),
                        right: 6,
                        child: Align(
                          alignment: Alignment.centerLeft,
                          child: SingleChildScrollView(
                            scrollDirection: Axis.horizontal,
                            child: palette(),
                          ),
                        ),
                      ),
                  ],
                  Positioned(
                    left: 10,
                    bottom: 8,
                    child: panel(
                      Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          button('Thu nhỏ', Icons.remove, () => scale(.8)),
                          TextButton(
                            onPressed: resetView,
                            child: Text('${(zoom * 100).round()}%'),
                          ),
                          button('Phóng to', Icons.add, () => scale(1.25)),
                          button(
                            'Vừa nội dung',
                            Icons.fit_screen_outlined,
                            fitContent,
                          ),
                        ],
                      ),
                    ),
                  ),
                  if (app.host)
                    Positioned(
                      right: 10,
                      bottom: 8,
                      child: panel(
                        TextButton.icon(
                          style: TextButton.styleFrom(
                            foregroundColor: Theme.of(context)
                                .colorScheme
                                .error,
                          ),
                          label: c.maxWidth < 360
                              ? const SizedBox.shrink()
                              : const Text('Xóa hết'),
                          onPressed: app.busy
                              ? null
                              : () async {
                                  final clear = await showDialog<bool>(
                                    context: context,
                                    builder: (context) => AlertDialog(
                                      title: const Text('Xóa bảng trắng?'),
                                      content: const Text(
                                        'Nội dung bảng sẽ được xóa cho mọi người.',
                                      ),
                                      actions: [
                                        TextButton(
                                          onPressed: () =>
                                              Navigator.pop(context),
                                          child: const Text('Hủy'),
                                        ),
                                        FilledButton(
                                          onPressed: () =>
                                              Navigator.pop(context, true),
                                          child: const Text('Xóa bảng'),
                                        ),
                                      ],
                                    ),
                                  );
                                  if (clear == true) {
                                    redo.clear();
                                    await _send(
                                      () => app.boardAction('WB_CLEAR'),
                                    );
                                  }
                                },
                          icon: const Icon(
                            Icons.delete_outline,
                            semanticLabel: 'Xóa hết',
                          ),
                        ),
                      ),
                    ),
                ],
              );
            },
          ),
        ),
      ],
    );
  }
}

class _BoardPainter extends CustomPainter {
  final List<JsonMap> strokes;
  final Map<String, ui.Image> images;
  final String? selectedImage;
  final int revision, imageCount;
  final JsonMap? excluded;
  final bool draft;
  _BoardPainter(
    this.strokes,
    this.images,
    this.selectedImage, {
    this.revision = -1,
    this.excluded,
    this.draft = false,
  }) : imageCount = images.length;
  @override
  void paint(Canvas canvas, Size size) {
    if (!draft) {
      canvas.drawColor(Colors.white, BlendMode.src);
      final dot = Paint()..color = const Color(0xffcbdcd6);
      for (double x = 16; x < size.width; x += 24) {
        for (double y = 16; y < size.height; y += 24) {
          canvas.drawCircle(Offset(x, y), .7, dot);
        }
      }
    }
    for (final stroke in strokes) {
      final raw = stroke['pts'] as List? ?? [];
      final points = <Offset>[
        for (var i = 0; i + 1 < raw.length; i += 2)
          Offset(
            (raw[i] as num).toDouble() * size.width,
            (raw[i + 1] as num).toDouble() * size.height,
          ),
      ];
      if (points.isEmpty) continue;
      final paint = Paint()
        ..color = stroke['eraser'] == true
            ? Colors.white
            : Color(
                int.tryParse(
                      'ff${(stroke['color'] as String? ?? '#1f2430').replaceFirst('#', '')}',
                      radix: 16,
                    ) ??
                    0xff1f2430,
              )
        ..strokeWidth = math.max(
          1.0,
          (stroke['width'] as num? ?? 3) * size.width / 1920,
        )
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round
        ..style = stroke['fill'] == true
            ? PaintingStyle.fill
            : PaintingStyle.stroke;
      final kind = stroke['kind'];
      if (kind == 'IMAGE' &&
          selectedImage == stroke['id'] &&
          points.length > 1) {
        canvas.drawRect(
          Rect.fromPoints(points.first, points.last).inflate(2),
          Paint()
            ..color = const Color(0xff6854db)
            ..style = PaintingStyle.stroke
            ..strokeWidth = 2,
        );
      }
      if (kind == 'IMAGE' &&
          images.containsKey(stroke['text']) &&
          points.length > 1) {
        final image = images[stroke['text']]!;
        paintImage(
          canvas: canvas,
          image: image,
          rect: Rect.fromPoints(points.first, points.last),
          fit: BoxFit.contain,
        );
      } else if (kind == 'TEXT' || kind == 'IMAGE') {
        final tp = TextPainter(
          text: TextSpan(
            text: kind == 'IMAGE'
                ? '▧ Tệp #${stroke['text']}'
                : stroke['text'] as String? ?? '',
            style: TextStyle(
              color: paint.color,
              fontSize: kind == 'IMAGE'
                  ? 16
                  : math.max(10.0, paint.strokeWidth),
            ),
          ),
          textDirection: TextDirection.ltr,
        )..layout(maxWidth: math.max(1, size.width - points.first.dx));
        tp.paint(canvas, points.first);
        tp.dispose();
      } else if (points.length == 1) {
        canvas.drawCircle(
          points.first,
          paint.strokeWidth / 2,
          paint..style = PaintingStyle.fill,
        );
      } else if (kind == 'RECT' || kind == 'ELLIPSE') {
        final rect = Rect.fromPoints(points.first, points.last);
        if (kind == 'RECT') {
          canvas.drawRect(rect, paint);
        } else {
          canvas.drawOval(rect, paint);
        }
      } else {
        final path = Path()..moveTo(points.first.dx, points.first.dy);
        for (final p in points.skip(1)) {
          path.lineTo(p.dx, p.dy);
        }
        canvas.drawPath(path, paint);
        if (kind == 'ARROW') {
          final end = points.last,
              angle = math.atan2(
                end.dy - points.first.dy,
                end.dx - points.first.dx,
              );
          for (final delta in [-.5, .5]) {
            canvas.drawLine(
              end,
              end -
                  Offset(math.cos(angle + delta), math.sin(angle + delta)) * 16,
              paint,
            );
          }
        }
      }
    }
  }

  @override
  bool shouldRepaint(_BoardPainter oldDelegate) =>
      draft ||
      revision != oldDelegate.revision ||
      imageCount != oldDelegate.imageCount ||
      excluded != oldDelegate.excluded ||
      selectedImage != oldDelegate.selectedImage ||
      !identical(strokes, oldDelegate.strokes);
}
