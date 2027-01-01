package com.gamelist.guardian.update;

import com.gamelist.guardian.GuardianApp;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.ProcessManager;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 更新检测服务单元测试：本地 HttpServer 模拟 GitHub Releases API 与资产下载 */
class UpdateServiceTest {

    private record Response(int status, byte[] body, String contentType) {
    }

    private HttpServer server;
    private String baseUrl;
    private final Map<String, Response> routes = new ConcurrentHashMap<>();
    private Path home;
    private Path fkDir;

    @BeforeEach
    void setUp(@TempDir Path dir) throws IOException {
        home = Files.createDirectories(dir.resolve("home"));
        fkDir = Files.createDirectories(dir.resolve("fk"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            Response r = routes.get(exchange.getRequestURI().getPath());
            if (r == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", r.contentType());
            exchange.sendResponseHeaders(r.status(), r.body().length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(r.body());
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void routeJson(String path, int status, String json) {
        routes.put(path, new Response(status, json.getBytes(StandardCharsets.UTF_8), "application/json"));
    }

    private GuardianConfig config() {
        GuardianConfig c = new GuardianConfig();
        c.setUpdateApiBase(baseUrl);
        c.setUpdateHubRepo("acme/hub");
        c.setUpdateFkRepo("acme/fk");
        c.setFkDir(fkDir.toString());
        return c;
    }

    private UpdateService service(GuardianConfig config) {
        // 不调用 manager.init()，避免接管/干扰外部 FK 实例
        return new UpdateService(config, new ProcessManager(config, home), home);
    }

    private String hubReleaseJson(String tag) {
        String ver = tag.startsWith("v") ? tag.substring(1) : tag;
        return """
                {
                  "tag_name": "%s",
                  "name": "fkl-hub %s",
                  "body": "修复若干问题",
                  "html_url": "https://github.com/acme/hub/releases/tag/%s",
                  "published_at": "2026-12-30T10:00:00Z",
                  "prerelease": false,
                  "assets": [
                    {"name": "fkl-hub-%s-windows-x64.zip", "browser_download_url": "BASE/dl/hub-win.zip", "size": 123456},
                    {"name": "fkl-hub-%s-linux-x86_64.tar.gz", "browser_download_url": "BASE/dl/hub-linux.tar.gz", "size": 123456}
                  ]
                }
                """.formatted(tag, ver, tag, ver, ver).replace("BASE", baseUrl);
    }

    private String fkReleaseJson(String tag) {
        return """
                {
                  "tag_name": "%s",
                  "name": "FK %s",
                  "body": "FK changelog",
                  "html_url": "https://github.com/acme/fk/releases/tag/%s",
                  "published_at": "2026-12-29T10:00:00Z",
                  "prerelease": false,
                  "assets": [
                    {"name": "%s-jar.zip", "browser_download_url": "BASE/dl/%s-jar.zip", "size": 36023265},
                    {"name": "%s-exe.zip", "browser_download_url": "BASE/dl/%s-exe.zip", "size": 94496054}
                  ]
                }
                """.formatted(tag, tag, tag, tag, tag, tag, tag).replace("BASE", baseUrl);
    }

    @Test
    void checkAllReportsUpdatesAndSelectsAssets() throws Exception {
        Files.writeString(fkDir.resolve("webGamelistOper-2.0.0.jar"), "not a real jar");
        routeJson("/repos/acme/hub/releases/latest", 200, hubReleaseJson("v0.2.0"));
        routeJson("/repos/acme/fk/releases/latest", 200, fkReleaseJson("2.0.3"));

        UpdateService.CheckResult result = service(config()).checkAll();

        assertEquals(UpdateService.Status.UPDATE_AVAILABLE, result.hub().status());
        assertEquals(GuardianApp.VERSION, result.hub().currentVersion());
        assertEquals("0.2.0", result.hub().latestVersion());
        assertNotNull(result.hub().asset());
        assertTrue(result.hub().asset().name().startsWith("fkl-hub-0.2.0-"));
        assertTrue(result.hub().hasUpdate());

        assertEquals(UpdateService.Status.UPDATE_AVAILABLE, result.fk().status());
        assertEquals("2.0.0", result.fk().currentVersion());
        assertEquals("2.0.3", result.fk().latestVersion());
        assertEquals("2.0.3-jar.zip", result.fk().asset().name());
        assertTrue(result.hasInstallableUpdate());
        assertTrue(result.summary().contains("发现新版本 0.2.0"));
        assertTrue(result.summary().contains("发现新版本 2.0.3"));
    }

    @Test
    void fkUpToDateWhenLocalNewerThanLatestRelease() throws Exception {
        Files.writeString(fkDir.resolve("webGamelistOper-2.1.jar"), "not a real jar");
        routeJson("/repos/acme/hub/releases/latest", 200, hubReleaseJson("v0.2.0"));
        routeJson("/repos/acme/fk/releases/latest", 200, fkReleaseJson("2.0.3"));

        UpdateService service = service(config());
        UpdateService.ComponentUpdate fk = service.checkFk();
        assertEquals(UpdateService.Status.UP_TO_DATE, fk.status());
        assertEquals("2.1", fk.currentVersion());
        assertEquals("已是最新", fk.summary());
    }

    @Test
    void missingReleaseReturnsNoRelease() throws Exception {
        Files.writeString(fkDir.resolve("webGamelistOper-2.0.0.jar"), "not a real jar");
        UpdateService.CheckResult result = service(config()).checkAll();
        assertEquals(UpdateService.Status.NO_RELEASE, result.hub().status());
        assertEquals("暂无发布版本", result.hub().summary());
        assertEquals(UpdateService.Status.NO_RELEASE, result.fk().status());
        assertEquals("暂无发布版本", result.fk().summary());
        assertFalse(result.hasInstallableUpdate());
    }

    @Test
    void rateLimited403ReportedAsError() {
        routeJson("/repos/acme/hub/releases/latest", 403, "{\"message\":\"API rate limit exceeded\"}");
        UpdateService.ComponentUpdate hub = service(config()).checkHub();
        assertEquals(UpdateService.Status.ERROR, hub.status());
        assertTrue(hub.message().contains("受限"), "应提示 GitHub API 访问受限: " + hub.message());
        assertTrue(hub.message().contains("API rate limit exceeded"));
    }

    @Test
    void missingFkJarTreatedAsInstallable() {
        routeJson("/repos/acme/fk/releases/latest", 200, fkReleaseJson("2.0.3"));
        UpdateService.ComponentUpdate fk = service(config()).checkFk();
        assertEquals(UpdateService.Status.UPDATE_AVAILABLE, fk.status(), "未安装时应视为可安装最新版");
        assertEquals("", fk.currentVersion());
        assertEquals("2.0.3", fk.latestVersion());
        assertEquals("2.0.3-jar.zip", fk.asset().name());
        assertTrue(fk.hasUpdate());
    }

    @Test
    void upToDateStillSelectsAssetForLocalRepair() throws Exception {
        Files.writeString(fkDir.resolve("webGamelistOper-2.1.jar"), "not a real jar");
        routeJson("/repos/acme/hub/releases/latest", 200, hubReleaseJson(GuardianApp.VERSION));
        routeJson("/repos/acme/fk/releases/latest", 200, fkReleaseJson("2.0.3"));

        UpdateService.CheckResult result = service(config()).checkAll();

        assertEquals(UpdateService.Status.UP_TO_DATE, result.hub().status());
        assertNotNull(result.hub().asset(), "UP_TO_DATE 时也应选出安装包供补齐本地组件使用");
        assertTrue(result.hub().asset().name().startsWith("fkl-hub-"), result.hub().asset().name());
        assertFalse(result.hub().hasUpdate());

        assertEquals(UpdateService.Status.UP_TO_DATE, result.fk().status());
        assertEquals("2.0.3-jar.zip", result.fk().asset().name(), "FK 已是最新时也应选出安装包");
        assertFalse(result.fk().hasUpdate());
        assertFalse(result.hasInstallableUpdate());
    }

    @Test
    void localFkStateDetectsMissingJarAndRules() throws Exception {
        UpdateService svc = service(config());
        UpdateService.LocalFkState state = svc.localFkState();
        assertEquals(fkDir.toAbsolutePath().normalize(), state.fkDir());
        assertFalse(state.hasJar());
        assertFalse(state.hasRules());
        assertTrue(state.needsRepair());
        assertTrue(state.description().contains("data/rules"), state.description());

        // 只有 JAR：仍缺本地规则
        Files.writeString(fkDir.resolve("webGamelistOper-2.0.0.jar"), "fake");
        state = svc.localFkState();
        assertTrue(state.hasJar());
        assertFalse(state.hasRules());
        assertTrue(state.needsRepair());
        assertTrue(state.description().contains("data/rules"), state.description());

        // 补上规则后完整
        Path rules = Files.createDirectories(fkDir.resolve("data/rules"));
        Files.writeString(rules.resolve("translation-config.json"), "{}");
        state = svc.localFkState();
        assertTrue(state.hasJar());
        assertTrue(state.hasRules());
        assertTrue(state.complete());
        assertFalse(state.needsRepair());
        assertEquals("本地组件完整", state.description());
    }

    @Test
    void selectHubAssetByPlatform() {
        List<ReleaseAsset> assets = List.of(
                new ReleaseAsset("fkl-hub-0.2.0-linux-aarch64.tar.gz", "u3", 1),
                new ReleaseAsset("fkl-hub-0.2.0-windows-x64.zip", "u1", 1),
                new ReleaseAsset("fkl-hub-0.2.0-linux-x86_64.tar.gz", "u2", 1));
        assertEquals("fkl-hub-0.2.0-windows-x64.zip",
                UpdateService.selectHubAsset(assets, "Windows 11", "amd64").name());
        assertEquals("fkl-hub-0.2.0-linux-x86_64.tar.gz",
                UpdateService.selectHubAsset(assets, "Linux", "amd64").name());
        assertEquals("fkl-hub-0.2.0-linux-x86_64.tar.gz",
                UpdateService.selectHubAsset(assets, "Linux", "x86_64").name());
        assertEquals("fkl-hub-0.2.0-linux-aarch64.tar.gz",
                UpdateService.selectHubAsset(assets, "Linux", "aarch64").name());
        assertEquals("fkl-hub-0.2.0-linux-aarch64.tar.gz",
                UpdateService.selectHubAsset(assets, "Linux", "arm64").name());
        assertNull(UpdateService.selectHubAsset(assets, "Mac OS X", "aarch64"));
        assertNull(UpdateService.selectHubAsset(List.of(), "Windows", "amd64"));

        // 仅有 Tomcat 式通用发行包时回退选用通用包
        List<ReleaseAsset> universalOnly = List.of(
                new ReleaseAsset("fkl-hub-0.2.0-universal.zip", "u1", 1),
                new ReleaseAsset("fkl-hub-0.2.0-universal.tar.gz", "u2", 1));
        assertEquals("fkl-hub-0.2.0-universal.zip",
                UpdateService.selectHubAsset(universalOnly, "Windows 11", "amd64").name());
        assertEquals("fkl-hub-0.2.0-universal.tar.gz",
                UpdateService.selectHubAsset(universalOnly, "Linux", "amd64").name());
        // 平台专属包优先于通用包
        List<ReleaseAsset> mixed = List.of(
                new ReleaseAsset("fkl-hub-0.2.0-universal.zip", "u1", 1),
                new ReleaseAsset("fkl-hub-0.2.0-windows-x64.zip", "u2", 1),
                new ReleaseAsset("fkl-hub-0.2.0-universal.tar.gz", "u3", 1),
                new ReleaseAsset("fkl-hub-0.2.0-linux-x64.tar.gz", "u4", 1));
        assertEquals("fkl-hub-0.2.0-windows-x64.zip",
                UpdateService.selectHubAsset(mixed, "Windows 11", "amd64").name());
        assertEquals("fkl-hub-0.2.0-linux-x64.tar.gz",
                UpdateService.selectHubAsset(mixed, "Linux", "amd64").name());
    }

    @Test
    void selectFkAssetPrefersMatchingJarZipThenFallback() {
        List<ReleaseAsset> full = List.of(
                new ReleaseAsset("webGamelistOper-1.0.6-beta.jar", "u0", 1),
                new ReleaseAsset("2.0.2-jar.zip", "u1", 1),
                new ReleaseAsset("2.0.3-jar.zip", "u2", 1));
        assertEquals("2.0.3-jar.zip", UpdateService.selectFkAsset(full, "2.0.3").name());

        List<ReleaseAsset> noExact = List.of(
                new ReleaseAsset("webGamelistOper-1.0.6-beta.jar", "u0", 1),
                new ReleaseAsset("2.0.2-jar.zip", "u1", 1));
        assertEquals("2.0.2-jar.zip", UpdateService.selectFkAsset(noExact, "9.9.9").name());

        List<ReleaseAsset> jarOnly = List.of(
                new ReleaseAsset("webGamelistOper-1.0.6-beta.jar", "u0", 1),
                new ReleaseAsset("notes.txt", "u1", 1));
        assertEquals("webGamelistOper-1.0.6-beta.jar", UpdateService.selectFkAsset(jarOnly, "1.0.6-beta").name());

        assertNull(UpdateService.selectFkAsset(List.of(new ReleaseAsset("notes.txt", "u", 1)), "1.0.0"));
    }

    @Test
    void downloadWritesFileAndReportsProgress(@TempDir Path dir) throws Exception {
        byte[] payload = new byte[300 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 31);
        }
        routes.put("/dl/fk-jar.zip", new Response(200, payload, "application/octet-stream"));
        ReleaseAsset asset = new ReleaseAsset("2.0.3-jar.zip", baseUrl + "/dl/fk-jar.zip", payload.length);
        Path target = dir.resolve("downloads").resolve(asset.name());
        List<long[]> progress = new ArrayList<>();

        service(config()).downloadAsset(asset, target, (done, total) -> progress.add(new long[]{done, total}));

        assertTrue(Files.isRegularFile(target));
        assertEquals(payload.length, Files.size(target));
        assertFalse(Files.exists(target.resolveSibling(target.getFileName() + ".part")), "不应残留 .part 临时文件");
        assertFalse(progress.isEmpty(), "应至少回调一次下载进度");
        long[] last = progress.get(progress.size() - 1);
        assertEquals(payload.length, last[0]);
        assertEquals(payload.length, last[1]);
    }

    @Test
    void readFkVersionFromManifestAndFilenameFallback(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("webGamelistOper-3.4.5.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Implementation-Version", "3.4.5");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            jos.putNextEntry(new ZipEntry("com/example/App.class"));
            jos.write(new byte[]{1, 2, 3});
            jos.closeEntry();
        }
        assertEquals("3.4.5", UpdateService.readFkVersion(jar));

        Path fake = dir.resolve("webGamelistOper-9.9.jar");
        Files.writeString(fake, "not a zip");
        assertEquals("9.9", UpdateService.readFkVersion(fake));

        assertEquals("", UpdateService.readFkVersion(null));
        assertEquals("", UpdateService.readFkVersion(dir.resolve("missing.jar")));
    }
}
