package server.api;

/** HTTP status and public error code. Internal exception details stay on the server. */
public final class ApiError extends RuntimeException {
    final int status;
    final String code;

    public ApiError(int status, String code) {
        super(code);
        this.status = status;
        this.code = code;
    }
}
