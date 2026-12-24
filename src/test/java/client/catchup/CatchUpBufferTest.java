package client.catchup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class CatchUpBufferTest {
    @Test void boundedAcrossHoursAndRevoked() {
        var a = new CatchUpBuffer();
        var b = new CatchUpBuffer();
        for (int i=0;i<7200;i++) {
            a.add(new CatchUpBuffer.Page(i*1000L, new byte[4077], false));
            a.mark(i*1000L, "name");
        }
        assertEquals(600L*4077, a.bytes());
        assertEquals(6600000, a.first());
        assertEquals(7200000, a.end());
        assertEquals(256,a.marks().size());
        assertEquals(0,b.bytes());
        a.expire(7800001);
        assertEquals(-1,a.first());
        assertTrue(a.marks().isEmpty());
        a.clear();
        a.add(new CatchUpBuffer.Page(8000000,new byte[300],false));
        assertEquals(0,a.bytes());
    }

    @Test void isolatedMixersAndBoundedRealtimeQueues() {
        var a = new CatchUpBuffer.Mixer();
        var b = new CatchUpBuffer.Mixer();
        var frame = new byte[3840];
        frame[1]=frame[3]=32;
        for (int i=0;i<200;i++) a.offer("speaker",frame,16,48000,2,960,1);
        a.offer("screen",frame,16,48000,2,960,.5);
        byte[] out=new byte[1920];
        assertTrue(b.read(out));
        assertEquals(0,out[1]);
        assertFalse(a.read(out));
        assertEquals(48,out[1]);
        for (int i=0;i<10;i++) a.read(out);
        assertEquals(0,out[1]);
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void ffmpegRoundTripWithoutSpeakerOrFiles() throws Exception {
        try { client.recording.DesktopRecorder.ffmpeg(); }
        catch (IllegalStateException missing) { org.junit.jupiter.api.Assumptions.abort("FFmpeg missing"); }
        var failed = new AtomicReference<String>();
        try (var replay = new OpusReplay(failed::set)) {
            replay.capturing(true);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while (replay.buffer.bytes()<12000 && failed.get()==null && System.nanoTime()<deadline) Thread.sleep(40);
            assertNull(failed.get());
            assertTrue(replay.buffer.bytes()>=12000);
            var init = replay.headerForPlayback();
            replay.capturing(false);
            for (double speed : new double[]{1,1.25,1.5,2,2.5,3}) {
                var decoder=OpusReplay.decoder(speed);
                try {
                    var output=java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                        try {return decoder.getInputStream().readAllBytes().length;}
                        catch(java.io.IOException e) {throw new RuntimeException(e);}
                    });
                    try(var stream = decoder.getOutputStream()) {
                        stream.write(init);
                        for (int i=0;i<3;i++) {
                            var p = replay.buffer.next(replay.buffer.first()+(2-i)*1000L);
                            stream.write(OpusReplay.numbered(p.ogg(),init,i));
                        }
                    }
                    assertTrue(decoder.waitFor(6,TimeUnit.SECONDS));
                    assertEquals(0,decoder.exitValue());
                    assertEquals(288000.0/speed, output.get(), 9600);
                } finally { decoder.destroyForcibly(); }
            }
        }
    }
}
