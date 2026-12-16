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
          () => error =
              'Không mở được thiết bị. Kiểm tra quyền camera/micro trong trình duyệt.',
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
                  d.kind == item.$2 && d.id == widget.app.media.deviceId(item.$1),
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

    Widget actionPill(String label, VoidCallback? onPressed, {bool active = false}) =>
        OutlinedButton(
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
            if (loading) const LinearProgressIndicator(),
            if (error != null)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Text(
                  error!,
                  style: TextStyle(color: scheme.error),
                ),
              ),
            LayoutBuilder(builder: (context, area) => area.maxWidth >= 440
                ? Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  SizedBox(width: 230, child: previewBox),
                  const SizedBox(width: 18),
                  Expanded(child: camControls),
                ],
              )
                : Column(children: [previewBox, const SizedBox(height: 14), camControls])),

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
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            if (widget.prejoin) ...[
              Text(
                'Thiết lập thiết bị',
                style: TextStyle(
                  fontSize: 18,
                  fontWeight: FontWeight.bold,
                ),
              ),
              const SizedBox(height: 8),
            ],
            Text(
              'Cho phép truy cập camera/micro để hiển thị đầy đủ tên thiết bị.',
              style: TextStyle(color: _muted(context), fontSize: 13),
            ),
            const SizedBox(height: 16),
            if (loading) const LinearProgressIndicator(),
            if (error != null)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Text(
                  error!,
                  style: TextStyle(color: scheme.error),
                ),
              ),
            if (widget.group != _DeviceGroup.audio) ...[
              deviceField(camItem),
              if (widget.group != _DeviceGroup.camera)
                const SizedBox(height: 14),
            ],
            if (widget.group != _DeviceGroup.camera) ...[
              deviceField(micItem),
              const SizedBox(height: 14),
              deviceField(outItem),
            ],
            if (!widget.prejoin) ...[
            const SizedBox(height: 16),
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
          ],
        ),
      ),
    );
  }
}

class _DocumentEditor extends StatefulWidget {
  final AppController app;
  final VoidCallback? onClose;
  const _DocumentEditor({required this.app, this.onClose});
  @override
  State<_DocumentEditor> createState() => _DocumentEditorState();
}

class _DocPage {
  String title;
  String text;
  final bool shared;
  _DocPage({required this.title, required this.text, required this.shared});
}

class _DocumentEditorState extends State<_DocumentEditor> {
  JsonMap get initial => widget.app.documentDraft ?? widget.app.document;
  late final List<_DocPage> _pages = [
    _DocPage(
      title: initial['title'] as String? ?? '',
      text: initial['text'] as String? ?? '',
      shared: true,
    ),
  ];
  int _activePage = 0;
  late final title = TextEditingController(
    text: initial['title'] as String? ?? '',
  );
  late final text = TextEditingController(
    text: initial['text'] as String? ?? '',
  );
  late int revision = initial['revision'] as int? ?? 0;
  AppController get app => widget.app;
  final history = UndoHistoryController();
  final focus = FocusNode();
  bool uploading = false;
  bool _templatesDismissed = false;
  bool _readOnly = false;
  bool _fullscreen = false;
  bool _showSlashMenu = false;
  bool _hasSelection = false;
  Timer? _autoSaveTimer;
  String? uploadError;
  late final VoidCallback stopPaste, stopDrop;
  final images = <String, Future<Uint8List>>{};
  static final picture = RegExp(r'^!\[(25|50|75|100)\]\(mm:([0-9]{1,19})\)$');
  static final emphasis = RegExp(r'\*\*([^*]+)\*\*|\*([^*]+)\*');

  @override
  void initState() {
    super.initState();
    void receive(PickedFile file) {
      if (mounted && ModalRoute.of(context)?.isCurrent == true && !_readOnly) {
        _insert(file);
      }
    }

    text.addListener(_onSelectionChanged);
    stopPaste = listenBoardPaste(receive);
    stopDrop = listenNoteDrop(receive);
  }

