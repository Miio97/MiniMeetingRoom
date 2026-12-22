part of 'meeting_app.dart';

const _games = {
  'WHEEL': 'Vòng quay may mắn',
  'DUCKS': 'Đua vịt',
  'ROULETTE': 'Roulette',
};

class _MiniGame extends StatefulWidget {
  final AppController app;
  const _MiniGame({required this.app, super.key});

  @override
  State<_MiniGame> createState() => _MiniGameState();
}

class _MiniGameState extends State<_MiniGame> {
  AppController get app => widget.app;
  JsonMap get game => app.game!;
  late String kind = game['kind'] as String? ?? 'WHEEL';
  late final TextEditingController seconds;
  final excluded = <String>{};
  final names = <String, String>{};
  int? editing;

  @override
  void initState() {
    super.initState();
    seconds = TextEditingController(
      text: '${game['kind'] == null ? 5 : game['seconds']}',
    );
    for (final player in game['players'] as List) {
      names[player['participantId']] = player['name'];
    }
    if (names.isNotEmpty) {
      for (final member in app.participants) {
        final id = member['participantId'] as String;
        if (!names.containsKey(id)) excluded.add(id);
      }
    }
  }

  @override
  void dispose() {
    seconds.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final setup =
        app.host && (game['kind'] == null || editing == game['revision']);
    final people = (game['players'] as List).cast<JsonMap>();
    return Padding(
      padding: const EdgeInsets.all(12),
      child: Column(
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  setup
                      ? 'Thiết lập ván chơi'
                      : _games[game['kind']] ?? 'Mini game',
                  style: const TextStyle(
                    fontSize: 19,
                    fontWeight: FontWeight.bold,
                  ),
                ),
              ),
              if (!setup && people.isNotEmpty)
                IconButton(
                  tooltip: 'Danh sách người chơi',
                  icon: const Icon(Icons.groups_outlined),
                  onPressed: () => showDialog<void>(
                    context: context,
                    builder: (context) => SimpleDialog(
                      title: Text('${people.length} người chơi'),
                      children: [
                        for (var i = 0; i < people.length; i++)
                          ListTile(
                            leading: Text('#${i + 1}'),
                            title: Text(people[i]['name']),
                          ),
                      ],
                    ),
                  ),
                ),
              if (app.host)
                TextButton(
                  onPressed: app.gamePending || app.recovering
                      ? null
                      : () => app.gameCommand('GAME_CLOSE'),
                  child: const Text('Đóng cho cả phòng'),
                ),
            ],
          ),
          const SizedBox(height: 8),
          Expanded(
            child: setup
                ? _setup()
                : game['kind'] == null
                ? const Center(
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          Icons.sports_esports_outlined,
                          size: 64,
                          color: _accent,
                        ),
                        SizedBox(height: 12),
                        Text('Chủ phòng đang chuẩn bị ván chơi…'),
                      ],
                    ),
                  )
                : _GameRound(
                    game: game,
                    now: app.gameNow,
                    replay: app.host
                        ? () => setState(() => editing = game['revision'])
                        : null,
                  ),
          ),
        ],
      ),
    );
  }

  Widget _setup() {
    final members = app.participants;
    final selected = <JsonMap>[];
    for (final member in members) {
      final id = member['participantId'] as String;
      if (excluded.contains(id)) continue;
      selected.add({
        'participantId': id,
        'name': (names[id] ?? member['displayName'] as String).trim(),
      });
    }
    final duration = int.tryParse(seconds.text) ?? 0;
    final error = selected.length < 2
        ? 'Cần ít nhất 2 người chơi.'
        : duration < 1 || duration > 60
        ? 'Thời gian từ 1 đến 60 giây.'
        : selected.any((p) => (p['name'] as String).length > 100)
        ? 'Tên người chơi tối đa 100 ký tự.'
        : selected.any((p) => (p['name'] as String).isEmpty)
        ? 'Nhập tên cho từng người chơi.'
        : null;
    final config = Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          children: [
            Row(
              children: [
                Expanded(
                  child: DropdownButton<String>(
                    isExpanded: true,
                    value: kind,
                    items: [
                      for (final g in _games.entries)
                        DropdownMenuItem(
                          value: g.key,
                          child: Text(g.value, overflow: TextOverflow.ellipsis),
                        ),
                    ],
                    onChanged: (value) => setState(() => kind = value!),
                  ),
                ),
                const SizedBox(width: 12),
                SizedBox(
                  width: 90,
                  child: TextField(
                    key: const ValueKey('game-seconds'),
                    controller: seconds,
                    keyboardType: TextInputType.number,
                    inputFormatters: [
                      FilteringTextInputFormatter.digitsOnly,
                      LengthLimitingTextInputFormatter(2),
                    ],
                    decoration: const InputDecoration(
                      labelText: 'Giây',
                      isDense: true,
                    ),
                    onChanged: (_) => setState(() {}),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 6),
            Row(
              children: [
                for (final duration in [5, 10, 20, 30])
                  Expanded(
                    child: TextButton(
                      style: TextButton.styleFrom(
                        backgroundColor: seconds.text == '$duration'
                            ? Theme.of(context).colorScheme.primaryContainer
                            : null,
                        padding: EdgeInsets.zero,
                      ),
                      onPressed: () => setState(() => seconds.text = '$duration'),
                      child: Text('${duration}s'),
                    ),
                  ),
              ],
            ),
            Row(
              children: [
                Expanded(
                  child: Text(
                    'Người chơi · ${selected.length}/${members.length}',
                    style: const TextStyle(fontWeight: FontWeight.bold),
                  ),
                ),
                TextButton(
                  onPressed: () => setState(() {
                    if (selected.length == members.length) {
                      excluded.addAll(
                        members.map((m) => m['participantId'] as String),
                      );
                    } else {
                      excluded.clear();
                    }
                  }),
                  child: Text(
                    selected.length == members.length
                        ? 'Bỏ chọn'
                        : 'Chọn tất cả',
                  ),
                ),
              ],
            ),
            Expanded(
              child: ListView(
                children: [
                  for (final member in members)
                    _player(member['participantId'], member['displayName']),
                ],
              ),
            ),
            const SizedBox(height: 8),
            Text(
              error ?? 'Tên chỉnh sửa chỉ dùng trong game.',
              style: TextStyle(
                fontSize: 12,
                color: error == null
                    ? _muted(context)
                    : Theme.of(context).colorScheme.error,
              ),
            ),
            const SizedBox(height: 8),
            SizedBox(
              width: double.infinity,
              child: FilledButton.icon(
                icon: const Icon(Icons.play_arrow_rounded),
                label: const Text('Bắt đầu'),
                onPressed: error != null || app.gamePending || app.recovering
                    ? null
                    : () => app.gameCommand('GAME_START', {
                        'kind': kind,
                        'seconds': duration,
                        'players': selected,
                      }),
              ),
            ),
          ],
        ),
      ),
    );
    return LayoutBuilder(
      builder: (context, box) {
        if (box.maxHeight < 340) {
          return SingleChildScrollView(
            child: SizedBox(height: 400, child: config),
          );
        }
        if (box.maxWidth < 740) {
          return Center(child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 480),
            child: config,
          ));
        }
        return Row(
          children: [
            Expanded(
              child: selected.length < 2
                  ? const Center(child: Text('Chọn người chơi để xem trước'))
                  : _GameCanvas(kind: kind, players: selected, winner: -1),
            ),
            const SizedBox(width: 16),
            SizedBox(width: 360, child: config),
          ],
        );
      },
    );
  }

  Widget _player(String id, String name) => Padding(
    key: ValueKey(id),
    padding: const EdgeInsets.symmetric(vertical: 5),
    child: Row(
      children: [
        Checkbox(
          value: !excluded.contains(id),
          onChanged: (enabled) => setState(() {
            if (enabled!) {
              excluded.remove(id);
            } else {
              excluded.add(id);
            }
          }),
        ),
        Expanded(
          child: TextFormField(
            key: ValueKey('game-name-$id'),
            enabled: !excluded.contains(id),
            initialValue: names[id] ?? name,
            inputFormatters: [LengthLimitingTextInputFormatter(100)],
            decoration: InputDecoration(isDense: true, hintText: name),
            onChanged: (value) => setState(() => names[id] = value),
          ),
        ),
      ],
    ),
  );
}

