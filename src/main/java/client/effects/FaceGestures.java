package client.effects;

import client.effects.MediaPipe.Detection;
import java.util.ArrayList;
import java.util.List;

/** A single expression or head motion is sufficient. No identity or image history. */
final class FaceGestures {
    private long closedSince = -1, mouthSince = -1, last = -1, until, downAt, turnAt;
    private double turn;
    private String motion;

    List<String> labels(Detection frame, long now) {
        List<String> labels = new ArrayList<>();
        var face = frame.face();
        if (face == null || now - last > 350) {
            closedSince = mouthSince = -1;
            turn = 0;
            downAt = until = 0;
        }
        last = now;
        if (face == null) return labels;
        float left = face.score("eyeBlinkLeft"), right = face.score("eyeBlinkRight");
        if (left > .67 && right < .28) labels.add("Face_WinkLeft");
        if (right > .67 && left < .28) labels.add("Face_WinkRight");
        if (left > .65 && right > .65) {
            if (closedSince < 0) closedSince = now;
            if (now - closedSince >= 175) labels.add("Face_Closed");
        } else closedSince = -1;
        if (face.score("jawOpen") > .62) {
            if (mouthSince < 0) mouthSince = now;
            if (now - mouthSince >= 110) labels.add("Face_Open");
        } else mouthSince = -1;
        if (face.score("mouthPucker") > .68) labels.add("Face_Pucker");
        if (face.score("browInnerUp") > .62) labels.add("Face_Raise");
        if (Math.min(face.score("browDownLeft"), face.score("browDownRight")) > .46)
            labels.add("Face_Frown");
        float a = face.score("mouthSmileLeft"), b = face.score("mouthSmileRight");
        if (Math.min(a, b) > .62) labels.add("Face_Smile");
        if (Math.max(a, b) > .6 && Math.abs(a - b) > .43) labels.add("Face_Smirk");

        var l = face.middle(33, 133);
        var r = face.middle(362, 263);
        var nose = face.points()[1];
        double aspect = (double) frame.height() / frame.width();
        double dx = r.x() - l.x(), dy = (r.y() - l.y()) * aspect;
        double square = dx * dx + dy * dy;
        if (square < .0004) return labels;
        double angle = Math.atan2(dy, dx);
        if (angle > .32) labels.add("Face_TiltLeft");
        if (angle < -.32) labels.add("Face_TiltRight");
        double x = nose.x() - (r.x() + l.x()) / 2, y = (nose.y() - (r.y() + l.y()) / 2) * aspect;
        double yaw = (x * dx + y * dy) / square, pitch = (y * dx - x * dy) / square;
        if (pitch > .79) downAt = now;
        if (downAt > 0 && pitch < .57 && now - downAt < 650) {
            motion = "Face_Nod";
            until = now + 360;
            downAt = 0;
        }
        if (Math.abs(yaw) > .27) {
            if (turn * yaw < 0 && now - turnAt < 750) {
                motion = "Face_Shake";
                until = now + 360;
            }
            turn = yaw;
            turnAt = now;
        }
        if (now < until) labels.addFirst(motion);
        return labels;
    }
}
