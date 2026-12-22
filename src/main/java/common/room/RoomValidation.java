package common.room;

import java.util.Locale;

public final class RoomValidation {

    private RoomValidation() {}

    public static String nameError(String name) {
        return name == null || name.isBlank() || name.strip().length() > 100
                ? "Tên phòng phải có 1–100 ký tự."
                : null;
    }

    public static String pinError(String pin) {
        return pin == null || !pin.matches("[0-9]{4,6}") ? "PIN phòng phải gồm 4–6 chữ số." : null;
    }

    public static String invitationCode(String input) {
        String value = input.strip().toUpperCase(Locale.ROOT);
        if (!value.startsWith("HTTPS://") && !value.startsWith("HTTP://")) return value;
        try {
            var uri = java.net.URI.create(value);
            if (uri.getHost() == null || uri.getQuery() == null) return "";
            for (String pair : uri.getQuery().split("&"))
                if (pair.startsWith("ROOM=")) return pair.substring(5);
        } catch (IllegalArgumentException ignored) { }
        return "";
    }

    public static String codeError(String code) {
        if (code == null || code.isBlank()) return "Vui lòng nhập mã phòng.";
        return code.strip().toUpperCase(Locale.ROOT).matches("MMR-[A-Z0-9]{4,16}")
                ? null
                : "Nhập mã phòng dạng MMR-XXXXXXXX.";
    }

    /** Internal room references may still use a database key for authenticated room operations. */
    public static String identifierError(String identifier) {
        if (identifier == null || identifier.isBlank())
            return "Thiếu thông tin phòng. Vui lòng chọn phòng lại.";
        String value = identifier.strip();
        if (value.matches("[0-9]{1,19}")) {
            try {
                if (Long.parseLong(value) > 0) return null;
            } catch (NumberFormatException ignored) {
            }
        } else if (value.toUpperCase(Locale.ROOT).matches("MMR-[A-Z0-9]{4,16}")) return null;
        return "Thông tin phòng không hợp lệ. Vui lòng chọn phòng lại.";
    }
}
