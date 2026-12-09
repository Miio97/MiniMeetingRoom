import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:minimeeting_web/core/api_client.dart';
import 'package:minimeeting_web/files/file_service.dart';

void main() {
  const id = '00112233-4455-4677-8899-aabbccddeeff';
  test(
    'MMRF header matches Java big-endian framing and preserves binary content',
    () {
      final payload = Uint8List.fromList([0, 255, 128, 13, 10]);
      final bytes = TransferCodec.encode(
        TransferFrame(3, id, {'offset': 65536}, payload),
      );
      expect(bytes.sublist(0, 8), [0x4d, 0x4d, 0x52, 0x46, 0, 1, 0, 3]);
      expect(bytes.sublist(16, 20), [0, 0x11, 0x22, 0x33]);
      final decoded = TransferCodec.decode(bytes, expectedId: id).single;
      expect(decoded.header['offset'], 65536);
      expect(decoded.payload, payload);
    },
  );
  test(
    'Reject truncated, oversized, wrong transfer and server error frames',
    () {
      final bytes = TransferCodec.encode(TransferFrame(11, id, {'files': []}));
      expect(
        () => TransferCodec.decode(
          Uint8List.sublistView(bytes, 0, bytes.length - 1),
        ),
        throwsA(isA<MeetingException>()),
      );
      expect(
        () => TransferCodec.decode(bytes, expectedId: 'other'),
        throwsA(isA<MeetingException>()),
      );
      final malformed = Uint8List.fromList(bytes);
      ByteData.sublistView(malformed).setUint32(8, 0x7fffffff);
      expect(
        () => TransferCodec.decode(malformed),
        throwsA(isA<MeetingException>()),
      );
      final failure = TransferCodec.encode(
        TransferFrame(14, id, {'code': 'NOT_IN_ROOM'}),
      );
      expect(
        () => TransferCodec.decode(failure),
        throwsA(
          isA<MeetingException>().having((e) => e.code, 'code', 'NOT_IN_ROOM'),
        ),
      );
    },
  );
}
