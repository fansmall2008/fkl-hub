package com.fkl.hub.agent.launch;

/**
 * Test helper process: sleeps for the number of milliseconds given as the first argument and
 * ignores the remaining arguments (used to exercise real process tracking).
 */
public final class SleepMain {

    private SleepMain() {
    }

    public static void main(String[] args) throws InterruptedException {
        long millis = 500L;
        if (args.length > 0) {
            try {
                millis = Long.parseLong(args[0]);
            } catch (NumberFormatException ignored) {
                // keep default
            }
        }
        Thread.sleep(millis);
    }
}
