part of 'meeting_app.dart';

String _recordingNames(AppController app) => app.participants
    .where((p) => app.recordingIds('active').contains(p['participantId']))
    .map((p) => p['displayName'])
    .join(', ');

class _RecordingStatus extends StatelessWidget {
  final AppController app;
  const _RecordingStatus({required this.app});

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final names = _recordingNames(app);

    return Container(
      key: const ValueKey('meeting-recording-status'),
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
      decoration: BoxDecoration(
        color: scheme.errorContainer,
        borderRadius: BorderRadius.circular(20),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(Icons.fiber_manual_record, size: 10, color: scheme.error),
          const SizedBox(width: 6),
          Flexible(
            child: Text(
              'Đang ghi${names.isEmpty ? '' : ' · $names'}',
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                color: scheme.onErrorContainer,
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
