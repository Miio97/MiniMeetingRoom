package common.admin;

import java.util.List;

/** Values understood by the desktop and web effects studio. */
public final class EffectOptions {
    private EffectOptions() {}

    public static final int MAX_IMAGE = 4 * 1024 * 1024;
    public static final int PAGE_SIZE = 8;
    public static final List<String> KINDS = List.of("STICKER", "FILTER", "BACKGROUND");
    public static final List<String> ANCHORS = List.of("eyes", "top", "face");
    public static final List<String> ACCESSORIES = List.of("", "cat", "pup", "mask");
    public static final List<String> TRIGGERS =
            List.of(
                    "",
                    "Closed_Fist",
                    "Open_Palm",
                    "Pointing_Up",
                    "Thumb_Down",
                    "Thumb_Up",
                    "Victory",
                    "ILoveYou",
                    "Face_WinkLeft",
                    "Face_WinkRight",
                    "Face_Smile",
                    "Face_Smirk",
                    "Face_Open",
                    "Face_Pucker",
                    "Face_Frown",
                    "Face_Raise",
                    "Face_Closed",
                    "Face_TiltLeft",
                    "Face_TiltRight",
                    "Face_Nod",
                    "Face_Shake");

    public record Control(String key, String title, int min, int max, int initial) {}

    public static final List<Control> FILTER =
            List.of(
                    new Control("amount", "Cường độ", 0, 100, 100),
                    new Control("brightness", "Độ sáng", -100, 100, 0),
                    new Control("contrast", "Tương phản", -100, 100, 0),
                    new Control("saturation", "Độ bão hòa", -100, 100, 0),
                    new Control("warmth", "Độ ấm", -100, 100, 0),
                    new Control("smooth", "Mịn da", 0, 100, 0),
                    new Control("glow", "Sáng da", 0, 100, 0),
                    new Control("eyes", "Mắt to", 0, 100, 0),
                    new Control("cheeks", "Má tròn", 0, 100, 0),
                    new Control("mouth", "Miệng rộng", 0, 100, 0),
                    new Control("head", "Đầu to", 0, 100, 0),
                    new Control("stretch", "Mặt dài", 0, 100, 0),
                    new Control("twist", "Xoáy mặt", 0, 100, 0));

    public static final List<Control> BACKGROUND =
            List.of(
                    new Control("size", "Cỡ chữ", 20, 140, 58),
                    new Control("tx", "Vị trí ngang của chữ", 0, 1280, 640),
                    new Control("ty", "Vị trí dọc của chữ", 0, 720, 105),
                    new Control("x", "Tâm ảnh ngang", 0, 1280, 640),
                    new Control("y", "Tâm ảnh dọc", 0, 720, 360));
}
