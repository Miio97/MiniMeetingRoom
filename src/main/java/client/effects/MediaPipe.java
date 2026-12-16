package client.effects;

import com.sun.jna.*;
import com.sun.jna.ptr.PointerByReference;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Windows x64 MediaPipe Tasks C API, pinned to the ABI in PrepareEffects.java.
 * Each instance is confined to one inference thread. Copy results before closing the C structs. */
public final class MediaPipe implements AutoCloseable {
    public record Point(float x, float y, float visibility) {}
    public record Hand(String gesture, float score, Point[] points) {}
    public record Face(Point[] points, Map<String, Float> scores) {
        public float score(String label) { return scores.getOrDefault(label, 0f); }
        public Point middle(int a, int b) {
            return new Point((points[a].x + points[b].x) / 2, (points[a].y + points[b].y) / 2, 1);
        }
    }
    public record Detection(Point[] pose, List<Hand> hands, float[] mask, int width, int height, Face face) {
        public Detection(Point[] pose, List<Hand> hands, float[] mask, int width, int height) {
            this(pose, hands, mask, width, height, null);
        }
    }

    public interface Api extends Library {
        int MpImageCreateFromUint8Data(int format, int width, int height, byte[] pixels, int size,
                                       PointerByReference image, PointerByReference error);
        void MpImageFree(Pointer image);
        int MpImageDataFloat32(Pointer image, PointerByReference pixels, PointerByReference error);
        void MpErrorFree(Pointer error);
        int MpFaceLandmarkerCreate(FaceOptions options, PointerByReference handle, PointerByReference error);
        int MpFaceLandmarkerDetectImage(Pointer task, Pointer image, Pointer options,
                                        FaceResult result, PointerByReference error);
        void MpFaceLandmarkerCloseResult(FaceResult result);
        int MpFaceLandmarkerClose(Pointer handle, PointerByReference error);
        int MpGestureRecognizerCreate(GestureOptions options, PointerByReference handle, PointerByReference error);
        int MpGestureRecognizerRecognizeImage(Pointer task, Pointer image, Pointer options,
                                               GestureResult result, PointerByReference error);
        void MpGestureRecognizerCloseResult(GestureResult result);
        int MpGestureRecognizerClose(Pointer handle, PointerByReference error);
        int MpPoseLandmarkerCreate(PoseOptions options, PointerByReference handle, PointerByReference error);
        int MpPoseLandmarkerDetectImage(Pointer task, Pointer image, Pointer options,
                                         PoseResult result, PointerByReference error);
        void MpPoseLandmarkerCloseResult(PoseResult result);
        int MpPoseLandmarkerClose(Pointer handle, PointerByReference error);
    }

    @Structure.FieldOrder({"buffer","length","path","delegate","environment","system","version","ca"})
    public static class Model extends Structure implements Structure.ByValue {
        public Pointer buffer, path, version, ca;
        public int length, delegate, environment, system;
    }

    @Structure.FieldOrder({"locale","limit","threshold","allow","allowCount","deny","denyCount"})
    public static class Classifier extends Structure implements Structure.ByValue {
        public Pointer locale, allow, deny;
        public int limit = -1, allowCount, denyCount;
        public float threshold;
    }

    @Structure.FieldOrder({"model","mode","count","detection","presence","tracking","canned","custom","callback"})
    public static class GestureOptions extends Structure {
        public Model model = new Model();
        public int mode = 1, count = 2;
        public float detection = .5f, presence = .5f, tracking = .5f;
        public Classifier canned = new Classifier(), custom = new Classifier();
        public Pointer callback;
    }

    @Structure.FieldOrder({"model","mode","count","detection","presence","tracking","mask","callback"})
    public static class PoseOptions extends Structure {
        public Model model = new Model();
        public int mode = 1, count = 1;
        public float detection = .45f, presence = .45f, tracking = .5f;
        public byte mask;
        public Pointer callback;
    }

    @Structure.FieldOrder({"gestures","gestureCount","sides","sideCount","landmarks","count","world","worldCount"})
    public static class GestureResult extends Structure {
        public Pointer gestures, sides, landmarks, world;
        public int gestureCount, sideCount, count, worldCount;
    }

    @Structure.FieldOrder({"masks","maskCount","landmarks","count","world","worldCount"})
    public static class PoseResult extends Structure {
        public Pointer masks, landmarks, world;
        public int maskCount, count, worldCount;
    }

    @Structure.FieldOrder({"model","mode","count","detection","presence","tracking","blendshapes","matrices","callback"})
    public static class FaceOptions extends Structure {
        public Model model = new Model();
        public int mode = 1, count = 1;
        public float detection = .5f, presence = .5f, tracking = .5f;
        public byte blendshapes = 1, matrices;
        public Pointer callback;
    }

    @Structure.FieldOrder({"landmarks","count","scores","scoreCount","matrices","matrixCount"})
    public static class FaceResult extends Structure {
        public Pointer landmarks, scores, matrices;
        public int count, scoreCount, matrixCount;
    }

    private final Api api = Native.load("libmediapipe", Api.class);
    private final PointerByReference error = new PointerByReference();
    private final boolean background;
    private Pointer pose, hands, face;

    public MediaPipe(boolean background) {
        this.background = background;
    }

