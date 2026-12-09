import 'dart:convert';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';

import '../core/api_client.dart';
import '../signaling/signaling_client.dart';
import '../platform/platform.dart';

class TransferFrame {
  final int type;
  final String id;
  final JsonMap header;
  final Uint8List payload;
  TransferFrame(this.type, this.id, this.header, [Uint8List? payload])
    : payload = payload ?? Uint8List(0);
}

/// Same bounded big-endian MMRF protocol as JavaFX, transported over HTTPS.
class TransferCodec {
  static Uint8List encode(TransferFrame frame) {
    final header = utf8.encode(jsonEncode(frame.header));
    if (header.length > 16384 || frame.payload.length > 262144) {
      throw const MeetingException('FRAME_LIMIT');
    }
    final bytes = Uint8List(32 + header.length + frame.payload.length);
    final data = ByteData.sublistView(bytes);
    data.setUint32(0, 0x4d4d5246);
    data.setUint16(4, 1);
    data.setUint16(6, frame.type);
    data.setUint32(8, header.length);
    data.setUint32(12, frame.payload.length);
    final uuid = frame.id.replaceAll('-', '');
    for (var i = 0; i < 16; i++) {
      bytes[16 + i] = int.parse(uuid.substring(i * 2, i * 2 + 2), radix: 16);
    }
    bytes.setRange(32, 32 + header.length, header);
    bytes.setRange(32 + header.length, bytes.length, frame.payload);
    return bytes;
  }

  static List<TransferFrame> decode(Uint8List bytes, {String? expectedId}) {
    final frames = <TransferFrame>[];
    var offset = 0;
    final data = ByteData.sublistView(bytes);
    while (offset < bytes.length) {
      if (bytes.length - offset < 32 ||
          data.getUint32(offset) != 0x4d4d5246 ||
          data.getUint16(offset + 4) != 1) {
        throw const MeetingException('INVALID_FRAME');
      }
      final type = data.getUint16(offset + 6);
      final h = data.getUint32(offset + 8), p = data.getUint32(offset + 12);
      if (h > 16384 || p > 262144 || offset + 32 + h + p > bytes.length) {
        throw const MeetingException('FRAME_LIMIT');
      }
      final uuid = bytes
          .sublist(offset + 16, offset + 32)
          .map((e) => e.toRadixString(16).padLeft(2, '0'))
          .join();
      final id =
          '${uuid.substring(0, 8)}-${uuid.substring(8, 12)}-${uuid.substring(12, 16)}-${uuid.substring(16, 20)}-${uuid.substring(20)}';
      if (expectedId != null && id != expectedId) {
        throw const MeetingException('INVALID_TRANSFER');
      }
      final header = jsonDecode(
        utf8.decode(bytes.sublist(offset + 32, offset + 32 + h)),
      ) as JsonMap;
      if ([5, 10, 14].contains(type)) {
        throw MeetingException(
          header['code'] as String? ?? 'TRANSFER_FAILED',
          header['message'] as String? ?? '',
        );
      }
      frames.add(
        TransferFrame(
          type,
          id,
          header,
          Uint8List.sublistView(bytes, offset + 32 + h, offset + 32 + h + p),
        ),
      );
      offset += 32 + h + p;
    }
    if (frames.isEmpty) throw const MeetingException('EMPTY_TRANSFER');
    return frames;
  }
}

class FileService {
  static const maximum = 64 * 1024 * 1024;
  final ApiClient api;
  FileService(this.api);
  Future<List<JsonMap>> list(int room) async {
    final id = newId();
    final response = await api.transfer(
      TransferCodec.encode(
        TransferFrame(19, id, {'roomId': room, 'afterId': 0}),
      ),
    );
    final frame = TransferCodec.decode(response, expectedId: id).single;
    if (frame.type != 11) throw const MeetingException('INVALID_FRAME');
    return (frame.header['files'] as List).cast<JsonMap>();
  }

  Future<JsonMap> upload(
    int room,
    String roomIdentity,
    PickedFile file, {
    required String transferId,
    bool resume = false,
  }) async {
    if (file.bytes.length > maximum) {
      throw const MeetingException('FILE_TOO_LARGE');
    }
    final id = transferId;
    var offset = 0;
    if (resume) {
      final status = await api.transfer(
        TransferCodec.encode(TransferFrame(13, id, {})),
      );
      final frame = TransferCodec.decode(status, expectedId: id).last;
      if (frame.type == 4) return frame.header;
      offset = frame.header['offset'] as int;
      if (offset < 0 || offset > file.bytes.length) {
        throw const MeetingException('INVALID_OFFSET');
      }
    }
    final request = BytesBuilder(copy: false)
      ..add(
        TransferCodec.encode(
          TransferFrame(1, id, {
            'roomId': room,
            'roomIdentity': roomIdentity,
            'originalName': file.name,
            'mimeType': file.mimeType,
            'sizeBytes': file.bytes.length,
            'checksum': sha256.convert(file.bytes).toString(),
          }),
        ),
      );
    while (offset < file.bytes.length) {
      final end = (offset + 65536).clamp(0, file.bytes.length);
      request.add(
        TransferCodec.encode(
          TransferFrame(3, id, {
            'offset': offset,
          }, Uint8List.sublistView(file.bytes, offset, end)),
        ),
      );
      offset = end;
    }
    request.add(TransferCodec.encode(TransferFrame(4, id, {})));
    final result = TransferCodec.decode(
      await api.transfer(request.takeBytes()),
      expectedId: id,
    );
    if (result.last.type != 4) {
      throw const MeetingException('TRANSFER_INCOMPLETE');
    }
    return result.last.header;
  }

  Future<void> cancel(String transferId) async {
    TransferCodec.decode(
      await api.transfer(
        TransferCodec.encode(TransferFrame(12, transferId, {})),
      ),
      expectedId: transferId,
    );
  }

  Future<Uint8List> download(JsonMap file) async {
    if ((file['sizeBytes'] as num) > maximum) {
      throw const MeetingException(
        'FILE_TOO_LARGE',
        'Dùng desktop để tải tệp lớn hơn 64 MiB.',
      );
    }
    final id = newId();
    final frames = TransferCodec.decode(
      await api.transfer(
        TransferCodec.encode(
          TransferFrame(6, id, {
            'fileId': file['id'],
            'offset': 0,
            'checksum': file['checksum'],
          }),
        ),
      ),
      expectedId: id,
    );
    if (frames.first.type != 7 || frames.last.type != 9) {
      throw const MeetingException('TRANSFER_INCOMPLETE');
    }
    final result = BytesBuilder(copy: false);
    var offset = 0;
    for (final frame in frames.where((frame) => frame.type == 8)) {
      if (frame.header['offset'] != offset) {
        throw const MeetingException('INVALID_OFFSET');
      }
      result.add(frame.payload);
      offset += frame.payload.length;
    }
    final bytes = result.takeBytes();
    if (bytes.length != file['sizeBytes'] ||
        sha256.convert(bytes).toString() != file['checksum']) {
      throw const MeetingException('CHECKSUM_MISMATCH');
    }
    return bytes;
  }
}
