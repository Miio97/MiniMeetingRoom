package client.recording;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class DesktopRecorderTest {
    @TempDir Path directory;
    @Test void waitsForActualSceneFrameBeforeBecomingReady() throws Exception {
        try { DesktopRecorder.ffmpeg(); } catch (Exception missing) { Assumptions.abort("FFmpeg unavailable"); }
        var recorder = new DesktopRecorder(directory.resolve("wait-for-scene.mp4"), RecordingProfile.ECO, ignored -> {});
        try {
            var ready = recorder.ready();
            assertThrows(TimeoutException.class, () -> ready.get(500, TimeUnit.MILLISECONDS));
            recorder.frame(new byte[854 * 480 * 4]);
            ready.get(20, TimeUnit.SECONDS);
            Thread.sleep(300);
            recorder.pause(); // Leaving the meeting while paused must still flush both streams.
        } finally { recorder.close(); }
        recorder.completion().get(20, TimeUnit.SECONDS);
    }
    @Test void writesPlayableLocalMp4WithAudioAndVideo() throws Exception {
        try { DesktopRecorder.ffmpeg(); } catch (Exception missing) { Assumptions.abort("FFmpeg unavailable"); }
        var error = new AtomicReference<String>();
        var recorder = new DesktopRecorder(directory.resolve("recording.mp4"), RecordingProfile.ECO, error::set);
        try {
            var pixels = new byte[854*480*4];
            for (int i=0;i<pixels.length;i+=4) { pixels[i+1]=(byte)150; pixels[i+3]=(byte)255; }
            recorder.frame(pixels);
            recorder.ready().get(20,TimeUnit.SECONDS);
            Thread.sleep(2500);
        } finally { recorder.close(); }
        var file = recorder.completion().get(20,TimeUnit.SECONDS);
        assertNull(error.get()); assertTrue(Files.size(file)>1000);
        System.out.println("RECORDING_DESKTOP bytes=" + Files.size(file));
        var ffprobe = FfmpegLocator.find("ffprobe.exe").orElse(null);
        if (ffprobe != null) {
            var probe=new ProcessBuilder(ffprobe.toString(),"-v","error","-show_entries","stream=codec_name,width,height,duration","-of","json",file.toString()).start();
            String data=new String(probe.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0,probe.waitFor());
            var streams=com.google.gson.JsonParser.parseString(data).getAsJsonObject().getAsJsonArray("streams");
            assertEquals(2, streams.size());
            var video=streams.get(0).getAsJsonObject(); var audio=streams.get(1).getAsJsonObject();
            assertEquals("h264", video.get("codec_name").getAsString()); assertEquals(854, video.get("width").getAsInt());
            assertEquals("aac", audio.get("codec_name").getAsString());
            assertTrue(Math.abs(video.get("duration").getAsDouble()-audio.get("duration").getAsDouble())<.2,data);
            System.out.println("RECORDING_DESKTOP avDurationDeltaMs=" + Math.round(1000*Math.abs(video.get("duration").getAsDouble()-audio.get("duration").getAsDouble())));
        }
    }
}
