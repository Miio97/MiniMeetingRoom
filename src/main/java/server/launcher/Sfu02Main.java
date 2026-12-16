package server.launcher;

public final class Sfu02Main {
    private Sfu02Main() {}

    public static void main(String[] args) throws Exception {
        server.media.VideoServiceProcess.runNode("sfu-02");
    }
}
