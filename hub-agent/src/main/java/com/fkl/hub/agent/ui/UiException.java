package com.fkl.hub.agent.ui;

/**
 * Error carrying an HTTP status code and a stable machine readable code, thrown by the
 * big-screen API layer and translated into a JSON error envelope.
 */
public final class UiException extends RuntimeException {

    private final int status;
    private final String code;

    public UiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code == null || code.isBlank() ? "ERROR" : code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static UiException badRequest(String code, String message) {
        return new UiException(400, code, message);
    }

    public static UiException notFound(String code, String message) {
        return new UiException(404, code, message);
    }

    public static UiException conflict(String code, String message) {
        return new UiException(409, code, message);
    }
}
