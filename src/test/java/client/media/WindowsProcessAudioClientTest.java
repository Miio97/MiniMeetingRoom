package client.media;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named="mmr.test.client.native", matches="true")
@Timeout(30)
class WindowsProcessAudioClientTest {
    @Test void includesOnlySelectedApplicationWhileAnotherApplicationPlays() throws Exception {
        Process wanted = tone(440), other = tone(1200);
        var meter = new Meter();
        try (var input = new WindowsSystemAudioInput()) {
            input.targetProcess(wanted.pid());
            input.start(meter::accept);
            wanted.getOutputStream().write(10); wanted.getOutputStream().flush();
            other.getOutputStream().write(10); other.getOutputStream().flush();
            assertTrue(wanted.waitFor(8, TimeUnit.SECONDS));
            assertTrue(other.waitFor(8, TimeUnit.SECONDS));
            Thread.sleep(250);
            assertFalse(input.failed());
            assertTrue(meter.amplitude(440) > .015, "Selected application must be audible");
            assertTrue(meter.amplitude(1200) < meter.amplitude(440)*.1, "Other application's tone must be excluded");
            System.out.printf(java.util.Locale.ROOT, "PROCESS_AUDIO selected=%.5f other=%.5f%n", meter.amplitude(440), meter.amplitude(1200));
        } finally { wanted.destroyForcibly(); other.destroyForcibly(); }
    }
    private static Process tone(int frequency) throws Exception {
        var java = Path.of(System.getProperty("java.home"), "bin", "java.exe");
        var process = new ProcessBuilder(java.toString(), "-cp", Path.of("target/test-classes").toAbsolutePath().toString(),
                ClientToneProcess.class.getName(), Integer.toString(frequency)).redirectErrorStream(true).start();
        var ready = CompletableFuture.supplyAsync(() -> {
            try { return new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)).readLine(); }
            catch (IOException e) { throw new CompletionException(e); }
        });
        try { assertEquals("READY", ready.get(6, TimeUnit.SECONDS)); }
        catch (Throwable failure) { process.destroyForcibly(); throw failure; }
        return process;
    }
    private static final class Meter {
        long frames;
        double a, b, c, d;
        synchronized void accept(byte[] pcm) {
            for (int i = 0; i+3 < pcm.length; i += 4) {
                double sample = (short) ((pcm[i]&255) | (pcm[i+1]<<8)) / 32768.0;
                double phase = 2*Math.PI*frames++/48000;
                a += sample*Math.sin(phase*440); b += sample*Math.cos(phase*440);
                c += sample*Math.sin(phase*1200); d += sample*Math.cos(phase*1200);
            }
        }
        synchronized double amplitude(int hz) { return frames == 0 ? 0 : 2*Math.hypot(hz==440?a:c, hz==440?b:d)/frames; }
    }
}
