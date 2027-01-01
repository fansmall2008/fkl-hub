package com.fkl.hub.agent.retro;

import java.nio.file.Path;

/**
 * Resolved RetroArch installation used by the hub to launch games.
 */
public record RetroArchInstall(
        Path executable,
        Path appDir,
        Path configDir,
        Path configFile,
        Path coresDir,
        Path infoDir,
        Path systemDir,
        String source) {
}
