package com.gamelist.guardian.update;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * GitHub Releases 客户端（REST API + 资产下载），仅依赖 JDK HttpClient 与 Jackson。
 */
public class GitHubReleaseClient {

    public static final String DEFAULT_API_BASE = "https://api.github.com";
    private static final String USER_AGENT = "fkl-hub-updater";
    private static final int PROGRESS_STEP_BYTES = 256 * 1024;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @FunctionalInterface
    public interface DownloadProgress {
        void update(long downloaded, long total);
    }

    private final String apiBase;
    private final HttpClient http;
    /** 可选 GitHub Token：非空时 API 请求携带 Authorization: Bearer（匿名 60 次/小时 → 5000 次/小时）。 */
    private volatile String token;

    public GitHubReleaseClient(String apiBase) {
        this(apiBase, null);
    }

    public GitHubReleaseClient(String apiBase, String token) {
        String base = apiBase == null || apiBase.isBlank() ? DEFAULT_API_BASE : apiBase.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        this.apiBase = base;
        this.token = normalizeToken(token);
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public String apiBase() {
        return apiBase;
    }

    /** 设置（或清除）GitHub Token；空值恢复匿名访问。 */
    public void setToken(String token) {
        this.token = normalizeToken(token);
    }

    public boolean hasToken() {
        return token != null;
    }

    private static String normalizeToken(String token) {
        if (token == null) {
            return null;
        }
        String v = token.trim();
        if (v.regionMatches(true, 0, "bearer ", 0, 7)) {
            v = v.substring(7).trim();
        }
        return v.isEmpty() ? null : v;
    }

    /**
     * 获取仓库最新正式 Release（/releases/latest）；仓库没有任何 Release 时返回 null。
     */
    public ReleaseInfo latestRelease(String repo) throws UpdateException {
        if (repo == null || repo.isBlank()) {
            return null;
        }
        String url = apiBase + "/repos/" + repo.trim() + "/releases/latest";
        HttpRequest request = newRequest(url, true).GET().timeout(Duration.ofSeconds(25)).build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UpdateException("无法连接更新服务器：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpdateException("检查更新被中断");
        }
        int code = response.statusCode();
        if (code == 404) {
            return null;
        }
        String message = extractMessage(response.body());
        if (code == 403) {
            throw new UpdateException("GitHub API 访问受限（HTTP 403）"
                    + (message.isEmpty() ? "，可能触发了速率限制" : "：" + message));
        }
        if (code < 200 || code >= 300) {
            throw new UpdateException("GitHub API 返回 HTTP " + code
                    + (message.isEmpty() ? "" : "：" + message));
        }
        try {
            JsonNode root = MAPPER.readTree(response.body());
            return parseRelease(repo.trim(), root);
        } catch (IOException e) {
            throw new UpdateException("解析 GitHub Release 响应失败：" + e.getMessage());
        }
    }

    private ReleaseInfo parseRelease(String repo, JsonNode root) {
        String tag = root.path("tag_name").asText("");
        String name = root.path("name").asText("");
        String body = root.path("body").asText("");
        String htmlUrl = root.path("html_url").asText("");
        String publishedAt = root.path("published_at").asText("");
        boolean prerelease = root.path("prerelease").asBoolean(false);
        List<ReleaseAsset> assets = new ArrayList<>();
        JsonNode assetNodes = root.path("assets");
        if (assetNodes.isArray()) {
            for (JsonNode a : assetNodes) {
                String assetName = a.path("name").asText("");
                String downloadUrl = a.path("browser_download_url").asText("");
                long size = a.path("size").asLong(0L);
                if (!assetName.isEmpty() && !downloadUrl.isEmpty()) {
                    assets.add(new ReleaseAsset(assetName, downloadUrl, size));
                }
            }
        }
        return new ReleaseInfo(repo, tag, name, body, htmlUrl, publishedAt, prerelease, assets);
    }

    /**
     * 下载资产到 target（先写 .part 临时文件，完成后原子重命名；失败清理临时文件）。
     */
    public void download(String url, Path target, DownloadProgress progress) throws UpdateException {
        if (url == null || url.isBlank()) {
            throw new UpdateException("下载地址为空");
        }
        Path part = target.resolveSibling(target.getFileName().toString() + ".part");
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            // 下载地址是浏览器/签名 URL，不带 Authorization，避免跨主机重定向时被对象存储拒绝
            HttpRequest request = newRequest(url, false).GET().timeout(Duration.ofMinutes(30)).build();
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            int code = response.statusCode();
            if (code < 200 || code >= 300) {
                String body = readLimited(response.body());
                throw new UpdateException("下载失败（HTTP " + code + "）"
                        + (body.isEmpty() ? "" : "：" + extractMessage(body)));
            }
            long total = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            long downloaded = 0L;
            long lastReport = 0L;
            byte[] buffer = new byte[64 * 1024];
            try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(part)) {
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    downloaded += n;
                    if (progress != null && downloaded - lastReport >= PROGRESS_STEP_BYTES) {
                        lastReport = downloaded;
                        progress.update(downloaded, total);
                    }
                }
            }
            if (progress != null) {
                progress.update(downloaded, total);
            }
            try {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (UpdateException e) {
            deleteQuietly(part);
            throw e;
        } catch (IOException e) {
            deleteQuietly(part);
            throw new UpdateException("下载失败：" + e.getMessage());
        } catch (InterruptedException e) {
            deleteQuietly(part);
            Thread.currentThread().interrupt();
            throw new UpdateException("下载被中断");
        }
    }

    private HttpRequest.Builder newRequest(String url, boolean api) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28");
        String t = token;
        if (api && t != null) {
            builder.header("Authorization", "Bearer " + t);
        }
        return builder;
    }

    private static String extractMessage(String jsonOrText) {
        if (jsonOrText == null || jsonOrText.isBlank()) {
            return "";
        }
        try {
            JsonNode node = MAPPER.readTree(jsonOrText);
            String message = node.path("message").asText("");
            if (!message.isBlank()) {
                return message;
            }
        } catch (Exception ignored) {
            // 非 JSON 响应，按原始文本截断
        }
        String text = jsonOrText.trim();
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }

    private static String readLimited(InputStream in) {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            byte[] buf = stream.readNBytes(4096);
            return new String(buf, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }
}
