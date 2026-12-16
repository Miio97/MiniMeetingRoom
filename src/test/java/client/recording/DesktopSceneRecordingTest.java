package client.recording;

import client.media.SyntheticMicrophone;
import javafx.scene.Scene;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import org.junit.jupiter.api.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the same FX snapshot -> raw frame -> encoder path as the recording button. */
class DesktopSceneRecordingTest {
    @BeforeAll static void init() throws Exception { support.FxTestSupport.start(); }
    @Test void exportedVideoContainsChangingSceneAndAudibleAudio() throws Exception {
        try { DesktopRecorder.ffmpeg(); } catch (Exception absent) { Assumptions.abort("FFmpeg required"); }
        var profile = RecordingProfile.BALANCED;
        Path output = Path.of("target", "recording-verification", "fixed-scene-" + System.currentTimeMillis() + ".mp4").toAbsolutePath();
        Files.createDirectories(output.getParent());
        Pane source = MeetingFrameCaptureTest.fx(() -> {
            var pane = MeetingFrameCaptureTest.scene(960, 540);
            new Scene(pane); pane.applyCss(); pane.layout(); return pane;
        });
        var failure = new AtomicReference<String>();
        var microphone = new SyntheticMicrophone();
        var recorder = new DesktopRecorder(output, profile, failure::set);
        try (var session = microphone.session(); var sender = session.publisher()) {
            sender.pauseInput();
            sender.resumeInput();
            recorder.frame(MeetingFrameCaptureTest.fx(() -> MeetingFrameCapture.capture(source, profile)));
            recorder.ready().get(20, TimeUnit.SECONDS);
            long origin = System.nanoTime();
            for (int tick = 0; tick < 300; tick++) {
                if (tick == 130) {
                    long pauseStart = System.nanoTime();
                    recorder.pause();
                    long elapsed = recorder.elapsedSeconds();
                    Thread.sleep(150);
                    long frames = recorder.videoFramesWritten(), blocks = recorder.audioBlocksWritten();
                    Thread.sleep(2100); // Longer than the encoder backlog limit.
                    assertEquals(elapsed, recorder.elapsedSeconds());
                    assertEquals(frames, recorder.videoFramesWritten());
                    assertEquals(blocks, recorder.audioBlocksWritten());
                    MeetingFrameCaptureTest.fx(() -> {
                        ((Rectangle) source.getChildren().getFirst()).setFill(Color.BLUE);
                        return null;
                    });
                    recorder.resume(MeetingFrameCaptureTest.fx(() -> MeetingFrameCapture.capture(source, profile)));
                    origin += System.nanoTime() - pauseStart;
                }
                byte[] tone = new byte[960];
                for (int i = 0; i < 480; i++) {
                    short value = (short) (8000 * Math.sin(2 * Math.PI * 440 * (tick * 480 + i) / 48000));
                    tone[i * 2] = (byte)value; tone[i * 2 + 1] = (byte)(value >> 8);
                }
                if (tick == 220) sender.pauseInput();
                if (tick == 245) {
                    recorder.pause();
                    for (int i = 0; i < 20; i++) RecordingAudio.offer("paused", tone, 16, 48000, 1, 480, 1);
                    recorder.resume(MeetingFrameCaptureTest.fx(() -> MeetingFrameCapture.capture(source, profile)));
                }
                microphone.emit(tone);
                long wait = origin + (tick + 1) * 10_000_000L - System.nanoTime();
                if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
            }
        } finally { recorder.close(); }
        recorder.completion().get(20, TimeUnit.SECONDS);
        System.out.println("RECORDER_PUMPS video=" + recorder.videoFramesWritten() + " audio=" + recorder.audioBlocksWritten());
        assertTrue(recorder.videoFramesWritten() >= 55, "Must feed almost 3 seconds of video");
        assertTrue(recorder.audioBlocksWritten() >= 280, "Must feed almost 3 seconds of audio");
        var probe = FfmpegLocator.find("ffprobe.exe").orElse(null);
        if (probe != null) {
            var process = new ProcessBuilder(probe.toString(), "-v", "error", "-show_entries", "format=duration",
                    "-of", "default=noprint_wrappers=1:nokey=1", output.toString()).start();
            double duration = Double.parseDouble(new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim());
            assertEquals(0, process.waitFor());
            assertTrue(duration >= 2.9 && duration < 3.5, "A 3-second recording must not be truncated to 1 second: " + duration);
            System.out.println("VERIFIED_SCENE_DURATION=" + duration);
        }
        assertNull(failure.get(), failure.get());
        var red = decode(output, "-ss", "0.5", "-an", "-vf", "crop=2:2:320:360,scale=1:1", "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24");
        assertEquals(3, red.length);
        assertTrue((red[0] & 255) > 220 && (red[1] & 255) < 30 && (red[2] & 255) < 30, "The actual scene must be visible, not black");
        var blue = decode(output, "-ss", "1.6", "-an", "-vf", "crop=2:2:320:360,scale=1:1", "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24");
        assertEquals(3, blue.length);
        assertTrue((blue[2] & 255) > 220 && (blue[0] & 255) < 30, "Video must contain the updated scene");
        byte[] audio = decode(output, "-ss", "0.5", "-t", "1", "-vn", "-ac", "1", "-ar", "48000", "-f", "s16le");
        assertTrue(audio.length > 48000, "Audio samples present");
        double rms = rms(audio);
        assertTrue(rms > 100, "The output must contain audible audio, not only an AAC stream of silence");
        byte[] muted = decode(output, "-ss", "2.5", "-t", "0.3", "-vn", "-ac", "1", "-ar", "48000", "-f", "s16le");
        assertTrue(muted.length >= 9600 && rms(muted) < 5, "No mic signal after mute");
        System.out.println("VERIFIED_SCENE_RECORDING=" + output + " bytes=" + Files.size(output) + " rms=" + Math.round(rms));
    }
    private static double rms(byte[] audio) {
        long squares = 0;
        for (int i = 0; i + 1 < audio.length; i += 2) {
            short value = (short)((audio[i] & 255) | audio[i + 1] << 8);
            squares += (long)value * value;
        }
        return Math.sqrt(squares / (audio.length / 2.0));
    }
    private byte[] decode(Path file, String... options) throws Exception {
        var command = new java.util.ArrayList<>(java.util.List.of(DesktopRecorder.ffmpeg().toString(), "-v", "error", "-i", file.toString()));
        command.addAll(java.util.List.of(options)); command.add("pipe:1");
        var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        byte[] output = process.getInputStream().readAllBytes();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS)); assertEquals(0, process.exitValue()); return output;
    }
}
