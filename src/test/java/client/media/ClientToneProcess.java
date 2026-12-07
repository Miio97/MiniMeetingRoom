package client.media;

import javax.sound.sampled.*;

/** Synthetic audio only; used to verify process loopback without opening a microphone. */
public final class ClientToneProcess {
    public static void main(String[] args) throws Exception {
        double frequency = Double.parseDouble(args[0]);
        var format = new AudioFormat(48000, 16, 2, true, false);
        try (var line = AudioSystem.getSourceDataLine(format)) {
            line.open(format); line.start();
            System.out.println("READY"); System.out.flush();
            if (System.in.read() < 0) return;
            byte[] block = new byte[1920];
            for (int n = 0; n < 400; n++) {
                for (int i = 0; i < 480; i++) {
                    short sample = (short) (Math.sin(2*Math.PI*frequency*(n*480L+i)/48000)*4000);
                    for (int c = 0; c < 2; c++) { block[i*4+c*2] = (byte) sample; block[i*4+c*2+1] = (byte) (sample>>8); }
                }
                line.write(block, 0, block.length);
            }
            line.drain();
        }
    }
}
