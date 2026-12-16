package server.launcher;

public final class BackendMain {
    private BackendMain() {}

    public static void main(String[] args) throws Exception {
        var config = java.nio.file.Path.of("config/backend/server.properties");
        if (java.nio.file.Files.isRegularFile(config)
                && System.getProperty("mmr.server.config") == null)
            System.setProperty("mmr.server.config", config.toString());
        System.setProperty("mmr.media.mode", "external");
        server.Main.main(args);
    }
}