  @override
  void dispose() {
    _autoSaveTimer?.cancel();
    text.removeListener(_onSelectionChanged);
    stopPaste();
    stopDrop();
    history.dispose();
    focus.dispose();
    title.dispose();
    text.dispose();
    super.dispose();
  }

  void _onSelectionChanged() {
    final sel = text.selection;
    final hasSel = sel.isValid && !sel.isCollapsed && !_readOnly;
    if (hasSel != _hasSelection && mounted) {
      setState(() => _hasSelection = hasSel);
    }
  }

  void _changed() {
    _pages[_activePage].title = title.text;
    _pages[_activePage].text = text.text;
    final pos = text.selection.isValid ? text.selection.baseOffset : -1;
    final slashTrigger =
        !_readOnly &&
        pos > 0 &&
        pos <= text.text.length &&
        text.text[pos - 1] == '/' &&
        (pos == 1 || text.text[pos - 2] == '\n' || text.text[pos - 2] == ' ');
    _showSlashMenu = slashTrigger;
    if (_pages[_activePage].shared) {
      app.editNotes(title.text, text.text, revision);
      _autoSaveTimer?.cancel();
      if (!app.noteConflict) {
        _autoSaveTimer = Timer(const Duration(milliseconds: 900), () {
          if (mounted &&
              app.documentDraft != null &&
              !app.savingNotes &&
              !app.noteConflict) {
            app.saveNotes();
          }
        });
      }
    }
    setState(() {});
  }

  void _reload() {
    _autoSaveTimer?.cancel();
    app.discardNotes();
    _sync();
    setState(() {});
  }

  void _sync() {
    revision = initial['revision'] as int? ?? 0;
    if (app.documentDraft != null) return;
    final nextTitle = initial['title'] as String? ?? '';
    final nextText = initial['text'] as String? ?? '';
    _pages[0].title = nextTitle;
    _pages[0].text = nextText;
    if (_activePage == 0) {
      if (title.text != nextTitle) title.text = nextTitle;
      if (text.text != nextText) text.text = nextText;
    }
  }

  @override
  void didUpdateWidget(_DocumentEditor oldWidget) {
    super.didUpdateWidget(oldWidget);
    _sync();
  }

  void _addPage() {
    setState(() {
      _pages.add(_DocPage(title: '', text: '', shared: false));
      _templatesDismissed = false;
      _switchPage(_pages.length - 1);
    });
  }

  void _closePage(int idx) {
    if (idx <= 0 || idx >= _pages.length) return;
    setState(() {
      _pages.removeAt(idx);
      if (_activePage >= _pages.length) _activePage = _pages.length - 1;
      _switchPage(_activePage);
    });
  }

  void _switchPage(int idx) {
    _activePage = idx;
    title.text = _pages[idx].title;
    text.text = _pages[idx].text;
    _showSlashMenu = false;
    _hasSelection = false;
  }

  void _applyTemplate(String sampleTitle, String sampleBody) {
    if (_readOnly) return;
    _templatesDismissed = true;
    if (sampleTitle.isNotEmpty) title.text = sampleTitle;
    if (sampleBody.isNotEmpty) text.text = sampleBody;
    _changed();
    focus.requestFocus();
  }

  void _replace(int start, int end, String value, {int? caret}) {
    if (_readOnly) return;
    final next = text.text.replaceRange(start, end, value);
    if (next.length > 16000) {
      setState(() => uploadError = 'Ghi chú vượt 16.000 ký tự.');
      return;
    }
    text.value = TextEditingValue(
      text: next,
      selection: TextSelection.collapsed(offset: caret ?? start + value.length),
    );
    _changed();
  }

  void _wrap(String prefix, [String suffix = '']) {
    if (_readOnly) return;
    final selection = text.selection;
    var start = selection.isValid ? selection.start : text.text.length;
    final end = selection.isValid ? selection.end : start;
    if (suffix.isEmpty && start > 0) {
      start = text.text.lastIndexOf('\n', start - 1) + 1;
    }
    _replace(
      start,
      end,
      prefix + text.text.substring(start, end) + suffix,
      caret: end + prefix.length,
    );
    focus.requestFocus();
  }

