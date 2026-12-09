part of 'meeting_app.dart';

class _DeviceSettings extends StatefulWidget {
  final AppController app;
  final bool workspace;
  final bool prejoin;
  const _DeviceSettings({
    required this.app,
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
          if (!widget.workspace)
            Text(
              widget.prejoin ? 'THIẾT LẬP THIẾT BỊ' : 'Âm thanh & camera',
              style: TextStyle(
                fontSize: widget.prejoin ? 13 : 20,
                fontWeight: FontWeight.bold,
              ),
            ),
          if (!widget.workspace) const SizedBox(height: 8),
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
            (
              'VIDEO',
              'videoinput',
              'Camera trên máy của bạn',
              Icons.videocam_outlined,
            ),
            ('AUDIO', 'audioinput', 'Microphone', Icons.mic_outlined),
            ('OUTPUT', 'audiooutput', 'Loa', Icons.volume_up_outlined),
          ]) ...[
            _fieldLabel(
              item.$3,
              DropdownButtonFormField<String>(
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
  const _Whiteboard({required this.app});
  @override
  State<_Whiteboard> createState() => _WhiteboardState();
}

class _WhiteboardState extends State<_Whiteboard> {
  final boardKey = GlobalKey();
  final images = <String, ui.Image>{};
  final loadingImages = <String>{};
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) app.boardVisible(true);
    });
    _loadImages();
  }

  @override
  void didUpdateWidget(_Whiteboard oldWidget) {
    super.didUpdateWidget(oldWidget);
    _loadImages();
  }

  @override
  void dispose() {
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

  Future<void> _insertImage() async {
    await app.perform(app.refreshFiles);
    if (!mounted) return;
    final file = await showDialog<JsonMap>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Chèn ảnh từ tệp trong phòng'),
        content: SizedBox(
          width: 420,
          height: 300,
          child: AnimatedBuilder(
            animation: app,
            builder: (context, _) {
              final files = app.roomFiles
                  .where(
                    (f) =>
                        '${f['mimeType']}'.startsWith('image/') ||
                        RegExp(
                          r'\.(png|jpe?g|gif|webp)$',
                          caseSensitive: false,
                        ).hasMatch('${f['originalName']}'),
                  )
                  .toList();
              return files.isEmpty
                  ? const Center(
                      child: Text(
                        'Chưa có ảnh. Tải ảnh lên để chèn vào bảng trắng.',
                      ),
                    )
                  : ListView(
                      children: [
                        for (final f in files)
                          ListTile(
                            leading: const Icon(Icons.image_outlined),
                            title: Text('${f['originalName']}'),
                            onTap: () => Navigator.pop(context, f),
                          ),
                      ],
                    );
            },
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('Hủy'),
          ),
          AnimatedBuilder(
            animation: app,
            builder: (context, _) => FilledButton.icon(
              onPressed: app.busy || !app.signal.serverFiles
                  ? null
                  : () => app.perform(app.chooseUpload),
              icon: const Icon(Icons.upload_file),
              label: const Text('Tải ảnh lên'),
            ),
          ),
        ],
      ),
    );
    if (file != null) {
      await app.perform(
        () => app.boardAction('WB_STROKE', {
          'id': newId(),
          'kind': 'IMAGE',
          'text': '${file['id']}',
          'pts': [.1, .1, .6, .6],
          'width': 2,
          'color': color,
        }),
      );
    }
  }

  String tool = 'PEN', color = '#6350d8';
  double width = 3;
  List<Offset> points = [];
  bool eraser = false, sending = false;
  AppController get app => widget.app;
  Offset _point(Offset p, Size size) =>
      Offset((p.dx / size.width).clamp(0, 1), (p.dy / size.height).clamp(0, 1));
  JsonMap _stroke() => {
    'id': newId(),
    'kind': tool,
    'color': color,
    'width': width.round(),
    'eraser': eraser,
    'pts': [
      for (final p in points) ...[p.dx, p.dy],
    ],
    'layer': 'board',
  };
  Future<void> _finish() async {
    if (points.isEmpty) return;
    final stroke = _stroke();
    setState(() => sending = true);
    await app.perform(() async {
      final pts = stroke['pts'] as List;
      for (var i = 0; i < pts.length; i += 400) {
        await app.boardAction('WB_STROKE', {
          ...stroke,
          'pts': pts.sublist(i, math.min(i + 400, pts.length)),
        });
      }
    });
    if (mounted) {
      setState(() {
        points = [];
        sending = false;
      });
    }
  }

  Future<void> _addText(Offset p) async {
    final input = TextEditingController();
    final accepted = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Thêm văn bản'),
        content: TextField(
          controller: input,
          autofocus: true,
          maxLength: 200,
          decoration: const InputDecoration(hintText: 'Nhập nội dung'),
          onSubmitted: (_) => Navigator.pop(context, true),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('Hủy'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Thêm'),
          ),
        ],
      ),
    );
    final value = input.text.trim();
    await Future<void>.delayed(const Duration(milliseconds: 250));
    input.dispose();
    if (accepted == true && value.isNotEmpty) {
      await app.perform(
        () => app.boardAction('WB_STROKE', {
          'id': newId(),
          'kind': 'TEXT',
          'text': value,
          'pts': [p.dx, p.dy],
          'width': 24,
          'color': color,
        }),
      );
    }
  }

  Future<void> _export() async {
    final boundary =
        boardKey.currentContext?.findRenderObject() as RenderRepaintBoundary?;
    if (boundary == null) return;
    await app.perform(() async {
      final image = await boundary.toImage(pixelRatio: 2);
      try {
        final bytes = await image.toByteData(format: ui.ImageByteFormat.png);
        if (bytes != null) {
          await saveFile('bang-trang.png', bytes.buffer.asUint8List());
        }
      } finally {
        image.dispose();
      }
    });
  }

  @override
  Widget build(BuildContext context) => Column(
    children: [
      Container(
        padding: const EdgeInsets.all(10),
        child: Wrap(
          spacing: 6,
          runSpacing: 6,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            const Padding(
              padding: EdgeInsets.only(right: 12),
              child: Text(
                'Bảng trắng',
                style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
              ),
            ),
            for (final t in [
              ('PEN', Icons.edit_outlined, 'Bút vẽ'),
              ('LINE', Icons.horizontal_rule, 'Đường thẳng'),
              ('ARROW', Icons.north_east, 'Mũi tên'),
              ('RECT', Icons.crop_square, 'Hình chữ nhật'),
              ('ELLIPSE', Icons.circle_outlined, 'Hình elip'),
              ('TEXT', Icons.title, 'Văn bản'),
            ])
              IconButton(
                tooltip: t.$3,
                isSelected: tool == t.$1 && !eraser,
                onPressed: () => setState(() {
                  tool = t.$1;
                  eraser = false;
                }),
                icon: Icon(t.$2),
                selectedIcon: Icon(t.$2, color: _accent),
              ),
            IconButton(
              tooltip: 'Tẩy',
              isSelected: eraser,
              onPressed: () => setState(() {
                eraser = !eraser;
                tool = 'PEN';
              }),
              icon: const Icon(Icons.auto_fix_normal),
            ),
            for (final hex in [
              '#6350d8',
              '#008575',
              '#1f2430',
              '#c93546',
              '#e8a317',
            ])
              IconButton(
                tooltip: 'Màu $hex',
                onPressed: () => setState(() => color = hex),
                icon: Container(
                  width: 20,
                  height: 20,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: Color(int.parse('ff${hex.substring(1)}', radix: 16)),
                    border: color == hex
                        ? Border.all(color: _muted(context), width: 3)
                        : null,
                  ),
                ),
              ),
            SizedBox(
              width: 90,
              child: Slider(
                value: width,
                min: 1,
                max: 16,
                label: '${width.round()} px',
                onChanged: (v) => setState(() => width = v),
              ),
            ),
            IconButton(
              tooltip: 'Hoàn tác nét của bạn',
              onPressed: !app.canDraw || app.busy
                  ? null
                  : () => app.perform(() => app.boardAction('WB_UNDO')),
              icon: const Icon(Icons.undo),
            ),
            if (app.host)
              IconButton(
                tooltip: 'Xóa bảng trắng',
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
                                onPressed: () => Navigator.pop(context),
                                child: const Text('Hủy'),
                              ),
                              FilledButton(
                                onPressed: () => Navigator.pop(context, true),
                                child: const Text('Xóa bảng'),
                              ),
                            ],
                          ),
                        );
                        if (clear == true) {
                          await app.perform(() => app.boardAction('WB_CLEAR'));
                        }
                      },
                icon: const Icon(Icons.delete_outline),
              ),
            IconButton(
              tooltip: 'Chèn ảnh',
              onPressed: app.canDraw && !app.busy ? _insertImage : null,
              icon: const Icon(Icons.image_outlined),
            ),
            IconButton(
              tooltip: 'Lưu bảng trắng PNG',
              onPressed: app.busy ? null : _export,
              icon: const Icon(Icons.download_outlined),
            ),
            if (app.host)
              FilterChip(
                label: const Text('Cho phép mọi người vẽ'),
                selected: app.boardPermission['open'] == true,
                onSelected: app.busy
                    ? null
                    : (v) => app.perform(
                        () => app.boardAction('WB_PERMISSION', {'open': v}),
                      ),
              ),
          ],
        ),
      ),
      if (!app.canDraw)
        const Padding(
          padding: EdgeInsets.all(8),
          child: Text(
            'Chủ phòng đang giới hạn quyền vẽ. Bạn vẫn có thể xem bảng.',
          ),
        ),
      Expanded(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
          child: ClipRRect(
            borderRadius: BorderRadius.circular(12),
            child: LayoutBuilder(
              builder: (context, c) {
                final size = Size(c.maxWidth, c.maxHeight);
                final enabled =
                    app.canDraw && !app.busy && !app.recovering && !sending;
                return GestureDetector(
                  behavior: HitTestBehavior.opaque,
                  onTapUp: enabled && tool == 'TEXT'
                      ? (d) => _addText(_point(d.localPosition, size))
                      : null,
                  onPanStart: !enabled || tool == 'TEXT'
                      ? null
                      : (d) => setState(() {
                          final p = _point(d.localPosition, size);
                          points = tool == 'PEN' ? [p] : [p, p];
                        }),
                  onPanUpdate: !enabled || tool == 'TEXT'
                      ? null
                      : (d) {
                          final p = _point(d.localPosition, size);
                          setState(() {
                            if (tool == 'PEN') {
                              if (points.length < 2000 &&
                                  (points.isEmpty ||
                                      (p - points.last).distance > .001)) {
                                points.add(p);
                              }
                            } else if (points.isNotEmpty) {
                              points[1] = p;
                            }
                          });
                        },
                  onPanEnd: !enabled || tool == 'TEXT'
                      ? null
                      : (_) => _finish(),
                  onPanCancel: () => setState(() => points = []),
                  child: RepaintBoundary(
                    key: boardKey,
                    child: CustomPaint(
                      size: size,
                      painter: _BoardPainter([
                        ...app.strokes,
                        if (points.isNotEmpty) _stroke(),
                      ], images),
                    ),
                  ),
                );
              },
            ),
          ),
        ),
      ),
    ],
  );
}

