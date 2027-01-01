package com.fkl.hub.agent.launch;

/**
 * Checked failure raised while resolving or starting a game launch. {@code code()} identifies the
 * failure class so callers (control commands, UI) can react without parsing the message.
 */
public class LaunchException extends Exception {

    public static final String NO_RETROARCH = "NO_RETROARCH";
    public static final String CORE_MISSING = "CORE_MISSING";
    public static final String UNSUPPORTED_SYSTEM = "UNSUPPORTED_SYSTEM";
    public static final String BIOS_REQUIRED_MISSING = "BIOS_REQUIRED_MISSING";
    public static final String ALREADY_RUNNING = "ALREADY_RUNNING";
    public static final String LAUNCH_FAILED = "LAUNCH_FAILED";

    private final String code;

    public LaunchException(String code, String message) {
        super(message);
        this.code = code;
    }

    public LaunchException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    /** Failure code, one of the constants of this class. */
    public String code() {
        return code;
    }
}
