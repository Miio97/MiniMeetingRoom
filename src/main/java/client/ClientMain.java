package client;

public final class ClientMain {
    private ClientMain() {}

    public static void main(String[] args) {
        System.setProperty("mmr.desktop", "client");
        client.Main.main(args);
    }
}
