import 'dart:async';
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
  static Uint8List encode(TransferFrame frame, {int? followingBytes}) {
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
    data.setUint32(12, followingBytes ?? frame.payload.length);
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

class _Digest implements Sink<Digest> {
  late Digest value;
  @override
  void add(Digest digest) {
    value = digest;
  }

  @override
  void close() {}
}

Future<String> fileHash(
  int length,
  Future<Uint8List> Function(int, int) read,
) async {
  final result = _Digest();
  final hash = sha256.startChunkedConversion(result);
  for (var at = 0; at < length;) {
    final n = (length - at).clamp(0, 262144);
    final block = await read(at, n);
    if (block.length != n) throw const MeetingException('INVALID_PARTIAL');
    hash.add(block);
    at += n;
  }
  hash.close();
  return result.value.toString();
}

/// Fetch delivers arbitrary byte boundaries, including splits inside a frame header.
Stream<TransferFrame> transferFrames(Stream<List<int>> body, String id) async* {
  final input = StreamIterator(body);
  var block = <int>[], at = 0;
  Future<Uint8List?> read(int size, {bool eof = false}) async {
    final result = Uint8List(size);
    var filled = 0;
    while (filled < size) {
      if (at == block.length) {
        if (!await input.moveNext()) {
          if (eof && filled == 0) return null;
          throw const MeetingException('TRANSFER_INCOMPLETE');
        }
        block = input.current;
        at = 0;
        continue;
      }
      final count = (block.length - at).clamp(0, size - filled);
      result.setRange(filled, filled + count, block, at);
      filled += count;
      at += count;
    }
    return result;
  }

  try {
    while (true) {
      final header = await read(32, eof: true);
      if (header == null) return;
      final view = ByteData.sublistView(header);
      final h = view.getUint32(8), p = view.getUint32(12);
      if (h > 16384 || p > 262144) throw const MeetingException('FRAME_LIMIT');
      final frame = Uint8List(32 + h + p)
        ..setAll(0, header)
        ..setAll(32, (await read(h + p))!);
      yield TransferCodec.decode(frame, expectedId: id).single;
    }
  } finally {
    await input.cancel();
  }
}

class FileService {
  static const maximum = 512 * 1024 * 1024;
  static const inlineMaximum = 64 * 1024 * 1024;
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
    bool batches = false,
    bool Function()? current,
  }) async {
    if (file.size > maximum) {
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
      if (offset < 0 || offset > file.size) {
        throw const MeetingException('INVALID_OFFSET');
      }
    }
    final header = TransferCodec.encode(
      TransferFrame(1, id, {
        'roomId': room,
        'roomIdentity': roomIdentity,
        'originalName': file.name,
        'mimeType': file.mimeType,
        'sizeBytes': file.size,
        'checksum': await fileHash(file.size, file.read),
      }),
    );
    do {
      if (current != null && !current()) throw const MeetingException('ROOM_LEFT');
      final initialOffset = offset;
      final limit = batches ? (offset + 8 * 1048576).clamp(0, file.size) : file.size;
      final request = <Uint8List>[header];
      while (offset < limit) {
        final end = (offset + 65536).clamp(0, limit);
        request.add(
          TransferCodec.encode(
            TransferFrame(3, id, {'offset': offset}),
            followingBytes: end - offset,
          ),
        );
        offset = end;
      }
      request.add(TransferCodec.encode(TransferFrame(offset == file.size ? 4 : 13, id, {})));
      final result = TransferCodec.decode(
        await uploadFileFrames(api, file, request, initialOffset),
        expectedId: id,
      ).last;
      if (result.type == 4) return result.header;
      if (result.type != 13 || result.header['offset'] != offset) {
        throw const MeetingException('TRANSFER_INCOMPLETE');
      }
    } while (offset < file.size);
    throw const MeetingException('TRANSFER_INCOMPLETE');
  }

  Future<void> cancel(String transferId) async {
    TransferCodec.decode(
      await api.transfer(
        TransferCodec.encode(TransferFrame(12, transferId, {})),
      ),
      expectedId: transferId,
    );
  }

  Future<void> downloadToDisk(
    String account,
    JsonMap file,
    DirectFiles peers,
    bool Function() current, {
    Future<JsonMap> Function()? backup,
  }) async {
    final length = file['sizeBytes'] as int;
    if (length < 0 || length > maximum) {
      throw const MeetingException('FILE_TOO_LARGE');
    }
    final checksum = file['checksum'] as String;
    final key = sha256
        .convert(
          utf8.encode(
            jsonEncode([
              api.base.origin,
              account,
              file['roomId'],
              file['id'],
              file['rtc'] == true,
              checksum,
            ]),
          ),
        )
        .toString();
    final disk = await PartialFile.open(key);
    try {
      var offset = disk.size;
      if (offset > length) {
        await disk.reset();
        offset = 0;
      }
      void checkRoom() {
        if (!current()) throw const MeetingException('ROOM_LEFT');
      }

      Future<void> write(Uint8List bytes) async {
        checkRoom();
        if (bytes.isEmpty || offset + bytes.length > length) {
          throw const MeetingException('INVALID_OFFSET');
        }
        await disk.write(offset, bytes);
        offset += bytes.length;
      }

      checkRoom();
      if (file['rtc'] == true) {
        try {
          await peers.receive(file['id'] as int, length, offset, write);
        } on MeetingException catch (failure) {
          if (failure.code != 'P2P_UNAVAILABLE' || backup == null) rethrow;
          checkRoom();
          file = await backup();
          checkRoom();
        }
      }
      if (file['rtc'] != true) {
        final id = newId();
        final prefix = offset == 0 ? '' : await fileHash(offset, disk.read);
        checkRoom();
        final body = await api.transferStream(
          TransferCodec.encode(
            TransferFrame(6, id, {
              'fileId': file['id'],
              'offset': offset,
              'checksum': checksum,
              'prefixChecksum': prefix,
            }),
          ),
        );
        var accepted = false, done = false;
        await for (final frame in transferFrames(body, id)) {
          checkRoom();
          if (done) throw const MeetingException('INVALID_FRAME');
          if (!accepted &&
              frame.type == 7 &&
              frame.header['offset'] == offset &&
              frame.header['file']?['id'] == file['id'] &&
              frame.header['file']?['checksum'] == checksum) {
            accepted = true;
          } else if (accepted &&
              frame.type == 8 &&
              frame.header['offset'] == offset) {
            await write(frame.payload);
          } else if (accepted &&
              frame.type == 9 &&
              frame.header['id'] == file['id'] &&
              frame.header['checksum'] == checksum) {
            done = true;
          } else {
            throw const MeetingException('INVALID_FRAME');
          }
        }
        if (!done) throw const MeetingException('TRANSFER_INCOMPLETE');
      }
      if (offset != length) throw const MeetingException('TRANSFER_INCOMPLETE');
      if (await fileHash(length, disk.read) != checksum) {
        await disk.reset();
        throw const MeetingException('CHECKSUM_MISMATCH');
      }
      checkRoom();
      await disk.save(file['originalName'] as String);
    } on MeetingException catch (e) {
      if (e.code == 'PREFIX_MISMATCH' || e.code == 'INVALID_PREFIX') {
        await disk.reset();
      }
      rethrow;
    } finally {
      disk.close();
    }
  }

  // Inline board images need decoded bytes; ordinary file downloads use downloadToDisk.
  Future<Uint8List> download(JsonMap file) async {
    if ((file['sizeBytes'] as num) > inlineMaximum) {
      throw const MeetingException(
        'FILE_TOO_LARGE',
        'Ảnh bảng trắng vượt giới hạn 64 MiB.',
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
