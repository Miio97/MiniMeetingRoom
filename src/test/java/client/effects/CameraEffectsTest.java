package client.effects;

import client.effects.CameraEffects.*;
import client.effects.MediaPipe.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

class CameraEffectsTest {
    private static Detection frame(String gesture, float score) {
        Point[] body = new Point[17];
        Arrays.fill(body, new Point(.5f, .4f, 1));
        body[11] = new Point(.35f, .6f, 1);
        body[12] = new Point(.65f, .6f, 1);
        Point[] hand = new Point[21];
        Arrays.fill(hand, new Point(.2f, .5f, 1));
        hand[9] = new Point(.2f, .4f, 1);
        return new Detection(body, List.of(new Hand(gesture, score, hand)), null, 640, 480);
    }

    @Test void gestureTemporarilyOverridesManualAndIgnoresNoise() {
        var manual = new Sticker(null, "", null, 1, "face");
        var victory = new Sticker(null, "Victory", null, 1, "eyes");
        var options = new Settings(manual, List.of(victory), null);
        assertFalse(options.active(false));
        assertTrue(options.active(true));
        var gesture = frame("Victory", .85f);
        var lost = frame("Victory", .1f);
        var trigger = new Trigger();
        assertSame(manual, trigger.update(options, gesture, 0));
        assertSame(victory, trigger.update(options, gesture, 50));
        assertSame(victory, trigger.update(options, lost, 90));
        assertSame(victory, trigger.update(options, gesture, 135));
        assertSame(manual, trigger.update(options, lost, 310));
    }

    @Test void personalSampleMatchesPoseAndFingersBeforeCannedGesture() {
        Detection example = frame("Victory", .8f);
        var samples = new double[][] {CameraEffects.features(example)};
        var personal = new Sticker(null, "custom", samples, 1, "top");
        var standard = new Sticker(null, "Victory", null, 1, "eyes");
        var rules = List.of(standard, personal);
        assertSame(personal, CameraEffects.match(rules, example));
        example.hands().getFirst().points()[8] = new Point(.2f, .25f, 1);
        assertSame(standard, CameraEffects.match(rules, example));
        example.pose()[11] = new Point(.4f, .5f, 0);
        assertNull(CameraEffects.features(example));
    }

    @Test void localLibrariesDoNotCrossAccounts(@TempDir Path directory) throws Exception {
        var file = directory.resolve("library.db");
        var first = new EffectLibrary(file, "server/1");
        var second = new EffectLibrary(file, "server/2");
        first.save("one");
        assertEquals("", second.load());
        second.save("two");
        first.save("updated");
        assertEquals("two", second.load());
        assertEquals("updated", first.load());
    }

    private Detection expression(Map<String, Float> scores, float noseX, float noseY) {
        Point[] points = new Point[478];
        Arrays.fill(points, new Point(.5f, .5f, 1));
        points[33] = points[133] = new Point(.35f, .35f, 1);
        points[362] = points[263] = new Point(.65f, .35f, 1);
        points[1] = new Point(noseX, noseY, 1);
        return new Detection(new Point[0], List.of(), null, 400, 400, new Face(points, scores));
    }

    @Test void smileNeedsTwoFramesButNoShouldersOrHands() {
        var manual = new Sticker(null, "", null, 1, "eyes");
        var smile = new Sticker(null, "Face_Smile", null, 1, "face");
        var settings = new Settings(manual, List.of(smile), null);
        assertTrue(settings.face(true));
        assertFalse(settings.face(false));
        assertFalse(settings.hands(true));
        assertFalse(settings.pose(true));
        var face = expression(Map.of("mouthSmileLeft", .91f, "mouthSmileRight", .85f), .5f, .5f);
        var trigger = new Trigger();
        assertSame(manual, trigger.update(settings, face, 10));
        assertSame(smile, trigger.update(settings, face, 60));
        assertSame(manual, trigger.update(settings, expression(Map.of(), .5f, .5f), 155));
    }

    @Test void ignoresShortBlinkAndUsesMovementForHeadGestures() {
        var tracker = new FaceGestures();
        var eyes = expression(Map.of("eyeBlinkLeft", .9f, "eyeBlinkRight", .9f), .5f, .5f);
        assertTrue(tracker.labels(eyes, 10).isEmpty());
        assertTrue(tracker.labels(eyes, 90).isEmpty());
        assertEquals(List.of("Face_Closed"), tracker.labels(eyes, 215));
        assertTrue(tracker.labels(expression(Map.of(), .5f, .63f), 250).isEmpty());
        assertTrue(tracker.labels(expression(Map.of(), .5f, .5f), 340).contains("Face_Nod"));
        assertTrue(tracker.labels(expression(Map.of(), .38f, .5f), 920).isEmpty());
        assertTrue(tracker.labels(expression(Map.of(), .62f, .5f), 1010).contains("Face_Shake"));
    }

    @Test void customPoseToleratesOneOccludedElbowButRejectsMissingHands() {
        var sample = frame("", 0);
        var custom = new Sticker(null, "custom", new double[][] {CameraEffects.features(sample)}, 1, "top");
        sample.pose()[13] = new Point(.1f, .3f, 0);
        assertSame(custom, CameraEffects.match(List.of(custom), sample));
        assertNull(CameraEffects.match(List.of(custom), new Detection(sample.pose(), List.of(), null, 640, 480)));
    }

    @Test void filtersWorkWithoutHostGrantAndColorDoesNotRequireAi() throws Exception {
        var effects = new CameraEffects();
        var image = new BufferedImage(120, 120, BufferedImage.TYPE_INT_RGB);
        image.setRGB(60, 60, 0xff4422);
        effects.apply("""
                {"background":"","stickers":[],"filter":{"amount":100,"saturation":-100}}
                """);
        var mono = effects.settings();
        assertTrue(mono.active(false));
        assertFalse(mono.face(false));
        assertFalse(mono.pose(false));
        mono.filter().render(image, null);
        int rgb = image.getRGB(60, 60);
        assertEquals(rgb & 255, (rgb >> 16) & 255);
        effects.apply("""
                {"background":"","stickers":[],"filter":{"amount":100,"glow":80}}
                """);
        assertTrue(effects.settings().face(false));
        effects.settings().filter().render(image, expression(Map.of(), .5f, .5f).face());
        assertTrue((image.getRGB(70, 52) & 255) > 10);
        assertEquals(0, image.getRGB(5, 5) & 255);
    }
}
