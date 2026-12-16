import 'dart:convert';
import 'dart:typed_data';

import 'package:http/http.dart' as http;

typedef JsonMap = Map<String, dynamic>;

class MeetingException implements Exception {
  final String code;
  final String message;
  const MeetingException(this.code, [this.message = '']);
  @override
  String toString() => message.isEmpty ? code : message;
}

class ApiClient {
  final Uri base;
  final http.Client _http;
  String? token;
  ApiClient(this.base, {http.Client? client}) : _http = client ?? http.Client();
  Map<String, String> get headers => {
    if (token != null) 'Authorization': 'Bearer $token',
  };
  Future<JsonMap> request(
    String path, {
    JsonMap? body,
    String? requestId,
  }) async {
    final uri = base.resolve('/api/v1/$path');
    final result =
        await (body == null
                ? _http.get(uri, headers: headers)
                : _http.post(
                    uri,
                    headers: {
                      ...headers,
                      'Content-Type': 'application/json',
                      'Idempotency-Key': ?requestId,
                    },
                    body: jsonEncode(body),
                  ))
            .timeout(const Duration(seconds: 25));
    final value = jsonDecode(utf8.decode(result.bodyBytes)) as JsonMap;
    if (result.statusCode >= 400 || value['success'] == false) {
      throw MeetingException(
        value['code'] as String? ?? 'HTTP_ERROR',
        value['message'] as String? ?? '',
      );
    }
    return value;
  }

  Future<JsonMap> avatar(
    String action, {
    int target = 0,
    String version = '',
    Uint8List? image,
    String? ticket,
  }) async {
    final response = await _http
        .post(
          base.resolve('/api/v1/avatar/$action'),
          headers: {
            'Authorization': 'Bearer ${ticket ?? token}',
            'Content-Type': 'application/octet-stream',
            'X-Avatar-Target': '$target',
            if (version.isNotEmpty) 'X-Avatar-Version': version,
          },
          body: image ?? Uint8List(0),
        )
        .timeout(const Duration(seconds: 25));
    final value = jsonDecode(utf8.decode(response.bodyBytes)) as JsonMap;
    if (response.statusCode != 200 || value['success'] != true) {
      throw MeetingException(value['code'] as String? ?? 'INVALID_AVATAR');
    }
    return value;
  }

  Future<Uint8List> transfer(Uint8List body) async {
    final result = await _http
        .post(
          base.resolve('/api/v1/transfers'),
          headers: {
            ...headers,
            'Content-Type': 'application/vnd.minimeeting.transfer',
          },
          body: body,
        )
        .timeout(const Duration(minutes: 3));
    if (result.statusCode != 200) {
      final error = jsonDecode(result.body) as JsonMap;
      throw MeetingException(error['code'] as String? ?? 'TRANSFER_FAILED');
    }
    return result.bodyBytes;
  }

  Future<Stream<List<int>>> transferStream(Uint8List body) async {
    final request = http.Request('POST', base.resolve('/api/v1/transfers'))
      ..headers.addAll({
        ...headers,
        'Content-Type': 'application/vnd.minimeeting.transfer',
      })
      ..bodyBytes = body;
    final response = await _http
        .send(request)
        .timeout(const Duration(seconds: 30));
    if (response.statusCode != 200) {
      await response.stream.drain<void>();
      throw MeetingException('HTTP_${response.statusCode}');
    }
    return response.stream.timeout(const Duration(seconds: 30));
  }

  void close() => _http.close();
}
