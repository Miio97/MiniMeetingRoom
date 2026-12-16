part of 'meeting_app.dart';

enum _DeviceGroup { all, audio, camera }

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
  @override
  void initState() {
    super.initState();
    _load();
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
  Widget build(BuildContext context) => Card(
    child: Padding(
      padding: const EdgeInsets.all(20),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        mainAxisSize: MainAxisSize.min,
        children: [
          if (widget.workspace) ...[
            _fieldLabel('Giao diện', _themeSelector(widget.app)),
            const SizedBox(height: 20),
          ],
          if (widget.prejoin)
            Text(
              'Thiết bị',
              style: TextStyle(
                fontSize: widget.prejoin ? 13 : 20,
                fontWeight: FontWeight.bold,
              ),
            ),
          if (widget.prejoin) const SizedBox(height: 8),
          Text(
            'Cho phép truy cập camera/micro để hiển thị đầy đủ tên thiết bị.',
            style: TextStyle(color: _muted(context)),
          ),
          const SizedBox(height: 20),
          if (loading) const LinearProgressIndicator(),
          if (error != null)
            Text(
              error!,
              style: TextStyle(color: Theme.of(context).colorScheme.error),
            ),
          for (final item in [
            if (widget.group != _DeviceGroup.audio)
              (
                'VIDEO',
                'videoinput',
                'Camera trên máy của bạn',
                Icons.videocam_outlined,
              ),
            if (widget.group != _DeviceGroup.camera) ...[
              ('AUDIO', 'audioinput', 'Micro', Icons.mic_outlined),
              ('OUTPUT', 'audiooutput', 'Loa', Icons.volume_up_outlined),
            ],
          ]) ...[
            _fieldLabel(
              item.$3,
              DropdownButtonFormField<String>(
                autofocus:
                    widget.group != _DeviceGroup.all && item.$1 != 'OUTPUT',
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
                decoration: InputDecoration(fillColor: _elevated(context)),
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
                      child: Text(
                        device.label,
                        overflow: TextOverflow.ellipsis,
                      ),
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
              ),
            ),
            const SizedBox(height: 16),
          ],
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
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
      ),
    ),
  );
}

class _DocumentEditor extends StatefulWidget {
  final AppController app;
  final VoidCallback? onClose;
  const _DocumentEditor({required this.app, this.onClose});
  @override
  State<_DocumentEditor> createState() => _DocumentEditorState();
}

class _DocumentEditorState extends State<_DocumentEditor> {
  JsonMap get initial => widget.app.documentDraft ?? widget.app.document;
  late final title = TextEditingController(
    text: initial['title'] as String? ?? '',
  );
  late final text = TextEditingController(
    text: initial['text'] as String? ?? '',
  );
  late int revision = initial['revision'] as int? ?? 0;
  late bool dirty = widget.app.documentDraft != null;
  void _changed() {
    widget.app.documentDraft = {
      'title': title.text,
      'text': text.text,
      'revision': revision,
    };
    setState(() => dirty = true);
  }

  @override
  void dispose() {
    title.dispose();
    text.dispose();
    super.dispose();
  }

  void _reload() {
    widget.app.documentDraft = null;
    setState(() {
      title.text = widget.app.document['title'] as String? ?? '';
      text.text = widget.app.document['text'] as String? ?? '';
      revision = widget.app.document['revision'] as int? ?? 0;
      dirty = false;
    });
  }

