package com.gamelist.guardian.core;

import com.gamelist.guardian.i18n.I18n;

import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 日志尾部读取：从文件末尾最多读取 512KB，返回最后 maxLines 行（读大日志也不卡）。
 */
public final class LogTailer {

    private static final long MAX_TAIL_BYTES = 512L * 1024;

    private LogTailer() {
    }

    public static List<String> tail(Path file, int maxLines) {
        if (file == null || maxLines <= 0 || !Files.isRegularFile(file)) {
            return List.of();
        }
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long length = raf.length();
            if (length == 0) {
                return List.of();
            }
            long start = Math.max(0, length - MAX_TAIL_BYTES);
            byte[] buffer = new byte[(int) (length - start)];
            raf.seek(start);
            raf.readFully(buffer);
            String text = new String(buffer, StandardCharsets.UTF_8);
            if (start > 0) {
                int firstNewline = text.indexOf('\n');
                if (firstNewline >= 0) {
                    text = text.substring(firstNewline + 1);
                }
            }
            String[] parts = text.split("\r?\n", -1);
            int from = Math.max(0, parts.length - maxLines);
            List<String> lines = new ArrayList<>(parts.length - from);
            for (int i = from; i < parts.length; i++) {
                lines.add(parts[i]);
            }
            while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
                lines.remove(lines.size() - 1);
            }
            return lines;
        } catch (Exception e) {
            return List.of(I18n.t("main.log.readError", e.getMessage()));
        }
    }
}