class _GameRound extends StatefulWidget {
  final JsonMap game;
  final int now;
  final VoidCallback? replay;
  const _GameRound({required this.game, required this.now, this.replay});

  @override
  State<_GameRound> createState() => _GameRoundState();
}

class _GameRoundState extends State<_GameRound>
    with SingleTickerProviderStateMixin {
  late final int duration = (widget.game['seconds'] as int) * 1000;
  late final int remaining =
      (widget.game['startsAt'] as int) + duration - widget.now;
  late final AnimationController clock;
  late final Animation<double> progress;
  int get left => math.max(0, (remaining * (1 - clock.value) / 1000).ceil());
  late int countdown;

  @override
  void initState() {
    super.initState();
    clock = AnimationController(
      vsync: this,
      duration: Duration(milliseconds: math.max(0, remaining)),
      animationBehavior: AnimationBehavior.preserve,
    );
    progress = clock.drive(Tween(begin: 1 - remaining / duration, end: 1.0));
    countdown = left;
    clock.addListener(() {
      if (left != countdown) setState(() => countdown = left);
    });
    if (remaining > 0) clock.forward();
  }

  @override
  void dispose() {
    clock.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final game = widget.game;
    final players = (game['players'] as List).cast<JsonMap>();
    final winner = game['winner'] as int;
    return Column(
      children: [
        Expanded(
          child: _GameCanvas(
            kind: game['kind'],
            players: players,
            winner: winner,
            progress: progress,
          ),
        ),
        const SizedBox(height: 10),
        Row(
          children: [
            if (left == 0)
              const Padding(
                padding: EdgeInsets.only(right: 8),
                child: Icon(
                  Icons.emoji_events_rounded,
                  color: Color(0xffdaa333),
                ),
              ),
            Expanded(
              child: Text(
                left == 0
                    ? 'Chiến thắng · #${winner + 1}  ${players[winner]['name']}'
                    : '${players.length} người chơi  ·  ${left > game['seconds'] ? 'Sẵn sàng' : 'Còn $left giây'}',
                style: const TextStyle(
                  fontSize: 17,
                  fontWeight: FontWeight.bold,
                ),
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            if (left == 0 && widget.replay != null)
              FilledButton(
                onPressed: widget.replay,
                child: const Text('Ván mới'),
              ),
          ],
        ),
      ],
    );
  }
}