class _BoardPainter extends CustomPainter {
  final List<JsonMap> strokes;
  final Map<String, ui.Image> images;
  _BoardPainter(this.strokes, this.images);
  @override
  void paint(Canvas canvas, Size size) {
    canvas.drawColor(Colors.white, BlendMode.src);
    final dot = Paint()..color = const Color(0xffe5e7ef);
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
        ..strokeWidth = (stroke['width'] as num? ?? 3).toDouble()
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round
        ..style = stroke['fill'] == true
            ? PaintingStyle.fill
            : PaintingStyle.stroke;
      final kind = stroke['kind'];
      if (kind == 'IMAGE' &&
          images.containsKey(stroke['text']) &&
          points.length > 1) {
        final image = images[stroke['text']]!;
        canvas.drawImageRect(
          image,
          Rect.fromLTWH(0, 0, image.width.toDouble(), image.height.toDouble()),
          Rect.fromPoints(points.first, points.last),
          Paint()..filterQuality = FilterQuality.medium,
        );
      } else if (kind == 'TEXT' || kind == 'IMAGE') {
        final tp = TextPainter(
          text: TextSpan(
            text: kind == 'IMAGE'
                ? '▧ Tệp #${stroke['text']}'
                : stroke['text'] as String? ?? '',
            style: TextStyle(
              color: paint.color,
              fontSize: kind == 'IMAGE' ? 16 : paint.strokeWidth,
            ),
          ),
          textDirection: TextDirection.ltr,
        )..layout(maxWidth: math.max(1, size.width - points.first.dx));
        tp.paint(canvas, points.first);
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
