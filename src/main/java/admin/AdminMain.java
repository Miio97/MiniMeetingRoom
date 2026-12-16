package admin;

public final class AdminMain {
    private AdminMain() {}

    public static void main(String[] args) {
        System.setProperty("mmr.desktop", "admin");
        client.Main.main(args);
    }
}
