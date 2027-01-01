package com.fkl.hub.agent;

/**
 * Identity constants of the fkl-hub agent core.
 */
public final class HubInfo {

    /** Product name used in CLI output, logs and default FK device registration fields. */
    public static final String NAME = "fkl-hub";

    /** Agent version reported to FK through register / heartbeat. */
    public static final String VERSION = "0.1.0";

    private HubInfo() {
    }
}
