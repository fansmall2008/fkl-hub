package com.fkl.hub.agent.retro;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Metadata of one libretro core, parsed from its {@code *.info} file in the RetroArch cores
 * directory. {@code binaryFile} is {@code null} when the matching core library is not present.
 */
public record CoreInfo(
        String coreId,
        String displayName,
        String coreName,
        String libraryName,
        String systemName,
        String systemId,
        List<String> supportedExtensions,
        boolean needFullpath,
        boolean blockExtract,
        Path infoFile,
        Path binaryFile,
        List<String> systemKeys) {

    /** Core library exists on disk and can be passed to RetroArch {@code -L}. */
    public boolean installed() {
        return binaryFile != null && Files.isRegularFile(binaryFile);
    }
}
