package com.gamelist.guardian.update;

import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.ProcessManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** FK 内核安装器单元测试：JAR 替换 / 回滚 / 解包 / 配置路径更新 */
class FkInstallerTest {

    @Test
    void swapAndRollbackWithDifferentName(@TempDir Path dir) throws Exception {
        Path fkDir = Files.createDirectories(dir.resolve("fk"));
        Path oldJar = fkDir.resolve("webGamelistOper-2.0.0.jar");
        Files.writeString(oldJar, "old-content");
        Path work = Files.createDirectories(dir.resolve("work"));
        Path newJar = work.resolve("webGamelistOper-2.1.0.jar");
        Files.writeString(newJar, "new-content");
        Path backupDir = dir.resolve("backups").resolve("fk");

        FkInstaller.SwapInfo swap = FkInstaller.swapJar(oldJar, newJar, backupDir);
        assertFalse(swap.samePath());
        assertEquals(oldJar, swap.currentJar());
        assertEquals(fkDir.resolve("webGamelistOper-2.1.0.jar"), swap.newJar());
        assertFalse(Files.exists(oldJar), "旧文件名的 JAR 应被移除");
        assertEquals("new-content", Files.readString(swap.newJar()));
        assertNotNull(swap.backup());
        assertTrue(swap.backup().startsWith(backupDir));
        assertEquals("old-content", Files.readString(swap.backup()));

        FkInstaller.rollback(swap);
        assertFalse(Files.exists(swap.newJar()), "回滚应删除新 JAR");
        assertEquals("old-content", Files.readString(oldJar), "回滚应恢复旧 JAR");
    }

    @Test
    void swapAndRollbackWithSameName(@TempDir Path dir) throws Exception {
        Path fkDir = Files.createDirectories(dir.resolve("fk"));
        Path oldJar = fkDir.resolve("webGamelistOper-2.1.jar");
        Files.writeString(oldJar, "old");
        Path work = Files.createDirectories(dir.resolve("work"));
        Path newJar = work.resolve("webGamelistOper-2.1.jar");
        Files.writeString(newJar, "new");

        FkInstaller.SwapInfo swap = FkInstaller.swapJar(oldJar, newJar, dir.resolve("bk"));
        assertTrue(swap.samePath());
        assertEquals("new", Files.readString(oldJar));
        assertNotNull(swap.backup());
        assertEquals("old", Files.readString(swap.backup()));

        FkInstaller.rollback(swap);
        assertEquals("old", Files.readString(oldJar));
    }

