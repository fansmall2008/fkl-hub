package com.gamelist.guardian;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 极简日志：写入 guardian.log（超过 5MB 自动轮转一份 .1 备份），同时输出到 stderr 并通知已注册的监听器。
 */
public final class Log {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long MAX_LOG_BYTES = 5L * 1024 * 1024;

    private static volatile Path file;
    private static final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();

    private Log() {
    }

    public static void init(Path logFile) {
        file = logFile;
    }

    public static void addListener(Consumer<String> listener) {
        listeners.add(listener);
    }

    public static void removeListener(Consumer<String> listener) {
        listeners.remove(listener);
    }

    public static void info(String message) {
        write("INFO", message, null);
    }

    public static void warn(String message) {
        write("WARN", message, null);
    }

    public static void error(String message) {
        write("ERROR", message, null);
    }

    public static void error(String message, Throwable t) {
        write("ERROR", message, t);
    }

    private static synchronized void write(String level, String message, Throwable t) {
        String line = LocalDateTime.now().format(TS) + " [" + level + "] " + message;
        if (t != null) {
            line = line + " -> " + t.getClass().getSimpleName()
                    + (t.getMessage() != null ? ": " + t.getMessage() : "");
        }
        System.err.println(line);
        Path f = file;
        if (f != null) {
            try {
                Files.createDirectories(f.getParent());
                rotateIfNeeded(f);
                Files.writeString(f, line + System.lineSeparator(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ignored) {
                // 日志失败不影响主流程
            }
        }
        for (Consumer<String> listener : listeners) {
            try {
                listener.accept(line);
            } catch (Exception ignored) {
                // 监听器异常不影响日志写入
            }
        }
    }

    private static void rotateIfNeeded(Path f) throws IOException {
        if (Files.exists(f) && Files.size(f) > MAX_LOG_BYTES) {
            Path backup = f.resolveSibling(f.getFileName().toString() + ".1");
            Files.move(f, backup, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
