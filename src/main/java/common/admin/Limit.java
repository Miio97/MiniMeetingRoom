package common.admin;

/** Defaults and guardrails shared by the server and the desktop editor. */
public enum Limit {
    ROOMS("Số phòng mở đồng thời (0 = theo tài nguyên)", 0, 128, 0),
    SESSIONS("Phiên mỗi tài khoản (0 = không giới hạn)", 0, 100, 0),
    KBPS("Camera · kb/s", 200, 2500, 2500),
    FPS("Camera · khung hình/giây", 5, 30, 30),
    HEIGHT("Camera · chiều cao tối đa (px)", 180, 720, 720),
    FILE_MB("Dung lượng mỗi tệp (MiB)", 1, 1024, 1024),
    FILE_BACKUP("Lưu tạm tệp trên máy chủ (0 tắt, 1 bật)", 0, 1, 0),
    FILES("Tệp chia sẻ mỗi phòng", 1, 64, 64),
    HOURS("Giữ tệp tải dở (giờ)", 1, 168, 24),
    BOOKINGS("Lịch hẹn sắp tới mỗi tài khoản", 1, 200, 200),
    WINDOW("Thời hạn mở lịch (phút)", 1, 60, 10),
    CHAT("Ký tự mỗi tin nhắn", 1, 2000, 2000),
    RATE("Tin nhắn mỗi giây", 1, 5, 5),
    GRACE("Thời gian kết nối lại (giây)", 10, 120, 120),
    DAYS("Đưa phòng đã đóng vào thùng rác sau (ngày)", 1, 3650, 30);

    public final String title;
    public final int min, max, initial;

    Limit(String title, int min, int max, int initial) {
        this.title = title;
        this.min = min;
        this.max = max;
        this.initial = initial;
    }
}
