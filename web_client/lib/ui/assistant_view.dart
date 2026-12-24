part of 'meeting_app.dart';

Widget _assistantButton(
  BuildContext context,
  AppController app,
) => OutlinedButton.icon(
  icon: const Icon(Icons.auto_awesome_outlined),
  label: const Text('Trợ lý thông minh'),
  onPressed: () => showDialog<void>(
    context: context,
    builder: (dialog) {
      final a = app.assistant;
      return ListenableBuilder(
        listenable: app,
        builder: (context, child) {
          Widget option(String key, String title) => SwitchListTile(
            title: Text(title),
            value: a.option(key),
            contentPadding: EdgeInsets.zero,
            onChanged: (value) => a.save(key, value),
          );
          return AlertDialog(
            title: const Text('Trợ lý thông minh'),
            content: SizedBox(
              width: 430,
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    option('names', 'Báo khi có người gọi tên tôi'),
                    TextFormField(
                      initialValue: a.aliases,
                      maxLength: 180,
                      decoration: const InputDecoration(
                        labelText: 'Tên gọi thêm',
                        hintText: 'Khoa, anh Khoa, HieuHoc',
                      ),
                      onChanged: (text) => a.save('aliases', text),
                    ),
                    option('sound', 'Phát âm báo khi được gọi'),
                    option('questions', 'Hiện câu hỏi trong chat'),
                    if (a.quiet)
                      TextButton(
                        onPressed: () {
                          a.quietUntil = 0;
                          a.save('questions', true);
                        },
                        child: const Text('Hiện lại câu hỏi'),
                      ),
                    option('share', 'Nhắc khi quên chia sẻ màn hình'),
                    option(
                      'switch',
                      'Nhắc khi chuyển tab hoặc thu nhỏ lúc đang chia sẻ',
                    ),
                    option('voice', 'Nhận diện giọng nói cục bộ'),
                    Text(switch (a.voice) {
                      'error' =>
                        'Không nạp được gói tiếng Việt trên máy chủ Web.',
                      'loading' => 'Đang nạp gói Vosk…',
                      'ready' =>
                        'Sẵn sàng · Âm thanh được xử lý trên thiết bị.',
                      'suspended' =>
                        'Bấm trong tab phòng để cho phép xử lý âm thanh.',
                      _ => 'Bật để tải gói tiếng Việt (~39 MB) khi vào phòng. Dùng âm thanh phòng kể cả tab nền và mic khi đang bật.',
                    }, style: TextStyle(fontSize: 13, color: _muted(context))),
                    option('privacy', 'Tắt camera khi không thấy mặt'),
                    if (a.option('privacy')) ...[
                      Text('Thời gian vắng mặt  ${a.seconds} giây'),
                      Slider(
                        min: 6,
                        max: 120,
                        divisions: 114,
                        value: a.seconds.toDouble(),
                        onChanged: (v) => a.save('seconds', v.round()),
                      ),
                    ],
                    option(
                      'gestures',
                      'Giơ tay khi giữ lòng bàn tay mở 1 giây',
                    ),
                    if (a.option('gestures') &&
                        app.room != null &&
                        !app.media.publishing.contains('VIDEO'))
                      OutlinedButton(
                        onPressed: () {
                          Navigator.pop(dialog);
                          if (a.local || a.opening) {
                            a.stopLocal();
                          } else {
                            unawaited(a.startLocal());
                          }
                        },
                        child: Text(
                          a.local || a.opening
                              ? 'Tắt camera cử chỉ'
                              : 'Mở camera chỉ để nhận cử chỉ, không phát',
                        ),
                      ),
                  ],
                ),
              ),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(dialog),
                child: const Text('Đóng'),
              ),
            ],
          );
        },
      );
    },
  ),
);

class _AssistantBar extends StatelessWidget {
  final AppController app;
  final ValueChanged<int> jump;
  const _AssistantBar(this.app, this.jump);

  void questions(BuildContext context) {
    final a = app.assistant;
    showDialog<void>(
      context: context,
      builder: (dialog) => ListenableBuilder(
        listenable: app,
        builder: (context, child) => AlertDialog(
          title: const Text('Câu hỏi trong phòng'),
          content: SizedBox(
            width: 420,
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  if (a.questions.isEmpty) const Text('Không còn câu hỏi.'),
                  for (final entry in a.questions.entries) ...[
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      title: Text(entry.value['displayName'] ?? 'Thành viên'),
                      subtitle: Text(entry.value['content']),
                      onTap: () {
                        Navigator.pop(dialog);
                        jump(entry.key);
                      },
                    ),
                    Wrap(
                      spacing: 8,
                      children: [
                        TextButton(
                          onPressed: () => a.answer(entry.key),
                          child: const Text('Đã trả lời'),
                        ),
                        PopupMenuButton<int>(
                          onSelected: (minutes) {
                            a.answer(entry.key, minutes);
                            if (minutes != 0) Navigator.pop(dialog);
                          },
                          itemBuilder: (_) => [
                            for (final minutes in [0, 5, 15, 30, -1])
                              PopupMenuItem(
                                value: minutes,
                                child: Text(
                                  minutes == 0
                                      ? 'Chỉ câu này'
                                      : minutes < 0
                                      ? 'Đến khi rời phòng'
                                      : 'Ẩn trong $minutes phút',
                                ),
                              ),
                          ],
                          child: const Padding(
                            padding: EdgeInsets.all(10),
                            child: Text('Không quan tâm ▾'),
                          ),
                        ),
                      ],
                    ),
                    const Divider(),
                  ],
                ],
              ),
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(dialog),
              child: const Text('Đóng'),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final a = app.assistant;
    final kind = a.prompt;
    return Wrap(
      alignment: WrapAlignment.end,
      spacing: 6,
      runSpacing: 4,
      children: [
        if (a.local || a.opening)
          FilledButton(
            onPressed: a.stopLocal,
            child: const Text('Camera cử chỉ · Tắt'),
          ),
        if (a.secondsLeft > 0)
          FilledButton(
            onPressed: a.vision.keep,
            child: Text('Tắt sau ${a.secondsLeft}s · Giữ camera'),
          ),
        if (a.showQuestions)
          Tooltip(
            message: 'Câu hỏi trong phòng',
            child: FilledButton(
              onPressed: () => questions(context),
              child: Text('?  ${a.questions.length}'),
            ),
          ),
        if (kind != null)
          Card(
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Flexible(
                  child: TextButton(
                    onPressed: () {
                      a.dismiss();
                      if (kind == 'missing' && !a.sharing) {
                        app.perform(() => app.media.toggle('SCREEN'));
                      } else if (kind == 'active' && a.sharing) {
                        app.perform(() => app.media.stop('SCREEN'));
                      } else if (kind == 'name' && a.mentionId != null) {
                        jump(a.mentionId!);
                      }
                    },
                    child: Text(switch (kind) {
                      'missing' => 'Chưa chia sẻ màn hình · Chọn nguồn',
                      'active' => 'Vẫn đang chia sẻ · Dừng chia sẻ',
                      _ => '${app.room?['name']} · Có người gọi tên bạn',
                    }),
                  ),
                ),
                CloseButton(onPressed: a.dismiss),
              ],
            ),
          ),
      ],
    );
  }
}
