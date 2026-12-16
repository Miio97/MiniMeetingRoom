package common.meeting;

public enum RoomType {
    MEETING(1, "Họp nhóm", "Trao đổi công việc, thảo luận và làm việc nhóm.", "Một ô nổi bên cạnh màn hình chính."),
    PERSONAL(2, "Cá nhân", "Phỏng vấn, trò chuyện cặp đôi, họp riêng.", "Tối đa 2 người, kể cả chủ phòng."),
    SOCIAL(3, "Giải trí", "Gặp mặt bạn bè, giao lưu và chơi mini game.", "Lưới hiển thị tối đa 12 ô."),
    CLASSROOM(4, "Giảng dạy", "Học trực tuyến, đào tạo và hướng dẫn.", "Ba ô thành viên bên phải."),
    WEBINAR(5, "Hội thảo", "Thuyết trình, hội nghị và sự kiện trực tuyến.", "Năm ô thành viên phía trên.");

    public final int id;
    public final String label, description, note;

    RoomType(int id, String label, String description, String note) {
        this.id = id;
        this.label = label;
        this.description = description;
        this.note = note;
    }

    /** Resolve older calendar labels to the room type stored in Phong_Hop. */
    public static RoomType fromCode(String code) {
        if (code == null) return MEETING;
        return switch (code) {
            case "EDUCATION" -> CLASSROOM;
            case "ENTERTAINMENT" -> SOCIAL;
            case "PRESENTATION" -> WEBINAR;
            case "TEAM", "DEVELOPMENT", "IDEA", "INTERVIEW", "SCHEDULE" -> MEETING;
            default -> valueOf(code);
        };
    }

    public static RoomType byId(int id) {
        for (var type : values()) if (type.id == id) return type;
        throw new IllegalArgumentException("Unknown room type");
    }

    @Override public String toString() { return label; }
}
