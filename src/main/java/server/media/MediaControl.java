package server.media;

import com.google.gson.JsonObject;

import common.signaling.SignalMessage;

import server.signalingapi.SignalingServer;

public interface MediaControl {
    JsonObject handle(SignalingServer.Connection connection, SignalMessage request)
            throws Exception;

    void validated(SignalingServer.Connection connection);

    void revoke(String connectionId);

    void stopParticipant(String roomId, String participant, String kind);
}