  @override
  void didUpdateWidget(_DocumentEditor oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!dirty && revision != widget.app.document['revision']) {
      title.text = widget.app.document['title'] as String? ?? '';
      text.text = widget.app.document['text'] as String? ?? '';
      revision = widget.app.document['revision'] as int? ?? 0;
    }
  }

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.all(16),
    child: Column(
      children: [
        if (widget.onClose != null) ...[
          Row(
            children: [
              const Expanded(
                child: Text(
                  'Tài liệu trong phòng họp',
                  style: TextStyle(fontSize: 20, fontWeight: FontWeight.w700),
                ),
              ),
              IconButton(
                tooltip: 'Đóng tài liệu',
                onPressed: widget.onClose,
                icon: const Icon(Icons.close),
              ),
            ],
          ),
          Align(
            alignment: Alignment.centerLeft,
            child: Text(
              'Lưu cho cả phòng để chia sẻ ghi chú và biên bản cuộc họp.',
              style: TextStyle(fontSize: 12, color: _muted(context)),
            ),
          ),
          const SizedBox(height: 12),
        ],
        if (revision != widget.app.document['revision']) ...[
          const Text('Có bản cập nhật mới. Bản nháp của bạn đang được giữ.'),
          TextButton(
            onPressed: _reload,
            child: const Text('Bỏ bản nháp và tải bản mới'),
          ),
        ],
        TextField(
          controller: title,
          maxLength: 120,
          decoration: const InputDecoration(
            labelText: 'Tiêu đề',
            counterText: '',
          ),
          onChanged: (_) => _changed(),
        ),
        const SizedBox(height: 12),
        Expanded(
          child: TextField(
            controller: text,
            expands: true,
            maxLines: null,
            minLines: null,
            maxLength: 16000,
            textAlignVertical: TextAlignVertical.top,
            decoration: const InputDecoration(
              hintText: 'Ghi chú, chương trình họp, các bước tiếp theo…',
              counterText: '',
            ),
            onChanged: (_) => _changed(),
          ),
        ),
        const SizedBox(height: 12),
        FilledButton.icon(
          onPressed:
              widget.app.busy ||
                  !dirty ||
                  revision != widget.app.document['revision']
              ? null
              : () async {
                  await widget.app.perform(
                    () => widget.app.saveDocument(
                      title.text.trim(),
                      text.text,
                      revision,
                    ),
                  );
                  if (mounted && widget.app.error == null) _reload();
                },
          icon: const Icon(Icons.save_outlined),
          label: const Text('Lưu cho mọi người'),
        ),
      ],
    ),
  );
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
    textFocus.addListener(() {
      if (!textFocus.hasFocus && mounted && textAnchor != null) _finishText();
    });
    stopPaste = listenBoardPaste((file) {
      if (mounted &&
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
    if (!app.canDraw) {
      textAnchor = null;
      originalText = null;
    }
    _loadImages();
  }

  @override
  void dispose() {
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
    for (final stroke in app.strokes.where((s) => s['kind'] == 'IMAGE')) {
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
        if (!mounted) {
          frame.image.dispose();
          return;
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
    final file = await app.files.upload(
      app.databaseRoom!,
      room,
      image,
      transferId: newId(),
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

  String tool = 'PEN', color = '#103d30';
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
  bool options = true;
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
      backgroundColor: active ? _lime : null,
      foregroundColor: active ? _ink : Theme.of(context).colorScheme.onSurface,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
    ),
    icon: Icon(icon, size: 21),
  );
  Widget palette() => panel(
    Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        if (!eraser)
          for (final hex in [
            '#103d30',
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
        const SizedBox(width: 8),
        const Icon(Icons.line_weight, size: 18),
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
    final index = tools.indexWhere((t) => t.$1 == selected);
    final hand = tool == 'HAND' || !app.canDraw;
    final select = tool == 'SELECT';
    final drawing = enabled && !hand && tool != 'TEXT';
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
          child: Row(
            children: [
              Container(
                padding: const EdgeInsets.all(6),
                decoration: BoxDecoration(
                  color: _lime,
                  borderRadius: BorderRadius.circular(9),
                ),
                child: const Icon(
                  Icons.videocam_rounded,
                  color: _ink,
                  size: 19,
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  'Bảng trắng${MediaQuery.sizeOf(context).width > 760 ? '   |   ${app.room?['name'] ?? 'Họp nhóm'}' : ''}',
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
                PopupMenuButton<bool>(
                  tooltip: 'Phân quyền',
                  onSelected: (v) => _send(
                    () => app.boardAction('WB_PERMISSION', {'open': v}),
                  ),
                  itemBuilder: (_) => [
                    CheckedPopupMenuItem(
                      value: app.boardPermission['open'] != true,
                      checked: app.boardPermission['open'] == true,
                      child: const Text('Cho phép mọi người vẽ'),
                    ),
                  ],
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
              PopupMenuButton<int>(
                tooltip: 'Tùy chọn bảng',
                onSelected: (_) => resetView(),
                itemBuilder: (_) => [
                  const PopupMenuItem(
                    value: 1,
                    child: Text('Đặt lại góc nhìn'),
                  ),
                ],
              ),
              button('Đóng bảng', Icons.close, widget.onClose),
            ],
          ),
        ),
        Expanded(
          child: LayoutBuilder(
            builder: (context, c) {
              _resizeViewport(c.biggest);
              final size = c.biggest / minZoom;
              final compact = c.maxHeight < 662;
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
                            GestureDetector(
                              behavior: HitTestBehavior.opaque,
                              dragStartBehavior: select
                                  ? DragStartBehavior.down
                                  : DragStartBehavior.start,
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
                                skipTraversal: true,
                                onKeyEvent: _imageKey,
                                child: RepaintBoundary(
                                  child: ValueListenableBuilder<int>(
                                    valueListenable: previewRevision,
                                    builder: (context, revision, child) =>
                                        CustomPaint(
                                          size: size,
                                          painter: _BoardPainter(
                                            [
                                              for (final s in app.strokes)
                                                if (s != originalText)
                                                  preview(s, size),
                                              if (points.isNotEmpty) _stroke(),
                                            ],
                                            images,
                                            select && app.canDraw
                                                ? selectedImage
                                                : null,
                                          ),
                                        ),
                                  ),
                                ),
                              ),
                            ),
                            if (textAnchor != null) ...[
                              const AbsorbPointer(),
                              _inlineText(size),
                            ],
                          ],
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
                                      options =
                                          t.$1 != 'HAND' &&
                                          t.$1 != 'SELECT' &&
                                          (selected != t.$1 || !options);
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
                                            FileService.maximum,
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
                                if (!hand && !select)
                                  button(
                                    'Màu và độ dày nét',
                                    Icons.line_weight,
                                    () => setState(() => options = !options),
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
                        top: compact
                            ? math.min(
                                math.max(4.0, c.maxHeight - 69),
                                64.0 + index * 48,
                              )
                            : math.min(
                                c.maxHeight - 65,
                                math.max(
                                  64.0,
                                  (c.maxHeight - 528) / 2 + index * 48,
                                ),
                              ),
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
                          label: const Text('Xóa hết'),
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
                          icon: const Icon(Icons.delete_outline),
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
  _BoardPainter(this.strokes, this.images, this.selectedImage);
  @override
  void paint(Canvas canvas, Size size) {
    canvas.drawColor(Colors.white, BlendMode.src);
    final dot = Paint()..color = const Color(0xffcbdcd6);
    for (double x = 16; x < size.width; x += 24) {
      for (double y = 16; y < size.height; y += 24) {
        canvas.drawCircle(Offset(x, y), .7, dot);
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
  bool shouldRepaint(_BoardPainter oldDelegate) => true;
}
