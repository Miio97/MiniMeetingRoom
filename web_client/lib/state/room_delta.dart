import '../core/api_client.dart';

/// Keeps the two participant lists in the same order as a server room snapshot.
JsonMap applyRoomDelta(JsonMap room, JsonMap delta) {
  final collaboration = room['collaborationRoom'] as JsonMap;
  final people = List<JsonMap>.from(room['participants'] as List);
  final identities = List<JsonMap>.from(collaboration['participants'] as List);
  final host = delta['host'] ?? room['hostParticipantId'];
  final locked = delta['locked'] ?? room['locked'];
  var hostId = collaboration['hostId'];
  final member = delta['member'] as JsonMap?;
  if (member != null) {
    final index = people.indexWhere(
      (p) => p['participantId'] == member['participantId'],
    );
    final identity = {
      'userId': delta['userId'],
      'displayName': member['displayName'],
      'role': member['role'] == 'HOST' ? 'CHU_PHONG' : 'THANH_VIEN',
    };
    if (index < 0) {
      people.add(member);
      identities.add(identity);
    } else {
      people[index] = member;
      identities[index] = identity;
    }
  }
  if (delta['removed'] != null) {
    final index = people.indexWhere(
      (p) => p['participantId'] == delta['removed'],
    );
    if (index >= 0) {
      people.removeAt(index);
      identities.removeAt(index);
    }
  }
  if (delta['host'] != null) {
    for (var i = 0; i < people.length; i++) {
      final isHost = people[i]['participantId'] == host;
      if (isHost) hostId = identities[i]['userId'];
      final role = isHost ? 'HOST' : 'MEMBER';
      if (people[i]['role'] == role) continue;
      people[i] = {...people[i], 'role': role};
      identities[i] = {
        ...identities[i],
        'role': isHost ? 'CHU_PHONG' : 'THANH_VIEN',
      };
    }
  }
  return {
    ...room,
    'revision': delta['revision'],
    'participants': people,
    'hostParticipantId': host,
    'locked': locked,
    'collaborationRoom': {
      ...collaboration,
      'hostId': hostId,
      'locked': locked,
      'people': people.length,
      'participants': identities,
    },
  };
}
