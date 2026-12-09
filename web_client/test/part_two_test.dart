import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:crypto/crypto.dart';
import 'package:minimeeting_web/files/file_service.dart';
import 'package:minimeeting_web/state/lobby_cache.dart';

void main() {
  test(
    'Download decoder accepts a header and payload split at every byte',
    () async {
      const id = '12345678-1234-1234-1234-123456789012';
      final bytes = TransferCodec.encode(
        TransferFrame(8, id, {
          'offset': 16384,
        }, Uint8List.fromList([0, 128, 255])),
      );
      final frames = await transferFrames(
        Stream.fromIterable(bytes.map((b) => [b])),
        id,
      ).toList();
      expect(frames.single.header['offset'], 16384);
      expect(frames.single.payload, [0, 128, 255]);
      await expectLater(
        transferFrames(
          Stream.value(bytes.sublist(0, bytes.length - 1)),
          id,
        ).toList(),
        throwsException,
      );
    },
  );
  test(
    'Incremental hash reads bounded blocks and matches the whole-file digest',
    () async {
      final bytes = Uint8List.fromList(List.generate(700001, (i) => i % 251));
      final digest = await fileHash(bytes.length, (at, length) async {
        expect(length, lessThanOrEqualTo(262144));
        return Uint8List.sublistView(bytes, at, at + length);
      });
      expect(digest, sha256.convert(bytes).toString());
    },
  );
  test('Lobby cache is isolated by server and account and expires', () async {
    final a = LobbyCache(Uri.parse('https://first.test'), 1);
    await a.save('rooms', {
      'rooms': [
        {'id': 7},
      ],
    });
    expect((await a.read('rooms', const Duration(minutes: 5)))!['rooms'], [
      {'id': 7},
    ]);
    expect(
      await LobbyCache(
        Uri.parse('https://first.test'),
        2,
      ).read('rooms', const Duration(minutes: 5)),
      isNull,
    );
    expect(
      await LobbyCache(
        Uri.parse('https://second.test'),
        1,
      ).read('rooms', const Duration(minutes: 5)),
      isNull,
    );
    expect(await a.read('rooms', Duration.zero), isNull);
    await a.save('rooms', null);
    expect(await a.read('rooms', const Duration(minutes: 5)), isNull);
  });
}
