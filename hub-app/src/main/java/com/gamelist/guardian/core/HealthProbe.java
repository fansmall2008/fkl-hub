package com.gamelist.guardian.core;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * FK 探活：请求公开接口 GET /api/auth/status，返回 200 且包含 authenticated 字段即视为 FK 已就绪。
 */
public final class HealthProbe {

    private HealthProbe() {
    }

    public static boolean isFkAlive(int port) {
        if (port <= 0) {
            return false;
        }
        HttpURLConnection conn = null;
        try {
            URI uri = URI.create("http://127.0.0.1:" + port + "/api/auth/status");
            conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setConnectTimeout(800);
            conn.setReadTimeout(1500);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            if (code != 200) {
                return false;
            }
            try (InputStream in = conn.getInputStream()) {
                String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                return body.contains("\"authenticated\"");
            }
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
