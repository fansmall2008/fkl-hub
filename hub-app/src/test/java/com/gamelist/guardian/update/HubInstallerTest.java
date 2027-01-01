package com.gamelist.guardian.update;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** fkl-hub 自身更新安装器单元测试：解压校验 / Zip Slip 防护 / 替换脚本生成 / 重启标记 */
class HubInstallerTest {

    @Test
    void prepareAcceptsWindowsPackageLayout(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path zip = dir.resolve("fkl-hub-0.2.0-windows-x64.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("fkl-hub/", new byte[0]);
        entries.put("fkl-hub/fkl-hub.exe", bytes("exe"));
        entries.put("fkl-hub/fkl-hub.cfg", bytes("cfg"));
        entries.put("fkl-hub/app/hub-app-0.2.0.jar", bytes("jar"));
        entries.put("fkl-hub/runtime/bin/java.exe", bytes("java"));
        entries.put("fkl-hub/fk/webGamelistOper-2.1.jar", bytes("old"));
        writeZip(zip, entries);

        HubInstaller.Prepared prepared = HubInstaller.prepare(zip, home, msg -> { });

        assertEquals("fkl-hub", prepared.packageRoot().getFileName().toString());
        assertEquals(home.resolve("update").toAbsolutePath().normalize(), prepared.updateDir());
        assertTrue(Files.isRegularFile(prepared.packageRoot().resolve("fkl-hub.exe")));
        assertTrue(Files.isRegularFile(prepared.packageRoot().resolve("app").resolve("hub-app-0.2.0.jar")));
        assertTrue(Files.isRegularFile(prepared.packageRoot().resolve("fk").resolve("webGamelistOper-2.1.jar")));
    }

    @Test
    void prepareAcceptsLinuxPackageLayout(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path zip = dir.resolve("fkl-hub-0.2.0-linux-x86_64.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("fkl-hub/bin/fkl-hub", bytes("bin"));
        entries.put("fkl-hub/lib/app/hub-app-0.2.0.jar", bytes("jar"));
        writeZip(zip, entries);

        HubInstaller.Prepared prepared = HubInstaller.prepare(zip, home, null);
        assertEquals("fkl-hub", prepared.packageRoot().getFileName().toString());
        assertTrue(Files.isRegularFile(prepared.packageRoot().resolve("bin").resolve("fkl-hub")));
    }

    @Test
    void prepareAcceptsUniversalPackageLayout(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path zip = dir.resolve("fkl-hub-0.2.0-universal.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("fkl-hub/bin/fkl-hub.bat", bytes("bat"));
        entries.put("fkl-hub/bin/fkl-hub.sh", bytes("sh"));
        entries.put("fkl-hub/app/hub-app-0.2.0.jar", bytes("jar"));
        entries.put("fkl-hub/fk/webGamelistOper-2.2.0.jar", bytes("fk"));
        writeZip(zip, entries);

        HubInstaller.Prepared prepared = HubInstaller.prepare(zip, home, msg -> { });

        assertEquals("fkl-hub", prepared.packageRoot().getFileName().toString());
        assertTrue(HubInstaller.isUniversalLayout(prepared.packageRoot()));
        assertTrue(Files.isRegularFile(prepared.packageRoot().resolve("bin").resolve("fkl-hub.sh")));
        assertFalse(Files.exists(prepared.packageRoot().resolve("runtime")), "通用包不要求 runtime 目录");
    }

    @Test
    void extractZipRejectsZipSlip(@TempDir Path dir) throws Exception {
        Path zip = dir.resolve("evil.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("fkl-hub/fkl-hub.exe", bytes("exe"));
        entries.put("../evil.txt", bytes("evil"));
        writeZip(zip, entries);
        Path dest = Files.createDirectories(dir.resolve("dest"));

        IOException ex = assertThrows(IOException.class, () -> HubInstaller.extractZip(zip, dest));
        assertTrue(ex.getMessage().contains("非法路径"));
        assertFalse(Files.exists(dir.resolve("evil.txt")), "不得在目标目录之外写出文件");
    }

    @Test
    void validatePackageRejectsMissingHubAppJar(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectories(dir.resolve("pkg"));
        Files.writeString(root.resolve("fkl-hub.exe"), "x");
        Files.createDirectories(root.resolve("app"));
        Files.createDirectories(root.resolve("runtime"));

        IOException ex = assertThrows(IOException.class, () -> HubInstaller.validatePackage(root));
        assertTrue(ex.getMessage().contains("hub-app-"));

        Path universal = Files.createDirectories(dir.resolve("universal"));
        Files.createDirectories(universal.resolve("bin"));
        Files.createDirectories(universal.resolve("app"));
        Files.writeString(universal.resolve("bin/fkl-hub.sh"), "#!/bin/sh");
        IOException ex2 = assertThrows(IOException.class, () -> HubInstaller.validatePackage(universal));
        assertTrue(ex2.getMessage().contains("hub-app-"));
    }

    @Test
    void windowsScriptContainsReplaceStepsAndQuoting() {
        Path src = Path.of("C:\\Users\\O'Brien\\update\\staging-1");
        Path dst = Path.of("C:\\Program Files\\fkl-hub");
        Path updateDir = Path.of("C:\\Users\\O'Brien\\update");
        HubInstaller.Prepared prepared = new HubInstaller.Prepared(src, dst, updateDir);
        List<String> args = List.of("--minimized", "--home=C:\\Users\\a b\\home");

        String script = HubInstaller.buildWindowsScript(prepared, 4321L, args, updateDir.resolve("update.log"));

        assertTrue(script.contains("$oldPid = 4321"));
        assertTrue(script.contains("Wait-Process -Id $oldPid"));
        assertTrue(script.contains("robocopy"));
        assertTrue(script.contains("/MIR"));
        assertTrue(script.contains("Copy-Item"));
        assertTrue(script.contains("Start-Process"));
        assertTrue(script.contains("O''Brien"), "单引号应被 PowerShell 双写转义");
        assertTrue(script.contains("--minimized"));
        assertTrue(script.contains("\"--home=C:\\Users\\a b\\home\""), "含空格的参数应加双引号");
        assertTrue(script.contains("Join-Path $src 'fk'"), "应在重启前从更新包补齐 fk/ 本地组件");
        assertTrue(script.contains("/XC /XN /XO"), "规则/主题合并应使用只补缺模式（不覆盖已有文件）");
        assertTrue(script.contains("webGamelistOper-*.jar"), "应在缺少 FK 主程序时补齐 JAR");
        assertTrue(script.contains("data\\rules"), "应创建 data\\rules 目录");
        assertTrue(script.contains("data\\rom-db\\metadat"), "应创建数据目录骨架");
        assertTrue(script.contains("更新包不含 fk/"), "包内无 fk/ 时应跳过并记录日志");
    }

    @Test
    void linuxScriptContainsReplaceStepsAndArgs() {
        Path src = Path.of("/opt/update/staging-1");
        Path dst = Path.of("/opt/fkl-hub");
        Path updateDir = Path.of("/opt/fkl-hub/update");
        HubInstaller.Prepared prepared = new HubInstaller.Prepared(src, dst, updateDir);

        String script = HubInstaller.buildLinuxScript(prepared, 1234L, List.of("--bigscreen"),
                updateDir.resolve("update.log"));

        assertTrue(script.startsWith("#!/bin/sh"));
        assertTrue(script.contains("PID=1234"));
        assertTrue(script.contains("while kill -0"));
        assertTrue(script.contains("cp -a"));
        assertTrue(script.contains("nohup"));
        assertTrue(script.contains("--bigscreen"));
        assertTrue(script.contains("$SRC/fk"), "应从更新包补齐 fk/ 本地组件");
        assertTrue(script.contains("cp -rn"), "规则/主题应只补缺（不覆盖已有文件）");
        assertTrue(script.contains("data/rom-db/metadat"), "应创建数据目录骨架");
        assertTrue(script.contains("更新包不含 fk/"), "包内无 fk/ 时应跳过并记录日志");
    }

    @Test
    void writeApplyScriptCreatesPlatformScript(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path src = Files.createDirectories(dir.resolve("src"));
        Path dst = Files.createDirectories(dir.resolve("dst"));
        HubInstaller.Prepared prepared = new HubInstaller.Prepared(src, dst, home.resolve("update"));

        Path script = HubInstaller.writeApplyScript(prepared, 1L, List.of("--minimized"));
        assertTrue(Files.isRegularFile(script));
        String content = Files.readString(script, StandardCharsets.UTF_8);
        if (HubInstaller.isWindows()) {
            assertTrue(script.getFileName().toString().endsWith(".ps1"));
            assertTrue(content.startsWith("\uFEFF"), "PowerShell 脚本应带 UTF-8 BOM");
            assertTrue(content.contains("Start-Process"));
        } else {
            assertTrue(script.getFileName().toString().endsWith(".sh"));
            assertTrue(content.contains("nohup"));
        }
    }

    @Test
    void restartFkFlagRoundTrip(@TempDir Path dir) throws Exception {
        Path home = dir.resolve("home");
        assertFalse(HubInstaller.consumeRestartFkFlag(home));
        HubInstaller.markRestartFk(home);
        assertTrue(Files.isRegularFile(HubInstaller.restartFkFlag(home)));
        assertTrue(HubInstaller.consumeRestartFkFlag(home));
        assertFalse(HubInstaller.consumeRestartFkFlag(home));
    }

    @Test
    void mergeFkOnlyMissingCopiesOnlyAbsentFiles(@TempDir Path dir) throws Exception {
        Path sourceFk = Files.createDirectories(dir.resolve("pkg").resolve("fk"));
        Path targetFk = Files.createDirectories(dir.resolve("dst").resolve("fk"));
        Files.writeString(sourceFk.resolve("webGamelistOper-2.2.0.jar"), "jar-bytes");
        Files.createDirectories(sourceFk.resolve("data/rules/zh"));
        Files.writeString(sourceFk.resolve("data/rules/translation-config.json"), "{\"pkg\":true}");
        Files.writeString(sourceFk.resolve("data/rules/zh/extra.json"), "{\"extra\":true}");
        Files.createDirectories(sourceFk.resolve("data/themes/default"));
        Files.writeString(sourceFk.resolve("data/themes/default/theme.json"), "{\"theme\":true}");
        Files.createDirectories(sourceFk.resolve("data/database"));
        Files.writeString(sourceFk.resolve("data/database/user.mv.db"), "user-data");

        Files.createDirectories(targetFk.resolve("data/rules"));
        Files.writeString(targetFk.resolve("data/rules/translation-config.json"), "{\"user\":true}");

        int copied = HubInstaller.mergeFkOnlyMissing(sourceFk, targetFk);

        assertEquals(3, copied, "应复制 1 个 JAR + 2 个缺失的规则/主题文件");
        assertEquals("jar-bytes", Files.readString(targetFk.resolve("webGamelistOper-2.2.0.jar")));
        assertEquals("{\"user\":true}", Files.readString(targetFk.resolve("data/rules/translation-config.json")),
                "已有规则文件不得被覆盖");
        assertTrue(Files.isRegularFile(targetFk.resolve("data/rules/zh/extra.json")), "缺失规则应被补齐");
        assertTrue(Files.isRegularFile(targetFk.resolve("data/themes/default/theme.json")), "缺失主题应被补齐");
        assertFalse(Files.exists(targetFk.resolve("data/database/user.mv.db")), "不得复制源包中的数据库");
        assertTrue(Files.isDirectory(targetFk.resolve("data/rom-db/metadat")), "应创建数据目录骨架");

        // 目标已有 JAR 时再次合并：不复制新 JAR，只补缺失的新规则
        Path source2 = Files.createDirectories(dir.resolve("pkg2").resolve("fk"));
        Files.writeString(source2.resolve("webGamelistOper-2.3.0.jar"), "jar2");
        Files.createDirectories(source2.resolve("data/rules"));
        Files.writeString(source2.resolve("data/rules/new-rule.json"), "{}");

        int copied2 = HubInstaller.mergeFkOnlyMissing(source2, targetFk);
        assertEquals(1, copied2, "已有 FK 主程序时不复制 JAR，只补缺失的新规则");
        assertFalse(Files.exists(targetFk.resolve("webGamelistOper-2.3.0.jar")), "已有 JAR 时不应复制新 JAR");
        assertTrue(Files.isRegularFile(targetFk.resolve("data/rules/new-rule.json")));
    }

    @Test
    void repairFkComponentsExtractsPackageAndKeepsExisting(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path zip = dir.resolve("fkl-hub-0.2.0-windows-x64.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("fkl-hub/fkl-hub.exe", bytes("exe"));
        entries.put("fkl-hub/app/hub-app-0.2.0.jar", bytes("hub"));
        entries.put("fkl-hub/fk/webGamelistOper-2.2.0.jar", bytes("jar"));
        entries.put("fkl-hub/fk/data/rules/translation-config.json", bytes("{\"pkg\":true}"));
        entries.put("fkl-hub/fk/data/rules/zh/extra.json", bytes("{\"extra\":true}"));
        entries.put("fkl-hub/fk/data/themes/default/theme.json", bytes("{\"theme\":true}"));
        writeZip(zip, entries);

        Path targetFk = Files.createDirectories(dir.resolve("dst").resolve("fk"));
        Files.createDirectories(targetFk.resolve("data/rules"));
        Files.writeString(targetFk.resolve("data/rules/translation-config.json"), "{\"user\":true}");

        HubInstaller.RepairResult rr = HubInstaller.repairFkComponents(zip, home, targetFk, msg -> { });
        assertTrue(rr.success(), rr.message());
        assertEquals(3, rr.filesCopied(), rr.message());
        assertEquals(targetFk.toAbsolutePath().normalize(), rr.fkDir());
        assertTrue(rr.message().contains("本地组件已补齐"), rr.message());
        assertEquals("{\"user\":true}", Files.readString(targetFk.resolve("data/rules/translation-config.json")),
                "已有规则文件不得被覆盖");
        assertTrue(Files.isRegularFile(targetFk.resolve("webGamelistOper-2.2.0.jar")));
        assertTrue(Files.isRegularFile(targetFk.resolve("data/rules/zh/extra.json")));
        assertTrue(Files.isRegularFile(targetFk.resolve("data/themes/default/theme.json")));
        assertTrue(Files.isDirectory(targetFk.resolve("data/database")));
        try (Stream<Path> s = Files.list(home.resolve("update"))) {
            assertEquals(0, s.count(), "repair-* 临时目录应被清理");
        }

        // 再次补齐应不再复制任何文件
        HubInstaller.RepairResult again = HubInstaller.repairFkComponents(zip, home, targetFk, null);
        assertTrue(again.success(), again.message());
        assertEquals(0, again.filesCopied());
        assertTrue(again.message().contains("无需补齐"), again.message());

        // 包内没有 fk/ 时应失败并说明原因
        Path zipNoFk = dir.resolve("fkl-hub-0.2.1-windows-x64.zip");
        Map<String, byte[]> noFk = new LinkedHashMap<>();
        noFk.put("fkl-hub/fkl-hub.exe", bytes("exe"));
        noFk.put("fkl-hub/app/hub-app-0.2.1.jar", bytes("hub"));
        writeZip(zipNoFk, noFk);
        HubInstaller.RepairResult rrNoFk = HubInstaller.repairFkComponents(zipNoFk, home, targetFk, null);
        assertFalse(rrNoFk.success());
        assertTrue(rrNoFk.message().contains("fk/"), rrNoFk.message());
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static void writeZip(Path zip, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                zos.putNextEntry(ze);
                if (!e.getKey().endsWith("/")) {
                    zos.write(e.getValue());
                }
                zos.closeEntry();
            }
        }
    }
}