  void _insertBlock(String snippet) {
    if (_readOnly) return;
    final offset = text.selection.isValid ? text.selection.end : text.text.length;
    _replace(offset, offset, snippet);
    focus.requestFocus();
  }

  void _applySlash(String snippet) {
    final pos = text.selection.isValid ? text.selection.baseOffset : text.text.length;
    if (pos > 0 && text.text[pos - 1] == '/') {
      _replace(pos - 1, pos, snippet);
    } else {
      _insertBlock(snippet);
    }
    setState(() => _showSlashMenu = false);
  }

  Future<void> _pickImage() async {
    if (uploading || _readOnly) return;
    final file = await pickFile(524288, accept: 'image/png,image/jpeg');
    if (file != null && mounted) await _insert(file);
  }

  Future<void> _insert(PickedFile image) async {
    final room = app.signal.roomId;
    if (uploading || room == null || app.databaseRoom == null) return;
    setState(() {
      uploading = true;
      uploadError = null;
    });
    try {
      if (!['image/png', 'image/jpeg'].contains(image.mimeType) ||
          image.size > 524288) {
        throw const FormatException('Chọn ảnh PNG hoặc JPEG tối đa 512 KB.');
      }
      final data = await image.read(0, image.size);
      final buffer = await ui.ImmutableBuffer.fromUint8List(data);
      try {
        final descriptor = await ui.ImageDescriptor.encoded(buffer);
        try {
          if (descriptor.width > 1280 || descriptor.height > 1280) {
            throw const FormatException('Cạnh ảnh tối đa 1280 px.');
          }
        } finally {
          descriptor.dispose();
        }
      } finally {
        buffer.dispose();
      }
      if (!mounted || room != app.signal.roomId) return;
      final file = await app.files.upload(
        app.databaseRoom!,
        room,
        image,
        transferId: newId(),
      );
      if (!mounted || room != app.signal.roomId) return;
      await app.refreshFiles();
      if (!mounted || room != app.signal.roomId) return;
      final id = file['id'].toString();
      images[id] = Future.value(data);
      final offset = text.selection.isValid
          ? text.selection.end
          : text.text.length;
      _replace(offset, offset, '\n![75](mm:$id)\n');
    } catch (e) {
      if (mounted) {
        setState(
          () => uploadError = e is FormatException
              ? e.message
              : 'Không thể chèn ảnh. Hãy thử lại.',
        );
      }
    } finally {
      if (mounted) setState(() => uploading = false);
    }
  }

