package server.launcher;

public final class Sfu01Main {
    private Sfu01Main() {}

    public static void main(String[] args) throws Exception {
        server.media.VideoServiceProcess.runNode("sfu-01");
    }
}
