part of 'meeting_app.dart';

bool _webUpdate(JsonMap profile) {
  const current = String.fromEnvironment(
    'MMR_WEB_VERSION',
    defaultValue: '1.0.0',
  );
  final next = profile['webVersion'] as String? ?? '';
  if (next.isEmpty) return false;
  final a = next.split('.'), b = current.split('.');
  if (a.length != 3 || b.length != 3) return false;
  for (var i = 0; i < 3; i++) {
    final diff = (int.tryParse(a[i]) ?? 0) - (int.tryParse(b[i]) ?? 0);
    if (diff != 0) return diff > 0;
  }
  return false;
}

class _SupportView extends StatefulWidget {
  final AppController app;
  const _SupportView({required this.app});
  @override
  State<_SupportView> createState() => _SupportState();
}

class _SupportState extends State<_SupportView> {
  final text = TextEditingController();
  final items = <JsonMap>[];
  String kind = 'HELP', message = '', image = '';
  bool more = false, busy = false;
  @override
  void initState() {
    super.initState();
    load();
  }

  @override
  void dispose() {
    text.dispose();
    super.dispose();
  }

  Future<void> load({bool append = false}) async {
    setState(() => busy = true);
    try {
      final page = await widget.app.signal.request('MY_FEEDBACK', {
        if (append) 'before': items.last['id'],
      });
      if (!mounted) return;
      setState(() {
        if (!append) items.clear();
        items.addAll((page['items'] as List).cast<JsonMap>());
        more = page['more'] == true;
      });
    } catch (_) {
      if (mounted) {
        setState(() => message = 'Không tải được danh sách phản hồi.');
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> send() async {
    if (text.text.trim().isEmpty) {
      setState(() => message = 'Vui lòng nhập nội dung.');
      return;
    }
    setState(() => busy = true);
    try {
      await widget.app.signal.request('FEEDBACK_NEW', {
        'kind': kind,
        'detail': text.text.trim(),
        'image': image,
      });
      if (!mounted) return;
      text.clear();
      setState(() {
        image = '';
        message = 'Đã gửi phản hồi.';
      });
      await load();
    } catch (_) {
      if (mounted) {
        setState(
          () => message = 'Không gửi được. Kiểm tra kết nối và ảnh đính kèm.',
        );
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> attach() async {
    if (image.isNotEmpty) {
      setState(() => image = '');
      return;
    }
    try {
      final file = await pickFile(60000);
      if (file == null) return;
      final data = await file.read(0, file.size);
      if (mounted) setState(() => image = base64Encode(data));
    } catch (_) {
      if (mounted) {
        setState(() => message = 'Chọn ảnh PNG hoặc JPEG tối đa 60 KB.');
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final faq = widget.app.application['faq'] as String? ?? '';
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (faq.isNotEmpty)
          ExpansionTile(
            title: const Text('Hướng dẫn và câu hỏi thường gặp'),
            children: [SelectableText(faq)],
          ),
        Wrap(
          spacing: 8,
          children: [
            for (final option in [
              ('HELP', 'Trợ giúp'),
              ('IDEA', 'Đề xuất'),
              ('BUG', 'Báo lỗi'),
            ])
              ChoiceChip(
                label: Text(option.$2),
                selected: kind == option.$1,
                onSelected: (_) => setState(() => kind = option.$1),
              ),
          ],
        ),
        const SizedBox(height: 12),
        TextField(
          controller: text,
          maxLines: 4,
          maxLength: 1500,
          decoration: const InputDecoration(labelText: 'Nội dung phản hồi'),
        ),
        Wrap(
          spacing: 10,
          children: [
            OutlinedButton(
              onPressed: busy ? null : attach,
              child: Text(image.isEmpty ? 'Ảnh PNG/JPEG ≤ 60 KB' : 'Gỡ ảnh'),
            ),
            FilledButton(
              onPressed: busy ? null : send,
              child: const Text('Gửi phản hồi'),
            ),
          ],
        ),
        if (message.isNotEmpty) Text(message),
        const SizedBox(height: 18),
        for (final item in items)
          Card(
            child: ListTile(
              title: Text(item['detail'] as String),
              subtitle: Text(
                [
                  item['date'],
                  switch (item['state']) {
                    'DONE' => 'Đã giải quyết',
                    'WORKING' => 'Đang xử lý',
                    _ => 'Chưa xử lý',
                  },
                  if (item['reply'] != '') item['reply'],
                ].join(' · '),
              ),
            ),
          ),
        if (more)
          TextButton(
            onPressed: busy ? null : () => load(append: true),
            child: const Text('Xem thêm'),
          ),
      ],
    );
  }
}
