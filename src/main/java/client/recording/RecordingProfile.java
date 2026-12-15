package client.recording;

public enum RecordingProfile {
    ECO("Tiết kiệm · 480p/15", 854, 480, 15, 700_000),
    BALANCED("Cân bằng · 720p/20", 1280, 720, 20, 1_500_000),
    TEXT("Rõ chữ · 1080p/15", 1920, 1080, 15, 2_500_000);
    public final String label;
    public final int width, height, fps, bitrate;
    RecordingProfile(String label, int width, int height, int fps, int bitrate) {
        this.label = label; this.width = width; this.height = height; this.fps = fps; this.bitrate = bitrate;
    }
    @Override public String toString() { return label; }
}
