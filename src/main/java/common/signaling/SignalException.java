package common.signaling;

import java.io.IOException;

public final class SignalException extends IOException {
    private final String code;

    public SignalException(String code) {
        super(code != null && code.matches("[A-Z_][A-Z0-9_]{1,47}") ? code : "SIGNALING_ERROR");
        this.code = getMessage();
    }

    public String code() {
        return code;
    }
}
