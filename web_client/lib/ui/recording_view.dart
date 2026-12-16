part of 'meeting_app.dart';

String _recordingNames(AppController app, String field) => app.participants
    .where((p) => app.recordingIds(field).contains(p['participantId']))
    .map((p) => p['displayName'])
    .join(', ');

class _RecordingStatus extends StatelessWidget {
  final AppController app;
  const _RecordingStatus({required this.app});

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final active = app.recordingIds('active').isNotEmpty;
    final names = _recordingNames(app, 'active');
    final paused = _recordingNames(app, 'paused');
    final label = [
      if (active) 'Đang ghi${names.isEmpty ? '' : ' · $names'}',
      if (paused.isNotEmpty) 'Tạm dừng ghi · $paused',
    ].join('  |  ');

    return Container(
      key: const ValueKey('meeting-recording-status'),
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
      decoration: BoxDecoration(
        color: active ? scheme.errorContainer : scheme.surfaceContainerHighest,
        borderRadius: BorderRadius.circular(20),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(
            active ? Icons.fiber_manual_record : Icons.pause,
            size: active ? 10 : 14,
            color: active ? scheme.error : scheme.onSurface,
          ),
          const SizedBox(width: 6),
          Flexible(
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                color: active ? scheme.onErrorContainer : scheme.onSurface,
                fontSize: 12,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _RecordingPermissions extends StatelessWidget {
  final AppController app;
  const _RecordingPermissions({required this.app});

  @override
  Widget build(BuildContext context) {
    final requested = app.recordingIds('requested');
    final others = app.participants.where(
      (p) => p['participantId'] != app.self,
    );
    return ExpansionTile(
      leading: const Icon(Icons.fiber_manual_record, size: 18),
      title: const Text('Quyền ghi hình'),
      subtitle: Text(
        requested.isEmpty
            ? 'Ghi bằng ứng dụng desktop'
            : '${requested.length} yêu cầu đang chờ duyệt',
      ),
      initiallyExpanded: requested.isNotEmpty,
      children: [
        if (others.isNotEmpty)
          Wrap(
            spacing: 8,
            children: [
              for (final grant in [true, false])
                TextButton(
                  onPressed: app.busy || app.recovering || !app.signal.connected
                      ? null
                      : () => app.perform(
                          () => app.setAllRecordingPermissions(grant),
                        ),
                  child: Text(grant ? 'Cho phép tất cả' : 'Thu hồi tất cả'),
                ),
            ],
          ),
        if (others.isEmpty)
          const ListTile(title: Text('Chưa có thành viên khác')),
        for (final person in others.where(
          (p) => requested.contains(p['participantId']),
        ))
          _row(person, true),
        for (final person in others.where(
          (p) => !requested.contains(p['participantId']),
        ))
          _row(person, false),
      ],
    );
  }

  Widget _row(JsonMap person, bool requested) {
    final id = person['participantId'] as String;
    final granted = app.recordingIds('allowed').contains(id);
    final state = app.recordingIds('active').contains(id)
        ? 'Đang ghi hình'
        : app.recordingIds('paused').contains(id)
        ? 'Tạm dừng ghi'
        : requested
        ? 'Đang chờ duyệt'
        : granted
        ? 'Đã cho phép'
        : 'Chưa có quyền';
    final disabled = app.busy || app.recovering || !app.signal.connected;
    void decide(bool allow) =>
        app.perform(() => app.setRecordingPermission(id, allow));
    return Padding(
      key: ValueKey('recording-permission-$id'),
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(
            person['displayName'] as String,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
          Text(state, style: const TextStyle(fontSize: 12)),
          Wrap(
            spacing: 8,
            children: [
              FilledButton.tonal(
                onPressed: disabled ? null : () => decide(!granted),
                child: Text(
                  granted
                      ? 'Thu hồi'
                      : requested
                      ? 'Duyệt'
                      : 'Cho phép',
                ),
              ),
              if (requested)
                TextButton(
                  onPressed: disabled ? null : () => decide(false),
                  child: const Text('Từ chối'),
                ),
            ],
          ),
        ],
      ),
    );
  }
}