  Widget _templateChip(
    BuildContext context,
    String label,
    Color dotColor,
    String sampleTitle,
    String sampleBody,
  ) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    return InkWell(
      borderRadius: BorderRadius.circular(999),
      onTap: () => _applyTemplate(sampleTitle, sampleBody),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
        decoration: BoxDecoration(
          color: dark ? const Color(0xff21252f) : const Color(0xfff4f7f5),
          borderRadius: BorderRadius.circular(999),
          border: Border.all(
            color: Theme.of(context).colorScheme.outlineVariant.withValues(alpha: 0.7),
          ),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Container(
              width: 8,
              height: 8,
              decoration: BoxDecoration(color: dotColor, shape: BoxShape.circle),
            ),
            const SizedBox(width: 6),
            Text(label, style: const TextStyle(fontSize: 12, fontWeight: FontWeight.w500)),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final dark = theme.brightness == Brightness.dark;
    final surface = dark ? const Color(0xff14181f) : Colors.white;
    final glassBg = dark
        ? const Color(0xff1e2430).withValues(alpha: 0.86)
        : const Color(0xfff6f9f7).withValues(alpha: 0.88);
    final border = scheme.outlineVariant.withValues(alpha: 0.65);
    final showTemplates = !_templatesDismissed && text.text.trim().isEmpty;

    final syncText = uploading
        ? 'Đang tải ảnh…'
        : app.savingNotes
        ? 'Đang lưu…'
        : app.noteConflict
        ? 'Có xung đột'
        : app.documentDraft != null
        ? 'Đang soạn…'
        : '✓ Đã lưu';
    final isSaved = syncText == '✓ Đã lưu';

    return Container(
      decoration: BoxDecoration(
        color: surface,
        borderRadius: BorderRadius.circular(_fullscreen ? 0 : 12),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          // 1. Top Tab Bar
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
            decoration: BoxDecoration(
              color: dark ? const Color(0xff1a1f29) : const Color(0xfff8faf9),
              border: Border(bottom: BorderSide(color: border)),
            ),
            child: Row(
              children: [
                Expanded(
                  child: SingleChildScrollView(
                    scrollDirection: Axis.horizontal,
                    child: Row(
                      children: [
                        for (var i = 0; i < _pages.length; i++)
                          Padding(
                            padding: const EdgeInsets.only(right: 4),
                            child: InkWell(
                              borderRadius: BorderRadius.circular(8),
                              onTap: () => setState(() => _switchPage(i)),
                              child: Container(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 10,
                                  vertical: 5,
                                ),
                                decoration: BoxDecoration(
                                  color: i == _activePage
                                      ? surface
                                      : Colors.transparent,
                                  borderRadius: BorderRadius.circular(8),
                                  border: i == _activePage
                                      ? Border.all(color: border)
                                      : null,
                                ),
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Icon(
                                      Icons.description_outlined,
                                      size: 14,
                                      color: scheme.primary,
                                    ),
                                    const SizedBox(width: 6),
                                    ConstrainedBox(
                                      constraints: const BoxConstraints(maxWidth: 140),
                                      child: Text(
                                        _pages[i].title.trim().isEmpty
                                            ? (_pages[i].shared
                                                ? 'Biên bản cuộc họp'
                                                : 'Trang mới ${i + 1}')
                                            : _pages[i].title.trim(),
                                        overflow: TextOverflow.ellipsis,
                                        style: const TextStyle(
                                          fontSize: 12,
                                          fontWeight: FontWeight.w600,
                                        ),
                                      ),
                                    ),
                                    if (!_pages[i].shared) ...[
                                      const SizedBox(width: 4),
                                      InkWell(
                                        onTap: () => _closePage(i),
                                        child: Icon(
                                          Icons.close,
                                          size: 14,
                                          color: _muted(context),
                                        ),
                                      ),
                                    ],
                                  ],
                                ),
                              ),
                            ),
                          ),
                        IconButton(
                          visualDensity: VisualDensity.compact,
                          tooltip: 'Trang mới',
                          onPressed: _addPage,
                          icon: const Icon(Icons.add, size: 17),
                        ),
                      ],
                    ),
                  ),
                ),
                Text(
                  syncText,
                  style: TextStyle(
                    fontSize: 11,
                    fontWeight: isSaved ? FontWeight.w600 : FontWeight.w500,
                    color: isSaved ? scheme.primary : _muted(context),
                  ),
                ),
                const SizedBox(width: 4),
                IconButton(
                  visualDensity: VisualDensity.compact,
                  tooltip: _fullscreen ? 'Thu gọn' : 'Toàn màn hình',
                  onPressed: () => setState(() => _fullscreen = !_fullscreen),
                  icon: Icon(
                    _fullscreen ? Icons.fullscreen_exit : Icons.fullscreen,
                    size: 18,
                  ),
                ),
                if (widget.onClose != null)
                  IconButton(
                    visualDensity: VisualDensity.compact,
                    tooltip: 'Đóng tài liệu',
                    onPressed: widget.onClose,
                    icon: const Icon(Icons.close, size: 18),
                  ),
              ],
            ),
          ),

