package com.fkl.hub.agent.launch;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Starts an emulator process. The default implementation merges stdout/stderr into a log file;
 * tests inject their own launcher to capture the command line.
 */
@FunctionalInterface
public interface ProcessLauncher {

    ProcessHandle start(List<String> command, Path workDir, Path logFile) throws IOException;

    /** Default launcher used by {@link LaunchManager} in production. */
    static ProcessLauncher system() {
        return (command, workDir, logFile) -> {
            ProcessBuilder builder = new ProcessBuilder(command);
            if (workDir != null) {
                builder.directory(workDir.toFile());
            }
            if (logFile != null) {
                if (logFile.getParent() != null) {
                    Files.createDirectories(logFile.getParent());
                }
                builder.redirectErrorStream(true);
                builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
            }
            return builder.start().toHandle();
        };
    }
}