    @Test
    void extractJarFromZipPicksShallowestAndValidates(@TempDir Path dir) throws Exception {
        Path work = Files.createDirectories(dir.resolve("work"));
        byte[] jarBytes = buildJarBytes();
        Path zip = dir.resolve("2.2.0-jar.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("webGamelistOper-2.2.0.jar", jarBytes);
        entries.put("docs/README.md", "readme".getBytes(StandardCharsets.UTF_8));
        entries.put("nested/deeper/webGamelistOper-2.1.9.jar", jarBytes);
        writeZip(zip, entries);

        Path extracted = FkInstaller.extractJarFromArchive(zip, work);
        assertNotNull(extracted);
        assertEquals("webGamelistOper-2.2.0.jar", extracted.getFileName().toString(), "应取路径最浅的 JAR");
        assertTrue(FkInstaller.isValidJar(extracted));

        Path zipNoJar = dir.resolve("no-jar.zip");
        Map<String, byte[]> noJar = new LinkedHashMap<>();
        noJar.put("readme.txt", "x".getBytes(StandardCharsets.UTF_8));
        writeZip(zipNoJar, noJar);
        assertNull(FkInstaller.extractJarFromArchive(zipNoJar, work));

        Path direct = dir.resolve("webGamelistOper-3.0.0.jar");
        Files.write(direct, jarBytes);
        Path directWork = Files.createDirectories(dir.resolve("work2"));
        Path directOut = FkInstaller.extractJarFromArchive(direct, directWork);
        assertNotNull(directOut);
        assertEquals("webGamelistOper-3.0.0.jar", directOut.getFileName().toString());
        assertTrue(FkInstaller.isValidJar(directOut));

        Path invalid = dir.resolve("broken.jar");
        Files.writeString(invalid, "not a zip");
        assertFalse(FkInstaller.isValidJar(invalid));
    }

    @Test
    void nextConfiguredJarHandlesRelativeAndAbsolute(@TempDir Path dir) throws Exception {
        Path fkDir = Files.createDirectories(dir.resolve("fk"));
        Path home = Files.createDirectories(dir.resolve("home"));
        Path oldJar = fkDir.resolve("webGamelistOper-2.0.0.jar");
        Path newJar = fkDir.resolve("webGamelistOper-2.1.0.jar");
        Files.writeString(oldJar, "old");

        assertEquals("", FkInstaller.nextConfiguredJar("", fkDir, home, oldJar, newJar));
        assertNull(FkInstaller.nextConfiguredJar(null, fkDir, home, oldJar, newJar));

        assertEquals("webGamelistOper-2.1.0.jar",
                FkInstaller.nextConfiguredJar("webGamelistOper-2.0.0.jar", fkDir, home, oldJar, newJar),
                "相对文件名应更新为新文件名");

        Path oldTarget = fkDir.resolve("target").resolve("webGamelistOper-2.0.0.jar");
        Path newTarget = fkDir.resolve("target").resolve("webGamelistOper-2.1.0.jar");
        assertEquals("target/webGamelistOper-2.1.0.jar",
                FkInstaller.nextConfiguredJar("target/webGamelistOper-2.0.0.jar", fkDir, home, oldTarget, newTarget),
                "子目录相对路径应保持相对");

        assertEquals(newJar.toAbsolutePath().normalize().toString(),
                FkInstaller.nextConfiguredJar(oldJar.toAbsolutePath().toString(), fkDir, home, oldJar, newJar),
                "绝对路径应更新为新绝对路径");

        Path oldHomeJar = Files.createDirectories(home.resolve("jars")).resolve("webGamelistOper-2.0.0.jar");
        Path newHomeJar = home.resolve("jars").resolve("webGamelistOper-2.1.0.jar");
        Files.writeString(oldHomeJar, "old");
        assertEquals("jars/webGamelistOper-2.1.0.jar",
                FkInstaller.nextConfiguredJar("jars/webGamelistOper-2.0.0.jar", fkDir, home, oldHomeJar, newHomeJar),
                "相对 home 的路径应保持相对");

        assertEquals("custom.jar",
                FkInstaller.nextConfiguredJar("custom.jar", fkDir, home, oldJar, newJar),
                "无关配置值应保持不变");
    }

    @Test
    void extractDataBundleAndMergeOnlyMissing(@TempDir Path dir) throws Exception {
        byte[] jarBytes = buildJarBytes();
        Path zip = dir.resolve("2.2.0-jar.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("webGamelistOper-2.2.0.jar", jarBytes);
        entries.put("data/rules/translation-config.json", "{\"pkg\":true}".getBytes(StandardCharsets.UTF_8));
        entries.put("data/rules/zh/extra.json", "{\"extra\":true}".getBytes(StandardCharsets.UTF_8));
        entries.put("data/themes/default/theme.json", "{\"theme\":true}".getBytes(StandardCharsets.UTF_8));
        entries.put("docs/README.md", "docs".getBytes(StandardCharsets.UTF_8));
        writeZip(zip, entries);
        Path work = Files.createDirectories(dir.resolve("work"));

        assertTrue(FkInstaller.extractDataBundle(zip, work));
        assertTrue(Files.isRegularFile(work.resolve("data/rules/translation-config.json")));
        assertTrue(Files.isRegularFile(work.resolve("data/rules/zh/extra.json")));
        assertTrue(Files.isRegularFile(work.resolve("data/themes/default/theme.json")));
        assertFalse(Files.exists(work.resolve("docs")), "只应提取 data/rules 与 data/themes");

        // 带前缀目录的打包形式
        Path nestedZip = dir.resolve("nested.zip");
        Map<String, byte[]> nested = new LinkedHashMap<>();
        nested.put("Frontend-Killer/data/rules/a.json", "{\"a\":1}".getBytes(StandardCharsets.UTF_8));
        nested.put("Frontend-Killer/data/database/user.mv.db", "db".getBytes(StandardCharsets.UTF_8));
        writeZip(nestedZip, nested);
        Path work2 = Files.createDirectories(dir.resolve("work2"));
        assertTrue(FkInstaller.extractDataBundle(nestedZip, work2));
        assertTrue(Files.isRegularFile(work2.resolve("data/rules/a.json")));
        assertFalse(Files.exists(work2.resolve("data/database")), "不应提取数据库");

        // .jar 资产不含数据包
        Path plainJar = dir.resolve("webGamelistOper-2.2.0.jar");
        Files.write(plainJar, jarBytes);
        assertFalse(FkInstaller.extractDataBundle(plainJar, Files.createDirectories(dir.resolve("work3"))));

        // 只补缺合并：目标已有同名规则不覆盖，新文件复制，骨架目录创建
        Path fkDir = Files.createDirectories(dir.resolve("fk"));
        Files.createDirectories(fkDir.resolve("data/rules"));
        Files.writeString(fkDir.resolve("data/rules/translation-config.json"), "{\"user\":true}");
        int copied = FkInstaller.applyLocalData(fkDir, work);
        assertEquals(2, copied, "只复制缺失的 2 个规则/主题文件");
        assertEquals("{\"user\":true}", Files.readString(fkDir.resolve("data/rules/translation-config.json")),
                "已有规则文件不得被覆盖");
        assertTrue(Files.isRegularFile(fkDir.resolve("data/rules/zh/extra.json")));
        assertTrue(Files.isRegularFile(fkDir.resolve("data/themes/default/theme.json")));
        assertTrue(Files.isDirectory(fkDir.resolve("data/rom-db/metadat")), "应创建数据目录骨架");
        assertTrue(Files.isDirectory(fkDir.resolve("data/rom-db/rdb")));
        assertTrue(Files.isDirectory(fkDir.resolve("data/work")));
        assertTrue(Files.isDirectory(fkDir.resolve("logs")));
    }

    @Test
    void installIntoDefaultAppBaseFkWhenDirectoryMissing(@TempDir Path dir) throws Exception {
        String oldAppPath = System.getProperty("jpackage.app-path");
        Path appBase = dir.resolve("hubapp");
        System.setProperty("jpackage.app-path", appBase.resolve("fkl-hub.exe").toString());
        ProcessManager manager = null;
        try {
            GuardianConfig config = new GuardianConfig();
            Path home = Files.createDirectories(dir.resolve("home"));
            // 失效的配置：目录不存在 + fkJar 指向不存在的文件，安装后应被修正
            config.setFkDir(dir.resolve("missing-fk").toString());
            config.setFkJar(dir.resolve("missing-fk").resolve("webGamelistOper-1.0.0.jar").toString());

            Path zip = dir.resolve("2.2.0-jar.zip");
            Map<String, byte[]> entries = new LinkedHashMap<>();
            entries.put("webGamelistOper-2.2.0.jar", buildJarBytes());
            entries.put("data/rules/translation-config.json", "{}".getBytes(StandardCharsets.UTF_8));
            entries.put("data/themes/default/theme.json", "{}".getBytes(StandardCharsets.UTF_8));
            writeZip(zip, entries);

            manager = new ProcessManager(config, home) {
                @Override
                public Path resolveFkDir() {
                    return null;
                }
            };
            FkInstaller.Result r = FkInstaller.install(manager, config, home, zip, null);

            assertTrue(r.success(), r.message());
            assertFalse(r.restarted());
            assertTrue(r.message().contains("已安装"), r.message());
            assertTrue(r.message().contains("已补齐本地规则/主题 2 个文件"), r.message());
            Path expectedFk = appBase.toAbsolutePath().normalize().resolve("fk");
            assertTrue(Files.isRegularFile(expectedFk.resolve("webGamelistOper-2.2.0.jar")), "应安装到 <appBase>/fk");
            assertTrue(Files.isRegularFile(expectedFk.resolve("data/rules/translation-config.json")));
            assertTrue(Files.isRegularFile(expectedFk.resolve("data/themes/default/theme.json")));
            assertTrue(Files.isDirectory(expectedFk.resolve("data/database")));
            assertTrue(Files.isRegularFile(home.resolve("guardian.properties")), "应保存配置");
            assertEquals(expectedFk.toString(), config.getFkDir(), "失效 fk.dir 应修正为实际安装目录");
            assertEquals(expectedFk.resolve("webGamelistOper-2.2.0.jar").toString(), config.getFkJar(),
                    "失效 fkJar 应修正为新安装的 JAR");
        } finally {
            if (oldAppPath == null) {
                System.clearProperty("jpackage.app-path");
            } else {
                System.setProperty("jpackage.app-path", oldAppPath);
            }
            if (manager != null) {
                manager.shutdown();
            }
        }
    }

    @Test
    void repairStaleConfigFixesMissingDirAndJar(@TempDir Path dir) throws Exception {
        Path fkDir = Files.createDirectories(dir.resolve("fk"));
        Path home = Files.createDirectories(dir.resolve("home"));
        Path jar = fkDir.resolve("webGamelistOper-2.5.0.jar");
        Files.writeString(jar, "jar");

        GuardianConfig config = new GuardianConfig();
        config.setFkDir(dir.resolve("gone").toString());
        config.setFkJar("webGamelistOper-1.0.0.jar");

        assertTrue(FkInstaller.repairStaleConfig(config, home, fkDir));
        assertEquals(fkDir.toAbsolutePath().normalize().toString(), config.getFkDir());
        assertEquals("webGamelistOper-2.5.0.jar", config.getFkJar(),
                "失效 fkJar 应修正为找到的 JAR（保持相对风格）");
        assertFalse(FkInstaller.repairStaleConfig(config, home, fkDir), "配置已有效时不应再报告变更");
    }

    private static byte[] buildJarBytes() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Implementation-Version", "2.2.0");
        try (JarOutputStream jos = new JarOutputStream(bos, manifest)) {
            jos.putNextEntry(new ZipEntry("com/example/App.class"));
            jos.write(new byte[]{1, 2, 3});
            jos.closeEntry();
        }
        return bos.toByteArray();
    }

    private static void writeZip(Path zip, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }
}