          // 2. Compact Glassmorphic Toolbar Row
          Padding(
            padding: const EdgeInsets.fromLTRB(14, 10, 14, 4),
            child: Row(
              children: [
                Flexible(
                  child: SingleChildScrollView(
                    scrollDirection: Axis.horizontal,
                    child: ClipRRect(
                      borderRadius: BorderRadius.circular(12),
                      child: BackdropFilter(
                        filter: ui.ImageFilter.blur(sigmaX: 10, sigmaY: 10),
                        child: Container(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 4,
                            vertical: 2,
                          ),
                          decoration: BoxDecoration(
                            color: glassBg,
                            borderRadius: BorderRadius.circular(12),
                            border: Border.all(color: border),
                          ),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              PopupMenuButton<String>(
                                tooltip: 'Định dạng chữ',
                                onSelected: (v) {
                                  if (v == 'h1') _wrap('# ');
                                  if (v == 'h2') _wrap('## ');
                                  if (v == 'b') _wrap('**', '**');
                                  if (v == 'i') _wrap('*', '*');
                                },
                                itemBuilder: (_) => const [
                                  PopupMenuItem(value: 'h1', child: Text('Tiêu đề lớn (H1)')),
                                  PopupMenuItem(value: 'h2', child: Text('Tiêu đề phụ (H2)')),
                                  PopupMenuItem(value: 'b', child: Text('In đậm')),
                                  PopupMenuItem(value: 'i', child: Text('In nghiêng')),
                                ],
                                child: const Padding(
                                  padding: EdgeInsets.symmetric(
                                    horizontal: 10,
                                    vertical: 6,
                                  ),
                                  child: Text(
                                    'T',
                                    style: TextStyle(
                                      fontWeight: FontWeight.w700,
                                      fontSize: 13,
                                    ),
                                  ),
                                ),
                              ),
                              TextButton.icon(
                                style: TextButton.styleFrom(
                                  visualDensity: VisualDensity.compact,
                                  padding: const EdgeInsets.symmetric(horizontal: 8),
                                ),
                                onPressed: uploading || _readOnly ? null : _pickImage,
                                icon: const Icon(Icons.image_outlined, size: 16),
                                label: const Text('Ảnh', style: TextStyle(fontSize: 12)),
                              ),
                              TextButton.icon(
                                style: TextButton.styleFrom(
                                  visualDensity: VisualDensity.compact,
                                  padding: const EdgeInsets.symmetric(horizontal: 8),
                                ),
                                onPressed: _readOnly
                                    ? null
                                    : () => _insertBlock(
                                        '\n| Cột 1 | Cột 2 | Cột 3 |\n| --- | --- | --- |\n|  |  |  |\n',
                                      ),
                                icon: const Icon(Icons.table_chart_outlined, size: 16),
                                label: const Text('Bảng', style: TextStyle(fontSize: 12)),
                              ),
                              PopupMenuButton<String>(
                                tooltip: 'Chèn khối',
                                onSelected: (v) {
                                  if (v == 'check') _wrap('- [ ] ');
                                  if (v == 'list') _wrap('- ');
                                  if (v == 'hr') _insertBlock('\n---\n');
                                  if (v == 'code') _insertBlock('\n```\n\n```\n');
                                },
                                itemBuilder: (_) => const [
                                  PopupMenuItem(value: 'check', child: Text('Checklist')),
                                  PopupMenuItem(value: 'list', child: Text('Danh sách')),
                                  PopupMenuItem(value: 'hr', child: Text('Đường phân cách')),
                                  PopupMenuItem(value: 'code', child: Text('Khối mã')),
                                ],
                                child: const Padding(
                                  padding: EdgeInsets.symmetric(
                                    horizontal: 8,
                                    vertical: 6,
                                  ),
                                  child: Icon(Icons.add, size: 17),
                                ),
                              ),
                              PopupMenuButton<String>(
                                tooltip: 'Tùy chọn khác',
                                onSelected: (v) {
                                  if (v == 'undo') history.undo();
                                  if (v == 'redo') history.redo();
                                  if (v == 'reload') _reload();
                                },
                                itemBuilder: (_) => const [
                                  PopupMenuItem(value: 'undo', child: Text('Hoàn tác')),
                                  PopupMenuItem(value: 'redo', child: Text('Làm lại')),
                                  PopupMenuItem(value: 'reload', child: Text('Tải lại từ phòng')),
                                ],
                                child: const Padding(
                                  padding: EdgeInsets.symmetric(
                                    horizontal: 8,
                                    vertical: 6,
                                  ),
                                  child: Icon(Icons.more_horiz, size: 17),
                                ),
                              ),
                            ],
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
                const SizedBox(width: 8),
                PopupMenuButton<bool>(
                  tooltip: 'Phân quyền',
                  onSelected: (locked) => setState(() => _readOnly = locked),
                  itemBuilder: (_) => [
                    CheckedPopupMenuItem(
                      value: false,
                      checked: !_readOnly,
                      child: const Text('Tất cả thành viên có thể sửa'),
                    ),
                    CheckedPopupMenuItem(
                      value: true,
                      checked: _readOnly,
                      child: const Text('Chỉ xem (khóa soạn thảo)'),
                    ),
                  ],
                  child: Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 6,
                    ),
                    decoration: BoxDecoration(
                      color: glassBg,
                      borderRadius: BorderRadius.circular(999),
                      border: Border.all(color: border),
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          _readOnly ? Icons.lock_outline : Icons.group_outlined,
                          size: 14,
                          color: _muted(context),
                        ),
                        const SizedBox(width: 4),
                        const Text(
                          'Phân quyền',
                          style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600),
                        ),
                        const Icon(Icons.arrow_drop_down, size: 16),
                      ],
                    ),
                  ),
                ),
              ],
            ),
          ),

          // Conflict banner (only shown on conflict)
          if (app.noteConflict)
            Container(
              margin: const EdgeInsets.fromLTRB(16, 6, 16, 0),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
              decoration: BoxDecoration(
                color: scheme.errorContainer.withValues(alpha: 0.35),
                borderRadius: BorderRadius.circular(10),
                border: Border.all(color: scheme.error.withValues(alpha: 0.5)),
              ),
              child: Row(
                children: [
                  const Expanded(
                    child: Text(
                      'Có bản mới từ thành viên khác. Hãy sao chép bản nháp trước khi tải lại.',
                      style: TextStyle(fontSize: 12),
                    ),
                  ),
                  TextButton(
                    onPressed: app.savingNotes ? null : _reload,
                    child: const Text('Tải bản mới'),
                  ),
                ],
              ),
            ),

          if (uploadError != null || app.noteError != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(18, 6, 18, 0),
              child: Text(
                uploadError ?? app.noteError!,
                style: TextStyle(color: scheme.error, fontSize: 12),
              ),
            ),

          // 3. Clean Distraction-free Editor Canvas
          Expanded(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(20, 12, 20, 14),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  TextField(
                    controller: title,
                    readOnly: _readOnly,
                    maxLength: 120,
                    style: const TextStyle(
                      fontSize: 24,
                      fontWeight: FontWeight.w700,
                    ),
                    decoration: const InputDecoration(
                      hintText: 'Tiêu đề tài liệu',
                      border: InputBorder.none,
                      enabledBorder: InputBorder.none,
                      focusedBorder: InputBorder.none,
                      filled: false,
                      counterText: '',
                      contentPadding: EdgeInsets.symmetric(vertical: 4),
                    ),
                    onChanged: (_) => _changed(),
                  ),
                  if (showTemplates)
                    Padding(
                      padding: const EdgeInsets.only(top: 6, bottom: 10),
                      child: Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        children: [
                          _templateChip(
                            context,
                            'Công việc',
                            const Color(0xff22c55e),
                            'Danh sách công việc',
                            '- [ ] Việc cần làm 1\n- [ ] Việc cần làm 2\n- [ ] Việc cần làm 3\n',
                          ),
                          _templateChip(
                            context,
                            'Biên bản',
                            const Color(0xff3b82f6),
                            'Biên bản cuộc họp',
                            '# Thành phần tham dự\n- \n\n# Nội dung chính\n- \n\n# Hành động tiếp theo\n- [ ] \n',
                          ),
                          _templateChip(
                            context,
                            'Kế hoạch',
                            const Color(0xff8b5cf6),
                            'Kế hoạch dự án',
                            '# Mục tiêu\n- \n\n# Mốc thời gian\n| Giai đoạn | Phụ trách | Hạn |\n| --- | --- | --- |\n|  |  |  |\n',
                          ),
                          _templateChip(
                            context,
                            'Tiến độ',
                            const Color(0xfff59e0b),
                            'Báo cáo tiến độ',
                            '# Đã hoàn thành\n- \n\n# Đang thực hiện\n- \n\n# Vướng mắc\n- \n',
                          ),
                          _templateChip(
                            context,
                            'Trang trống',
                            const Color(0xff94a3b8),
                            '',
                            '',
                          ),
                        ],
                      ),
                    ),
                  if (_hasSelection)
                    Padding(
                      padding: const EdgeInsets.only(bottom: 8),
                      child: Align(
                        alignment: Alignment.centerLeft,
                        child: Container(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 6,
                            vertical: 2,
                          ),
                          decoration: BoxDecoration(
                            color: glassBg,
                            borderRadius: BorderRadius.circular(10),
                            border: Border.all(color: border),
                          ),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              IconButton(
                                visualDensity: VisualDensity.compact,
                                tooltip: 'In đậm',
                                onPressed: () => _wrap('**', '**'),
                                icon: const Icon(Icons.format_bold, size: 17),
                              ),
                              IconButton(
                                visualDensity: VisualDensity.compact,
                                tooltip: 'In nghiêng',
                                onPressed: () => _wrap('*', '*'),
                                icon: const Icon(Icons.format_italic, size: 17),
                              ),
                              IconButton(
                                visualDensity: VisualDensity.compact,
                                tooltip: 'Tiêu đề',
                                onPressed: () => _wrap('# '),
                                icon: const Icon(Icons.title, size: 17),
                              ),
                              IconButton(
                                visualDensity: VisualDensity.compact,
                                tooltip: 'Danh sách',
                                onPressed: () => _wrap('- '),
                                icon: const Icon(Icons.format_list_bulleted, size: 17),
                              ),
                              IconButton(
                                visualDensity: VisualDensity.compact,
                                tooltip: 'Checklist',
                                onPressed: () => _wrap('- [ ] '),
                                icon: const Icon(Icons.check_box_outlined, size: 17),
                              ),
                            ],
                          ),
                        ),
                      ),
                    ),
                  if (_showSlashMenu)
                    Container(
                      margin: const EdgeInsets.only(bottom: 8),
                      padding: const EdgeInsets.all(6),
                      decoration: BoxDecoration(
                        color: glassBg,
                        borderRadius: BorderRadius.circular(10),
                        border: Border.all(color: border),
                      ),
                      child: Wrap(
                        spacing: 6,
                        runSpacing: 4,
                        children: [
                          ActionChip(
                            label: const Text('H1 Tiêu đề', style: TextStyle(fontSize: 12)),
                            onPressed: () => _applySlash('# '),
                          ),
                          ActionChip(
                            label: const Text('☑ Checklist', style: TextStyle(fontSize: 12)),
                            onPressed: () => _applySlash('- [ ] '),
                          ),
                          ActionChip(
                            label: const Text('• Danh sách', style: TextStyle(fontSize: 12)),
                            onPressed: () => _applySlash('- '),
                          ),
                          ActionChip(
                            label: const Text('▦ Bảng', style: TextStyle(fontSize: 12)),
                            onPressed: () => _applySlash(
                              '| Cột 1 | Cột 2 |\n| --- | --- |\n|  |  |\n',
                            ),
                          ),
                          ActionChip(
                            label: const Text('</> Khối mã', style: TextStyle(fontSize: 12)),
                            onPressed: () => _applySlash('```\n\n```\n'),
                          ),
                        ],
                      ),
                    ),
                  Expanded(
                    child: TextField(
                      controller: text,
                      readOnly: _readOnly,
                      focusNode: focus,
                      undoController: history,
                      expands: true,
                      maxLines: null,
                      minLines: null,
                      maxLength: 16000,
                      textAlignVertical: TextAlignVertical.top,
                      style: const TextStyle(fontSize: 14, height: 1.55),
                      decoration: const InputDecoration(
                        hintText: 'Nhập nội dung hoặc gõ / để chọn công cụ...',
                        border: InputBorder.none,
                        enabledBorder: InputBorder.none,
                        focusedBorder: InputBorder.none,
                        filled: false,
                        counterText: '',
                        contentPadding: EdgeInsets.zero,
                      ),
                      onChanged: (_) => _changed(),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ],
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