    private void createPose() throws IOException {
        var options = new PoseOptions();
        options.mask = (byte) (background ? 1 : 0);
        var handle = new PointerByReference();
        try (var model = load(options.model, "pose_landmarker_lite")) {
            check(api.MpPoseLandmarkerCreate(options, handle, error));
        }
        pose = handle.getValue();
    }

    private static Memory load(Model model, String name) throws IOException {
        try (var in = Objects.requireNonNull(MediaPipe.class.getResourceAsStream("/effects/models/" + name + ".task"))) {
            byte[] bytes = in.readAllBytes();
            var data = new Memory(bytes.length);
            data.write(0, bytes, 0, bytes.length);
            model.buffer = data;
            model.length = bytes.length;
            return data;
        }
    }

    private void check(int code) {
        if (code == 0) return;
        Pointer reason = error.getValue();
        String message = reason == null ? "MediaPipe error " + code : reason.getString(0);
        if (reason != null) api.MpErrorFree(reason);
        error.setValue(null);
        throw new IllegalStateException(message);
    }

    public Detection detect(byte[] rgba, int width, int height, boolean recognize) throws IOException {
        return detect(rgba, width, height, recognize, true, false);
    }

    public Detection detect(byte[] rgba, int width, int height, boolean recognize,
                            boolean bodyRequired, boolean faceRequired) throws IOException {
        if (width < 1 || height < 1 || 4L * width * height != rgba.length)
            throw new IllegalArgumentException("Invalid camera frame");
        var image = new PointerByReference();
        check(api.MpImageCreateFromUint8Data(2, width, height, rgba, rgba.length, image, error));
        try {
            Face found = faceRequired ? detectFace(image.getValue()) : null;
            List<Hand> gestures = recognize ? recognize(image.getValue()) : List.of();
            if (!bodyRequired && !background)
                return new Detection(new Point[0], gestures, null, width, height, found);
            if (pose == null) createPose();
            var result = new PoseResult();
            check(api.MpPoseLandmarkerDetectImage(pose, image.getValue(), null, result, error));
            try {
                Point[] body = result.count > 0 ? points(result.landmarks, 0) : new Point[0];
                float[] mask = null;
                if (result.maskCount > 0) {
                    var data = new PointerByReference();
                    check(api.MpImageDataFloat32(result.masks.getPointer(0), data, error));
                    mask = data.getValue().getFloatArray(0, width * height);
                }
                return new Detection(body, gestures, mask, width, height, found);
            } finally {
                api.MpPoseLandmarkerCloseResult(result);
            }
        } finally {
            api.MpImageFree(image.getValue());
        }
    }

    private Face detectFace(Pointer image) throws IOException {
        if (face == null) {
            var options = new FaceOptions();
            var handle = new PointerByReference();
            try (var model = load(options.model, "face_landmarker")) {
                check(api.MpFaceLandmarkerCreate(options, handle, error));
            }
            face = handle.getValue();
        }
        var result = new FaceResult();
        check(api.MpFaceLandmarkerDetectImage(face, image, null, result, error));
        try {
            if (result.count == 0 || result.scoreCount == 0) return null;
            var scores = new HashMap<String, Float>();
            var entries = result.scores.getPointer(0);
            // CategoryC on x64 contains an int, a float and two string pointers.
            for (int i = 0; i < result.scores.getInt(8); i++) {
                var category = entries.share(24L * i);
                scores.put(category.getPointer(8).getString(0), category.getFloat(4));
            }
            return new Face(points(result.landmarks, 0), scores);
        } finally {
            api.MpFaceLandmarkerCloseResult(result);
        }
    }

    private List<Hand> recognize(Pointer image) throws IOException {
        if (hands == null) {
            var options = new GestureOptions();
            var handle = new PointerByReference();
            try (var model = load(options.model, "gesture_recognizer")) {
                check(api.MpGestureRecognizerCreate(options, handle, error));
            }
            hands = handle.getValue();
        }
        var result = new GestureResult();
        check(api.MpGestureRecognizerRecognizeImage(hands, image, null, result, error));
        try {
            List<Hand> found = new ArrayList<>();
            for (int i = 0; i < result.count; i++) {
                Pointer categories = i < result.gestureCount ? result.gestures.share(i * 16L) : null;
                Pointer best = categories != null && categories.getInt(8) > 0 ? categories.getPointer(0) : null;
                found.add(new Hand(best == null ? "" : best.getPointer(8).getString(0),
                        best == null ? 0 : best.getFloat(4), points(result.landmarks, i)));
            }
            return found;
        } finally {
            api.MpGestureRecognizerCloseResult(result);
        }
    }

    // x64: each list is { pointer, uint32 count, padding }. NormalizedLandmark is 40 bytes.
    private static Point[] points(Pointer lists, int index) {
        Pointer list = lists.share(index * 16L);
        Pointer data = list.getPointer(0);
        Point[] points = new Point[list.getInt(8)];
        for (int i = 0; i < points.length; i++) {
            Pointer point = data.share(i * 40L);
            points[i] = new Point(point.getFloat(0), point.getFloat(4),
                    point.getByte(12) == 0 ? 1f : point.getFloat(16));
        }
        return points;
    }

    @Override public void close() {
        try {
            if (hands != null) check(api.MpGestureRecognizerClose(hands, error));
        } finally {
            try {
                if (pose != null) check(api.MpPoseLandmarkerClose(pose, error));
            } finally {
                if (face != null) check(api.MpFaceLandmarkerClose(face, error));
            }
        }
    }
}
