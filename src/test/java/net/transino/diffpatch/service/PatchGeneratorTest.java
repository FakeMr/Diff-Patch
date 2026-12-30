package net.transino.diffpatch.service;

import net.transino.diffpatch.config.DiffPatchProperties;
import net.transino.diffpatch.config.SettingsService;
import net.transino.diffpatch.domain.ChangeType;
import net.transino.diffpatch.domain.FileChange;
import net.transino.diffpatch.domain.IgnoredFile;
import net.transino.diffpatch.domain.PatchRequest;
import net.transino.diffpatch.domain.PatchResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 补丁生成核心逻辑测试：文件夹比对、war 包与文件夹混合比对。
 */
@SpringBootTest(properties = "diff-patch.settings-file=target/test-settings.json")
class PatchGeneratorTest {

    @Autowired
    private PatchGenerator patchGenerator;

    @Autowired
    private SettingsService settingsService;

    /** 最大补丁文件数量只认配置（yml），测试里直接改这个配置值来构造超限场景 */
    @Autowired
    private DiffPatchProperties properties;

    @TempDir
    Path tempDir;

    @Test
    void shouldPickAddedModifiedAndDeletedFiles() throws IOException {
        Path oldDir = tempDir.resolve("old");
        Path newDir = tempDir.resolve("new");
        Path outDir = tempDir.resolve("out");
        Files.createDirectories(outDir);

        write(oldDir.resolve("WEB-INF/classes/com/demo/Service.class"), "old-class-content");
        write(oldDir.resolve("WEB-INF/classes/com/demo/Helper.class"), "same-content");
        write(oldDir.resolve("WEB-INF/web.xml"), "old-xml");
        write(oldDir.resolve("WEB-INF/classes/Leak.class"), "only-in-old");

        write(newDir.resolve("WEB-INF/classes/com/demo/Service.class"), "new-class-content-v2");
        write(newDir.resolve("WEB-INF/classes/com/demo/Helper.class"), "same-content");
        write(newDir.resolve("WEB-INF/web.xml"), "old-xml");
        write(newDir.resolve("WEB-INF/lib/demo-1.1.0.jar"), "brand-new-jar");

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(outDir.toString());
        request.setPatchName("demo");

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work"),
                (phase, current, total, message) -> { });

        assertThat(result.getAddedCount()).isEqualTo(1);
        assertThat(result.getModifiedCount()).isEqualTo(1);
        assertThat(result.getDeletedCount()).isEqualTo(1);
        assertThat(result.getUnchangedCount()).isEqualTo(2);
        assertThat(result.getNewFileCount()).isEqualTo(4);

        Map<String, ChangeType> changed = new TreeMap<String, ChangeType>();
        for (FileChange change : result.getChanges()) {
            changed.put(change.getPath(), change.getType());
        }
        assertThat(changed).containsEntry("WEB-INF/classes/com/demo/Service.class", ChangeType.MODIFIED)
                .containsEntry("WEB-INF/lib/demo-1.1.0.jar", ChangeType.ADDED)
                .containsEntry("WEB-INF/classes/Leak.class", ChangeType.DELETED)
                .doesNotContainKey("WEB-INF/web.xml");

        Path patchDir = Paths.get(result.getPatchDir());
        assertThat(patchDir).isDirectory();
        assertThat(read(patchDir.resolve("WEB-INF/classes/com/demo/Service.class"))).isEqualTo("new-class-content-v2");
        assertThat(patchDir.resolve("WEB-INF/lib/demo-1.1.0.jar")).exists();
        assertThat(patchDir.resolve("WEB-INF/web.xml")).doesNotExist();
        assertThat(patchDir.resolve("WEB-INF/classes/Leak.class")).doesNotExist();

        assertThat(Paths.get(result.getZipFile())).isRegularFile();
        assertThat(Paths.get(result.getManifestFile())).isRegularFile();
        List<String> zipEntries = listZipEntries(Paths.get(result.getZipFile()));
        assertThat(zipEntries).contains("WEB-INF/classes/com/demo/Service.class",
                "WEB-INF/lib/demo-1.1.0.jar", "patch-manifest.txt");
    }

    @Test
    void shouldTreatJarVersionUpgradeAsModified() throws IOException {
        Path oldDir = tempDir.resolve("up-old");
        Path newDir = tempDir.resolve("up-new");
        Path outDir = tempDir.resolve("up-out");
        Files.createDirectories(outDir);

        writeRaw(oldDir.resolve("WEB-INF/lib/demo-1.0.0.jar"), new byte[]{1, 2, 3});
        writeRaw(newDir.resolve("WEB-INF/lib/demo-1.2.0.jar"), new byte[]{9, 8, 7, 6});
        write(oldDir.resolve("WEB-INF/classes/A.class"), "v1");
        write(newDir.resolve("WEB-INF/classes/A.class"), "v2");

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(outDir.toString());
        request.setPatchName("up");

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-up"),
                (phase, current, total, message) -> { });

        // 旧 jar 消失 + 新 jar 出现 → 算一组版本变化（计入修改，不算新增/删除）
        assertThat(result.getUpgradedCount()).isEqualTo(1);
        assertThat(result.getJarUpgradeCount()).isEqualTo(1);
        assertThat(result.getJarDowngradeCount()).isZero();
        assertThat(result.getAddedCount()).isZero();
        assertThat(result.getDeletedCount()).isZero();
        assertThat(result.getModifiedCount()).isEqualTo(2);
        assertThat(result.getUnchangedCount()).isZero();

        FileChange jar = null;
        for (FileChange change : result.getChanges()) {
            if (change.getPath().endsWith("demo-1.2.0.jar")) {
                jar = change;
            }
        }
        assertThat(jar).isNotNull();
        assertThat(jar.getType()).isEqualTo(ChangeType.UPGRADED);
        assertThat(jar.getOldPath()).isEqualTo("WEB-INF/lib/demo-1.0.0.jar");
        assertThat(jar.getOldSize()).isEqualTo(3L);
        assertThat(jar.getNewSize()).isEqualTo(4L);
        assertThat(jar.getOldVersion()).isEqualTo("1.0.0");
        assertThat(jar.getNewVersion()).isEqualTo("1.2.0");
        assertThat(jar.getVersionDirection()).isEqualTo("upgrade");
        assertThat(jar.getOldHash()).isNotNull();
        assertThat(jar.getNewHash()).isNotNull();
        assertThat(jar.getOldHash()).isNotEqualTo(jar.getNewHash());

        Path patchDir = Paths.get(result.getPatchDir());
        assertThat(patchDir.resolve("WEB-INF/lib/demo-1.2.0.jar")).exists();
        assertThat(patchDir.resolve("WEB-INF/lib/demo-1.0.0.jar")).doesNotExist();

        List<String> manifest = Files.readAllLines(Paths.get(result.getManifestFile()), StandardCharsets.UTF_8);
        assertThat(manifest).anyMatch(line -> line.startsWith("[版本变化] WEB-INF/lib/demo-1.2.0.jar"));
        assertThat(String.join("\n", manifest)).contains("jar 版本变化: 1 个");
        assertThat(String.join("\n", manifest)).contains("（1.0.0 → 1.2.0，升级）");
    }

    @Test
    void shouldMarkDowngradeWhenNewJarVersionIsLower() throws IOException {
        Path oldDir = tempDir.resolve("down-old");
        Path newDir = tempDir.resolve("down-new");
        Path outDir = tempDir.resolve("down-out");
        Files.createDirectories(outDir);

        // 新包里同一个 artifact 的版本号反而更小：归类仍然是「修改（版本变化）」，但方向是降级
        writeRaw(oldDir.resolve("WEB-INF/lib/tool-1.3.7.jar"), new byte[]{1, 2});
        writeRaw(newDir.resolve("WEB-INF/lib/tool-1.3.6.jar"), new byte[]{3, 4, 5});

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(outDir.toString());
        request.setPatchName("down");

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-down"),
                (phase, current, total, message) -> { });

        assertThat(result.getModifiedCount()).isEqualTo(1);
        assertThat(result.getAddedCount()).isZero();
        assertThat(result.getDeletedCount()).isZero();
        assertThat(result.getJarUpgradeCount()).isZero();
        assertThat(result.getJarDowngradeCount()).isEqualTo(1);
        FileChange jar = result.getChanges().get(0);
        assertThat(jar.getOldVersion()).isEqualTo("1.3.7");
        assertThat(jar.getNewVersion()).isEqualTo("1.3.6");
        assertThat(jar.getVersionDirection()).isEqualTo("downgrade");
        assertThat(Paths.get(result.getPatchDir()).resolve("WEB-INF/lib/tool-1.3.6.jar")).exists();
        assertThat(String.join("\n", Files.readAllLines(Paths.get(result.getManifestFile()),
                StandardCharsets.UTF_8))).contains("（1.3.7 → 1.3.6，降级）");
    }

    @Test
    void shouldCompareVersionTextsForUpgradeOrDowngrade() {
        assertThat(PatchGenerator.versionDirection("1.3.7", "1.3.6")).isEqualTo("downgrade");
        assertThat(PatchGenerator.versionDirection("1.3.6", "1.3.7")).isEqualTo("upgrade");
        assertThat(PatchGenerator.versionDirection("1.3.6", "1.3.6")).isEqualTo("change");
        assertThat(PatchGenerator.versionDirection("4.3.29.RELEASE", "4.3.30.RELEASE")).isEqualTo("upgrade");
        assertThat(PatchGenerator.versionDirection(null, "2.0")).isEqualTo("change");
        // 分段按数值比大小，不是字符串比大小
        assertThat(PatchGenerator.compareVersionText("1.2", "1.10")).isEqualTo(-1);
        assertThat(PatchGenerator.compareVersionText("2.0", "2.0.1")).isEqualTo(-1);
    }

    @Test
    void shouldSkipExcludedConfigExtensionsFromPatch() throws IOException {
        Path oldDir = tempDir.resolve("excl-old");
        Path newDir = tempDir.resolve("excl-new");
        Path outDir = tempDir.resolve("excl-out");
        Files.createDirectories(outDir);

        write(oldDir.resolve("WEB-INF/classes/config.properties"), "db.url=old");
        write(newDir.resolve("WEB-INF/classes/config.properties"), "db.url=new");
        write(oldDir.resolve("WEB-INF/classes/app.properties"), "x=1");
        write(newDir.resolve("WEB-INF/classes/app.properties"), "x=1");
        write(oldDir.resolve("WEB-INF/classes/db.properties"), "only-in-old");
        write(oldDir.resolve("WEB-INF/classes/A.class"), "v1");
        write(newDir.resolve("WEB-INF/classes/A.class"), "v2");

        List<String> original = settingsService.getExcludedExtensions();
        try {
            settingsService.updateSettings(null, null, null, null, null,
                    java.util.Collections.singletonList(".PROPERTIES"));

            PatchRequest request = new PatchRequest();
            request.setNewPath(newDir.toString());
            request.setOldPath(oldDir.toString());
            request.setOutputDir(outDir.toString());
            request.setPatchName("excl");

            PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-excl"),
                    (phase, current, total, message) -> { });

            // config.properties 内容变了但被排除；db.properties 只在旧包（删除）也被排除；app.properties 未变仍是未变化
            assertThat(result.getExcludedCount()).isEqualTo(2);
            assertThat(result.getAddedCount()).isZero();
            assertThat(result.getModifiedCount()).isEqualTo(1);
            assertThat(result.getDeletedCount()).isZero();
            assertThat(result.getUnchangedCount()).isEqualTo(1);

            FileChange excluded = null;
            for (FileChange change : result.getChanges()) {
                if (change.getPath().endsWith("config.properties")) {
                    excluded = change;
                }
            }
            assertThat(excluded).isNotNull();
            assertThat(excluded.getType()).isEqualTo(ChangeType.EXCLUDED);
            assertThat(excluded.getExcludedFrom()).isEqualTo(ChangeType.MODIFIED);
            assertThat(excluded.getNewHash()).isNotNull();
            assertThat(excluded.getOldHash()).isNotNull();

            Path patchDir = Paths.get(result.getPatchDir());
            assertThat(patchDir.resolve("WEB-INF/classes/config.properties")).doesNotExist();
            assertThat(patchDir.resolve("WEB-INF/classes/A.class")).exists();

            String manifest = String.join("\n", Files.readAllLines(Paths.get(result.getManifestFile()),
                    StandardCharsets.UTF_8));
            assertThat(manifest).contains("已排除(配置文件): 2 个");
            assertThat(manifest).contains("[已排除] WEB-INF/classes/config.properties");
            assertThat(manifest).contains("后缀 .properties");
        } finally {
            settingsService.updateSettings(null, null, null, null, null, original);
        }
    }

    @Test
    void shouldNotPairDifferentJarArtifacts() throws IOException {
        Path oldDir = tempDir.resolve("no-up-old");
        Path newDir = tempDir.resolve("no-up-new");
        Path outDir = tempDir.resolve("no-up-out");
        Files.createDirectories(outDir);

        // artifact 名不同（bcprov-jdk15on 与 bcprov-jdk15to18），不能当成版本升级
        writeRaw(oldDir.resolve("WEB-INF/lib/bcprov-jdk15on-1.69.jar"), new byte[]{1});
        writeRaw(newDir.resolve("WEB-INF/lib/bcprov-jdk15to18-1.87.jar"), new byte[]{2});

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(outDir.toString());
        request.setPatchName("no-up");

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-no-up"),
                (phase, current, total, message) -> { });

        assertThat(result.getUpgradedCount()).isZero();
        assertThat(result.getAddedCount()).isEqualTo(1);
        assertThat(result.getDeletedCount()).isEqualTo(1);
        assertThat(result.getModifiedCount()).isZero();

        Map<String, ChangeType> changed = new TreeMap<String, ChangeType>();
        for (FileChange change : result.getChanges()) {
            changed.put(change.getPath(), change.getType());
        }
        assertThat(changed)
                .containsEntry("WEB-INF/lib/bcprov-jdk15to18-1.87.jar", ChangeType.ADDED)
                .containsEntry("WEB-INF/lib/bcprov-jdk15on-1.69.jar", ChangeType.DELETED);
    }

    @Test
    void shouldParseJarArtifactName() {
        PatchGenerator.JarArtifact spring =
                PatchGenerator.parseJarArtifact("WEB-INF/lib/spring-expression-4.3.29.RELEASE.jar");
        assertThat(spring).isNotNull();
        assertThat(spring.dir).isEqualTo("WEB-INF/lib");
        assertThat(spring.base).isEqualTo("spring-expression");
        assertThat(spring.version).isEqualTo("4.3.29.RELEASE");
        assertThat(spring.classifier).isEmpty();

        PatchGenerator.JarArtifact bcprov =
                PatchGenerator.parseJarArtifact("WEB-INF/lib/bcprov-jdk15on-1.69.jar");
        assertThat(bcprov.base).isEqualTo("bcprov-jdk15on");
        assertThat(bcprov.version).isEqualTo("1.69");

        PatchGenerator.JarArtifact sources =
                PatchGenerator.parseJarArtifact("WEB-INF/lib/demo-1.2.0-sources.jar");
        assertThat(sources.base).isEqualTo("demo");
        assertThat(sources.version).isEqualTo("1.2.0-sources");
        assertThat(sources.classifier).isEqualTo("sources");

        assertThat(PatchGenerator.parseJarArtifact("WEB-INF/lib/not-a-jar.txt")).isNull();
        assertThat(PatchGenerator.parseJarArtifact("WEB-INF/lib/demo.jar")).isNull();
    }

    @Test
    void shouldCompareWarWithFolderWhenTopLevelMatches() throws IOException {
        // 新版本是 war 包、旧版本是文件夹：顶层都有 WEB-INF，应正常比对（压缩包先解压）
        Path newWar = tempDir.resolve("mixed-new-2.0.0.war");
        Map<String, String> entries = new TreeMap<String, String>();
        entries.put("WEB-INF/classes/com/demo/Service.class", "v2");
        entries.put("WEB-INF/web.xml", "same");
        createWar(newWar, entries);

        Path oldDir = tempDir.resolve("mixed-old-webapp");
        write(oldDir.resolve("WEB-INF/classes/com/demo/Service.class"), "v1");
        write(oldDir.resolve("WEB-INF/web.xml"), "same");
        Files.createDirectories(tempDir.resolve("mixed-out"));

        PatchRequest request = new PatchRequest();
        request.setNewPath(newWar.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(tempDir.resolve("mixed-out").toString());

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-mixed"),
                (phase, current, total, message) -> { });

        assertThat(result.getModifiedCount()).isEqualTo(1);
        assertThat(result.getAddedCount()).isZero();
        assertThat(result.getDeletedCount()).isZero();
        assertThat(result.getChanges()).hasSize(1);
        assertThat(result.getChanges().get(0).getPath())
                .isEqualTo("WEB-INF/classes/com/demo/Service.class");
    }

    @Test
    void shouldCompareZipWithWar() throws IOException {
        // 两个压缩包后缀不同（zip 对 war）也照常按解压后的内容比
        Path newZip = tempDir.resolve("zip-new.zip");
        Map<String, String> newEntries = new TreeMap<String, String>();
        newEntries.put("WEB-INF/lib/demo-1.2.0.jar", "v2");
        createWar(newZip, newEntries);

        Path oldWar = tempDir.resolve("war-old.war");
        Map<String, String> oldEntries = new TreeMap<String, String>();
        oldEntries.put("WEB-INF/lib/demo-1.0.0.jar", "v1");
        createWar(oldWar, oldEntries);
        Files.createDirectories(tempDir.resolve("zip-mixed-out"));

        PatchRequest request = new PatchRequest();
        request.setNewPath(newZip.toString());
        request.setOldPath(oldWar.toString());
        request.setOutputDir(tempDir.resolve("zip-mixed-out").toString());

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-zip-mixed"),
                (phase, current, total, message) -> { });

        assertThat(result.getUpgradedCount()).isEqualTo(1);
        assertThat(result.getModifiedCount()).isEqualTo(1);
        assertThat(result.getAddedCount()).isZero();
        assertThat(result.getDeletedCount()).isZero();
    }

    @Test
    void shouldRejectWhenTopLevelTotallyDifferent() throws IOException {
        // 新版本多选了一层目录（顶层只有 app-v2），旧版本顶层是 WEB-INF → 第一层完全不同，直接终止
        Path newDir = tempDir.resolve("toplevel-new");
        Path oldDir = tempDir.resolve("toplevel-old/legacy-v1");
        write(newDir.resolve("app-v2/WEB-INF/web.xml"), "new");
        write(oldDir.resolve("WEB-INF/web.xml"), "old");
        Files.createDirectories(tempDir.resolve("toplevel-out"));

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(tempDir.resolve("toplevel-out").toString());

        assertThatThrownBy(() -> patchGenerator.generate(request, tempDir.resolve("work-toplevel"),
                (phase, current, total, message) -> { }))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("第一层")
                .hasMessageContaining("已终止比对");
    }

    @Test
    void shouldRejectWhenDiffFilesExceedMaxPatchFiles() throws IOException {
        int original = properties.getDefaultMaxPatchFiles();
        Path oldDir = tempDir.resolve("limit-old");
        Path newDir = tempDir.resolve("limit-new");
        for (int i = 1; i <= 5; i++) {
            write(oldDir.resolve("WEB-INF/classes/C" + i + ".class"), "v1-" + i);
            write(newDir.resolve("WEB-INF/classes/C" + i + ".class"), "v2-" + i);
        }
        Files.createDirectories(tempDir.resolve("limit-out"));

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(tempDir.resolve("limit-out").toString());

        try {
            properties.setDefaultMaxPatchFiles(3);
            assertThatThrownBy(() -> patchGenerator.generate(request, tempDir.resolve("work6"),
                    (phase, current, total, message) -> { }))
                    .isInstanceOf(PatchLimitExceededException.class)
                    .hasMessageContaining("最大补丁文件数量")
                    .hasMessageContaining("建议升级版本")
                    .hasMessageContaining("郏高阳");
        } finally {
            properties.setDefaultMaxPatchFiles(original);
        }
    }

    @Test
    void shouldCarrySummaryWhenLimitExceeded() throws IOException {
        int original = properties.getDefaultMaxPatchFiles();
        Path oldDir = tempDir.resolve("sum-old");
        Path newDir = tempDir.resolve("sum-new");
        write(oldDir.resolve("WEB-INF/classes/M1.class"), "old-1");
        write(oldDir.resolve("WEB-INF/web.xml"), "same");
        write(newDir.resolve("WEB-INF/classes/M1.class"), "new-1");
        write(newDir.resolve("WEB-INF/web.xml"), "same");
        write(newDir.resolve("WEB-INF/classes/Extra.class"), "extra");
        Files.createDirectories(tempDir.resolve("sum-out"));

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(tempDir.resolve("sum-out").toString());

        try {
            properties.setDefaultMaxPatchFiles(1);
            PatchLimitExceededException error = null;
            try {
                patchGenerator.generate(request, tempDir.resolve("work7"),
                        (phase, current, total, message) -> { });
            } catch (PatchLimitExceededException e) {
                error = e;
            }
            assertThat(error).isNotNull();
            assertThat(error.getSummary().getAddedCount()).isEqualTo(1);
            assertThat(error.getSummary().getModifiedCount()).isEqualTo(1);
            assertThat(error.getSummary().getDeletedCount()).isZero();
            assertThat(error.getSummary().getUnchangedCount()).isEqualTo(1);
            assertThat(error.getSummary().getPatchFileCount()).isEqualTo(2);
            assertThat(error.getSummary().getNewFileCount()).isEqualTo(3);
            assertThat(error.getSummary().getOldFileCount()).isEqualTo(2);
        } finally {
            properties.setDefaultMaxPatchFiles(original);
        }
        // 超限时不产出任何补丁文件
        assertThat(tempDir.resolve("sum-out").toFile().list()).isEmpty();
    }

    @Test
    void shouldIgnoreFilesDifferentOnlyByLineEndings() throws IOException {
        boolean originalIgnore = settingsService.isIgnoreLineEndings();
        settingsService.updateSettings(true, null, null, null, null);
        Path oldDir = tempDir.resolve("eol-old");
        Path newDir = tempDir.resolve("eol-new");
        Path outDir = tempDir.resolve("eol-out");
        Files.createDirectories(outDir);

        // 文本文件：旧版 LF，新版 CRLF，内容一样
        writeRaw(oldDir.resolve("pages/list.html"), "<html>\n<body>hello</body>\n</html>\n".getBytes(StandardCharsets.UTF_8));
        writeRaw(newDir.resolve("pages/list.html"),
                "<html>\r\n<body>hello</body>\r\n</html>\r\n".getBytes(StandardCharsets.UTF_8));
        // 文本文件：真的改了内容，必须算修改
        writeRaw(oldDir.resolve("pages/detail.html"), "<html>v1</html>\n".getBytes(StandardCharsets.UTF_8));
        writeRaw(newDir.resolve("pages/detail.html"), "<html>v2</html>\r\n".getBytes(StandardCharsets.UTF_8));
        // 二进制文件：只差一个 0x0D 字节也必须算修改（不做行尾归一化）
        writeRaw(oldDir.resolve("WEB-INF/classes/A.class"),
                new byte[]{1, 2, 3, 4, 5});
        writeRaw(newDir.resolve("WEB-INF/classes/A.class"),
                new byte[]{1, 2, 3, 13, 5});
        // 未知后缀但内容是纯文本（没有 NUL 字节）：同样忽略行尾差异
        writeRaw(oldDir.resolve("WEB-INF/classes/custom.zzz"), "a\nb\n".getBytes(StandardCharsets.UTF_8));
        writeRaw(newDir.resolve("WEB-INF/classes/custom.zzz"), "a\r\nb\r\n".getBytes(StandardCharsets.UTF_8));
        // 明确是二进制后缀（.bin）：即使只差一个 0x0D 也算修改
        writeRaw(oldDir.resolve("WEB-INF/classes/blob.bin"), new byte[]{7, 8, 9});
        writeRaw(newDir.resolve("WEB-INF/classes/blob.bin"), new byte[]{7, 13, 9});

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(outDir.toString());
        request.setPatchName("eol");

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work9"),
                (phase, current, total, message) -> { });

        assertThat(result.getModifiedCount()).isEqualTo(3);
        assertThat(result.getAddedCount()).isZero();
        assertThat(result.getUnchangedCount()).isEqualTo(2);
        assertThat(result.getLineEndingIgnoredCount()).isEqualTo(2);
        assertThat(result.getChanges()).extracting(FileChange::getPath)
                .containsExactlyInAnyOrder("pages/detail.html", "WEB-INF/classes/A.class", "WEB-INF/classes/blob.bin");

        Path patchDir = Paths.get(result.getPatchDir());
        assertThat(patchDir.resolve("pages/list.html")).doesNotExist();
        assertThat(patchDir.resolve("WEB-INF/classes/custom.zzz")).doesNotExist();
        assertThat(patchDir.resolve("pages/detail.html")).exists();

        settingsService.updateSettings(originalIgnore, null, null, null, null);
    }

    @Test
    void shouldDefaultOutputDirToNewVersionDirectory() throws IOException {
        Path base = tempDir.resolve("rel");
        Path oldDir = base.resolve("old-webapp");
        Path newDir = base.resolve("new-build");
        write(oldDir.resolve("WEB-INF/classes/A.class"), "v1");
        write(newDir.resolve("WEB-INF/classes/A.class"), "v2");

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        // 不填输出目录
        request.setOutputDir("");

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work8"),
                (phase, current, total, message) -> { });

        assertThat(Paths.get(result.getPatchDir()).getParent()).isEqualTo(base);
        assertThat(Paths.get(result.getZipFile()).getParent()).isEqualTo(base);
    }

    @Test
    void shouldCompareWarAgainstWar() throws IOException {
        Map<String, String> oldEntries = new TreeMap<String, String>();
        oldEntries.put("WEB-INF/classes/com/demo/Service.class", "v1");
        oldEntries.put("WEB-INF/web.xml", "same");
        Map<String, String> newEntries = new TreeMap<String, String>();
        newEntries.put("WEB-INF/classes/com/demo/Service.class", "v2");
        newEntries.put("WEB-INF/web.xml", "same");
        newEntries.put("WEB-INF/lib/demo-1.1.0.jar", "new-jar");

        Path oldWar = tempDir.resolve("old.war");
        Path newWar = tempDir.resolve("new.war");
        createWar(oldWar, oldEntries);
        createWar(newWar, newEntries);

        PatchRequest request = new PatchRequest();
        request.setNewPath(newWar.toString());
        request.setOldPath(oldWar.toString());
        request.setOutputDir(tempDir.resolve("war-out").toString());

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work4"),
                (phase, current, total, message) -> { });

        assertThat(result.getNewSourceType()).isEqualTo("压缩包");
        assertThat(result.getOldSourceType()).isEqualTo("压缩包");
        assertThat(result.getAddedCount()).isEqualTo(1);
        assertThat(result.getModifiedCount()).isEqualTo(1);
        assertThat(result.getDeletedCount()).isZero();
        // 未填补丁名 → 默认「旧版本文件名-patch」
        assertThat(result.getPatchDir()).contains("old-patch-");
    }

    @Test
    void shouldKeepModifiedChangesWhenDetailIsTruncated() throws IOException {
        Path oldDir = tempDir.resolve("trunc-old");
        Path newDir = tempDir.resolve("trunc-new");
        Path outDir = tempDir.resolve("trunc-out");
        Files.createDirectories(outDir);

        // 旧包里的「运行时垃圾」：大量只在旧版本存在的文件，按路径排序会排在最前面
        for (int i = 0; i < 30; i++) {
            write(oldDir.resolve("WEB-INF/temp/junk-" + i + ".tmp"), "junk-" + i);
        }
        write(oldDir.resolve("WEB-INF/classes/A.class"), "v1");
        write(oldDir.resolve("excel/模板.xlsx"), "v1");

        write(newDir.resolve("WEB-INF/classes/A.class"), "v2");
        write(newDir.resolve("excel/模板.xlsx"), "v2");

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(outDir.toString());
        request.setPatchName("trunc");

        int original = properties.getMaxDetailSize();
        properties.setMaxDetailSize(5);
        PatchResult result;
        try {
            result = patchGenerator.generate(request, tempDir.resolve("work-trunc"),
                    (phase, current, total, message) -> { });
        } finally {
            properties.setMaxDetailSize(original);
        }

        assertThat(result.getModifiedCount()).isEqualTo(2);
        assertThat(result.getDeletedCount()).isEqualTo(30);
        // 名额只有 5：两条「修改」必须全部留下，删除项只填满剩下的 3 条
        assertThat(result.getChanges()).hasSize(5);
        assertThat(result.isDetailTruncated()).isTrue();
        assertThat(result.getDetailDeletedOmitted()).isEqualTo(27);
        long keptModified = result.getChanges().stream()
                .filter(c -> c.getType() == ChangeType.MODIFIED).count();
        assertThat(keptModified).isEqualTo(2);
        assertThat(result.getChanges().get(0).getPath()).isEqualTo("WEB-INF/classes/A.class");
        assertThat(result.getChanges().get(1).getPath()).isEqualTo("excel/模板.xlsx");
    }

    @Test
    void shouldUseOldFolderNameAsDefaultPatchName() throws IOException {
        Path oldDir = tempDir.resolve("order-webapp");
        Path newDir = tempDir.resolve("new-build");
        write(oldDir.resolve("WEB-INF/classes/A.class"), "v1");
        write(newDir.resolve("WEB-INF/classes/A.class"), "v2");
        Files.createDirectories(tempDir.resolve("default-out"));

        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(tempDir.resolve("default-out").toString());

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work5"),
                (phase, current, total, message) -> { });

        assertThat(result.getPatchDir()).contains("order-webapp-patch-");
        assertThat(result.getZipFile()).contains("order-webapp-patch-");
    }

    @Test
    void shouldIgnoreClassFilesDiffOnlyInCompileNoise() throws IOException {
        boolean originalSwitch = settingsService.isIgnoreClassCompileNoise();
        try {
            Path oldDir = tempDir.resolve("cls-old");
            Path newDir = tempDir.resolve("cls-new");
            Files.createDirectories(tempDir.resolve("cls-out-off"));
            Files.createDirectories(tempDir.resolve("cls-out-on"));

            // 只差 @lombok.Generated（CLASS 保留注解，运行时不可见）→ 属于编译噪音
            writeRaw(oldDir.resolve("WEB-INF/classes/com/demo/NoiseOnly.class"),
                    classBytes(false, "hello"));
            writeRaw(newDir.resolve("WEB-INF/classes/com/demo/NoiseOnly.class"),
                    classBytes(true, "hello"));
            // 字符串常量真的变了 → 必须算修改，即使开了开关
            writeRaw(oldDir.resolve("WEB-INF/classes/com/demo/RealChange.class"),
                    classBytes(true, "hello"));
            writeRaw(newDir.resolve("WEB-INF/classes/com/demo/RealChange.class"),
                    classBytes(true, "hello v2"));

            // 开关关闭（默认）：两个都算修改
            settingsService.updateSettings(null, null, false, null, null);
            PatchResult off = patchGenerator.generate(requestOf(newDir, oldDir, tempDir.resolve("cls-out-off")),
                    tempDir.resolve("work10"), (phase, current, total, message) -> { });
            assertThat(off.getModifiedCount()).isEqualTo(2);
            assertThat(off.getClassNoiseIgnoredCount()).isZero();

            // 开关打开：只剩真正改了常量那个，另一个按未变化忽略
            settingsService.updateSettings(null, null, true, null, null);
            PatchResult on = patchGenerator.generate(requestOf(newDir, oldDir, tempDir.resolve("cls-out-on")),
                    tempDir.resolve("work11"), (phase, current, total, message) -> { });
            assertThat(on.getModifiedCount()).isEqualTo(1);
            assertThat(on.getClassNoiseIgnoredCount()).isEqualTo(1);
            assertThat(on.getChanges()).extracting(FileChange::getPath)
                    .containsExactly("WEB-INF/classes/com/demo/RealChange.class");
            // 被忽略的文件要能逐条查出来（页面上和补丁清单里都列名字，不能只报个数）
            assertThat(on.getIgnoredFiles()).extracting(IgnoredFile::getPath)
                    .containsExactly("WEB-INF/classes/com/demo/NoiseOnly.class");
            assertThat(on.getIgnoredFiles().get(0).isClassNoise()).isTrue();
            if (on.getManifestFile() != null) {
                String manifest = new String(Files.readAllBytes(Paths.get(on.getManifestFile())),
                        StandardCharsets.UTF_8);
                assertThat(manifest).contains("[已忽略] WEB-INF/classes/com/demo/NoiseOnly.class");
            }
            assertThat(Paths.get(on.getPatchDir())
                    .resolve("WEB-INF/classes/com/demo/NoiseOnly.class")).doesNotExist();
            assertThat(Paths.get(on.getPatchDir())
                    .resolve("WEB-INF/classes/com/demo/RealChange.class")).exists();
        } finally {
            settingsService.updateSettings(null, null, originalSwitch, null, null);
        }
    }

    @Test
    void shouldIgnoreClassNoiseEvenWhenSizesAreEqual() throws IOException {
        // lambda 序号只差一位数字：字节不同、大小完全相同，也要走 class 结构比对
        boolean originalSwitch = settingsService.isIgnoreClassCompileNoise();
        try {
            Path oldDir = tempDir.resolve("same-old");
            Path newDir = tempDir.resolve("same-new");
            Files.createDirectories(tempDir.resolve("same-out"));
            Path oldClass = oldDir.resolve("WEB-INF/classes/com/demo/Lambda.class");
            Path newClass = newDir.resolve("WEB-INF/classes/com/demo/Lambda.class");
            writeRaw(oldClass, classBytesWithLambdaName("lambda$run$7"));
            writeRaw(newClass, classBytesWithLambdaName("lambda$run$1"));
            assertThat(Files.size(oldClass)).isEqualTo(Files.size(newClass));
            assertThat(Files.readAllBytes(oldClass)).isNotEqualTo(Files.readAllBytes(newClass));

            settingsService.updateSettings(null, null, true, null, null);
            PatchResult result = patchGenerator.generate(requestOf(newDir, oldDir, tempDir.resolve("same-out")),
                    tempDir.resolve("work12"), (phase, current, total, message) -> { });

            assertThat(result.getModifiedCount()).isZero();
            assertThat(result.getClassNoiseIgnoredCount()).isEqualTo(1);
            assertThat(result.getChanges()).isEmpty();
        } finally {
            settingsService.updateSettings(null, null, originalSwitch, null, null);
        }
    }

    @Test
    void shouldOnlyCompareWithoutWritingFilesWhenWritePatchIsFalse() throws IOException {
        Path oldDir = tempDir.resolve("preview-old");
        Path newDir = tempDir.resolve("preview-new");
        Path outDir = tempDir.resolve("preview-out");
        Files.createDirectories(outDir);

        write(oldDir.resolve("WEB-INF/classes/com/demo/A.txt"), "old-a");
        write(newDir.resolve("WEB-INF/classes/com/demo/A.txt"), "new-a");
        write(newDir.resolve("WEB-INF/classes/com/demo/B.txt"), "brand-new-b");

        PatchRequest request = requestOf(newDir, oldDir, outDir);
        request.setWritePatch(false);

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-preview"),
                (phase, current, total, message) -> { });

        assertThat(result.isPreview()).isTrue();
        assertThat(result.getPatchDir()).isNull();
        assertThat(result.getZipFile()).isNull();
        assertThat(result.getPatchFileCount()).isEqualTo(2);
        assertThat(result.getAddedCount()).isEqualTo(1);
        assertThat(result.getModifiedCount()).isEqualTo(1);
        // 只比对不落盘：输出目录里不该出现任何东西
        try (java.util.stream.Stream<Path> list = Files.list(outDir)) {
            assertThat(list.count()).isZero();
        }
    }

    @Test
    void shouldApplyManualExclusionsAndKeepReIncludedFile() throws IOException {
        Path oldDir = tempDir.resolve("manual-old");
        Path newDir = tempDir.resolve("manual-new");
        Path outDir = tempDir.resolve("manual-out");
        Files.createDirectories(outDir);

        write(oldDir.resolve("WEB-INF/classes/com/demo/A.txt"), "old-a");
        write(oldDir.resolve("WEB-INF/classes/com/demo/B.txt"), "old-b");
        write(newDir.resolve("WEB-INF/classes/com/demo/A.txt"), "new-a");
        write(newDir.resolve("WEB-INF/classes/com/demo/B.txt"), "new-b");
        write(newDir.resolve("WEB-INF/config/app.properties"), "p1");
        write(newDir.resolve("WEB-INF/config/keep.txt"), "k1");

        List<String> originalExcluded = new ArrayList<String>(settingsService.getExcludedExtensions());
        settingsService.updateSettings(null, null, null, null, null, new ArrayList<String>());
        try {
            PatchRequest request = requestOf(newDir, oldDir, outDir);
            // 排除单个文件 B.txt + 排除整个 WEB-INF/config/，但把里面的 keep.txt 单独加回来
            request.setExcludedPaths(new ArrayList<String>(java.util.Arrays.asList(
                    "WEB-INF/classes/com/demo/B.txt", "WEB-INF/config/")));
            request.setIncludedPaths(new ArrayList<String>(
                    java.util.Arrays.asList("WEB-INF/config/keep.txt")));

            PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-manual"),
                    (phase, current, total, message) -> { });

            assertThat(result.getAddedCount()).isEqualTo(1);      // keep.txt
            assertThat(result.getModifiedCount()).isEqualTo(1);    // A.txt
            assertThat(result.getManualExcludedCount()).isEqualTo(2); // B.txt + app.properties
            assertThat(result.getPatchFileCount()).isEqualTo(2);

            Map<String, ChangeType> types = new TreeMap<String, ChangeType>();
            Map<String, String> reasons = new TreeMap<String, String>();
            for (FileChange change : result.getChanges()) {
                types.put(change.getPath(), change.getType());
                reasons.put(change.getPath(), change.getExcludeReason());
            }
            assertThat(types)
                    .containsEntry("WEB-INF/classes/com/demo/A.txt", ChangeType.MODIFIED)
                    .containsEntry("WEB-INF/classes/com/demo/B.txt", ChangeType.EXCLUDED)
                    .containsEntry("WEB-INF/config/app.properties", ChangeType.EXCLUDED)
                    .containsEntry("WEB-INF/config/keep.txt", ChangeType.ADDED);
            assertThat(reasons.get("WEB-INF/classes/com/demo/B.txt")).isEqualTo("manual");
            assertThat(reasons.get("WEB-INF/config/app.properties")).isEqualTo("manual");

            // 排掉的文件确实没写进补丁目录
            Path patchDir = Paths.get(result.getPatchDir());
            assertThat(patchDir.resolve("WEB-INF/classes/com/demo/B.txt")).doesNotExist();
            assertThat(patchDir.resolve("WEB-INF/config/app.properties")).doesNotExist();
            assertThat(patchDir.resolve("WEB-INF/config/keep.txt")).exists();
            assertThat(patchDir.resolve("WEB-INF/classes/com/demo/A.txt")).exists();
        } finally {
            settingsService.updateSettings(null, null, null, null, null, originalExcluded);
        }
    }

    @Test
    void shouldNotBlockPreviewWhenPatchFileLimitExceeded() throws IOException {
        int original = properties.getDefaultMaxPatchFiles();
        try {
            Path oldDir = tempDir.resolve("limit-old");
            Path newDir = tempDir.resolve("limit-new");
            Path outDir = tempDir.resolve("limit-out");
            Files.createDirectories(outDir);
            write(oldDir.resolve("WEB-INF/a.txt"), "a1");
            write(oldDir.resolve("WEB-INF/b.txt"), "b1");
            write(newDir.resolve("WEB-INF/a.txt"), "a2");
            write(newDir.resolve("WEB-INF/b.txt"), "b2");
            properties.setDefaultMaxPatchFiles(1);

            // 预览阶段不拦：先让用户看到全部差异，再让他排除
            PatchRequest preview = requestOf(newDir, oldDir, outDir);
            preview.setWritePatch(false);
            PatchResult previewResult = patchGenerator.generate(preview, tempDir.resolve("work-limit-p"),
                    (phase, current, total, message) -> { });
            assertThat(previewResult.isPreview()).isTrue();
            assertThat(previewResult.isLimitExceeded()).isTrue();
            assertThat(previewResult.getPatchFileCount()).isEqualTo(2);

            // 真正生成时才拦
            PatchRequest write = requestOf(newDir, oldDir, outDir);
            assertThatThrownBy(() -> patchGenerator.generate(write, tempDir.resolve("work-limit-w"),
                    (phase, current, total, message) -> { }))
                    .isInstanceOf(PatchLimitExceededException.class);
        } finally {
            properties.setDefaultMaxPatchFiles(original);
        }
    }

    @Test
    void shouldRestoreConfigExcludedFileThroughIncludedPaths() throws IOException {
        List<String> originalExcluded = new ArrayList<String>(settingsService.getExcludedExtensions());
        settingsService.updateSettings(null, null, null, null, null,
                new ArrayList<String>(java.util.Arrays.asList("properties")));
        try {
            Path oldDir = tempDir.resolve("restore-old");
            Path newDir = tempDir.resolve("restore-new");
            Path outDir = tempDir.resolve("restore-out");
            Files.createDirectories(outDir);
            write(oldDir.resolve("WEB-INF/classes/a.properties"), "a1");
            write(oldDir.resolve("WEB-INF/classes/b.properties"), "b1");
            write(newDir.resolve("WEB-INF/classes/a.properties"), "a2");
            write(newDir.resolve("WEB-INF/classes/b.properties"), "b2");

            // 两个配置文件都被后缀排除；页面把 a.properties 放回（要这次跟着发布），b.properties 保持排除
            PatchRequest request = requestOf(newDir, oldDir, outDir);
            request.setIncludedPaths(new ArrayList<String>(
                    java.util.Arrays.asList("WEB-INF/classes/a.properties")));

            PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-restore"),
                    (phase, current, total, message) -> { });

            Map<String, ChangeType> types = new TreeMap<String, ChangeType>();
            for (FileChange change : result.getChanges()) {
                types.put(change.getPath(), change.getType());
            }
            assertThat(types)
                    .containsEntry("WEB-INF/classes/a.properties", ChangeType.MODIFIED)
                    .containsEntry("WEB-INF/classes/b.properties", ChangeType.EXCLUDED);
            assertThat(result.getModifiedCount()).isEqualTo(1);
            assertThat(result.getExcludedCount()).isEqualTo(1);
            assertThat(result.getPatchFileCount()).isEqualTo(1);

            Path patchDir = Paths.get(result.getPatchDir());
            assertThat(patchDir.resolve("WEB-INF/classes/a.properties")).exists();
            assertThat(patchDir.resolve("WEB-INF/classes/b.properties")).doesNotExist();
        } finally {
            settingsService.updateSettings(null, null, null, null, null, originalExcluded);
        }
    }

    @Test
    void shouldNotCreateEmptyDirectoryWhenWholeDirExcluded() throws IOException {
        Path oldDir = tempDir.resolve("emptydir-old");
        Path newDir = tempDir.resolve("emptydir-new");
        Path outDir = tempDir.resolve("emptydir-out");
        Files.createDirectories(outDir);
        write(oldDir.resolve("WEB-INF/lib/a.jar"), "a1");
        write(newDir.resolve("WEB-INF/lib/a.jar"), "a2");
        write(newDir.resolve("index.html"), "x");

        // 把 WEB-INF/lib/ 整个目录排掉：补丁里只剩 index.html，不该留下一个空的 WEB-INF/lib
        PatchRequest request = requestOf(newDir, oldDir, outDir);
        request.setExcludedPaths(new ArrayList<String>(java.util.Arrays.asList("WEB-INF/lib/")));

        PatchResult result = patchGenerator.generate(request, tempDir.resolve("work-emptydir"),
                (phase, current, total, message) -> { });

        assertThat(result.getPatchFileCount()).isEqualTo(1);
        assertThat(result.getManualExcludedCount()).isEqualTo(1);

        Path patchDir = Paths.get(result.getPatchDir());
        assertThat(patchDir.resolve("index.html")).exists();
        assertThat(patchDir.resolve("WEB-INF")).doesNotExist();
        assertNoEmptyDirectories(patchDir);

        // zip 里同样没有空目录对应的条目
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(result.getZipFile())) {
            List<String> names = new ArrayList<String>();
            zip.stream().forEach(entry -> names.add(entry.getName()));
            assertThat(names).contains("index.html");
            assertThat(names).noneMatch(name -> name.startsWith("WEB-INF/"));
        }
    }

    private void assertNoEmptyDirectories(Path root) throws IOException {
        try (java.util.stream.Stream<Path> dirs = Files.walk(root)) {
            for (Path dir : (Iterable<Path>) dirs.filter(Files::isDirectory)::iterator) {
                if (dir.equals(root)) {
                    continue;
                }
                try (java.util.stream.Stream<Path> children = Files.list(dir)) {
                    assertThat(children.findAny().isPresent())
                            .as("空目录不该留在补丁里: " + root.relativize(dir))
                            .isTrue();
                }
            }
        }
    }

    private PatchRequest requestOf(Path newDir, Path oldDir, Path outDir) {
        PatchRequest request = new PatchRequest();
        request.setNewPath(newDir.toString());
        request.setOldPath(oldDir.toString());
        request.setOutputDir(outDir.toString());
        request.setPatchName("cls");
        return request;
    }

    /**
     * 造一个最小的 .class：一个常量字段 + 一个返回常量的静态方法。
     *
     * @param withGeneratedMarker 是否给字段加 {@code @lombok.Generated}（CLASS 保留注解）
     * @param text                字符串常量的内容
     */
    private byte[] classBytes(boolean withGeneratedMarker, String text) {
        org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(0);
        writer.visit(org.objectweb.asm.Opcodes.V1_8,
                org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_SUPER,
                "com/demo/Demo", null, "java/lang/Object", null);
        org.objectweb.asm.FieldVisitor field = writer.visitField(
                org.objectweb.asm.Opcodes.ACC_PRIVATE | org.objectweb.asm.Opcodes.ACC_STATIC | org.objectweb.asm.Opcodes.ACC_FINAL,
                "TEXT", "Ljava/lang/String;", null, text);
        if (withGeneratedMarker) {
            field.visitAnnotation("Llombok/Generated;", false);
        }
        field.visitEnd();
        org.objectweb.asm.MethodVisitor method = writer.visitMethod(
                org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_STATIC,
                "get", "()Ljava/lang/String;", null, null);
        method.visitCode();
        method.visitLdcInsn(text);
        method.visitInsn(org.objectweb.asm.Opcodes.ARETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** 造一个带合成 lambda 方法的 .class：合成方法名里的序号可以不同（长度保持不变） */
    private byte[] classBytesWithLambdaName(String lambdaName) {
        org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(
                org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
        writer.visit(org.objectweb.asm.Opcodes.V1_8,
                org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_SUPER,
                "com/demo/Lambda", null, "java/lang/Object", null);
        org.objectweb.asm.MethodVisitor lambda = writer.visitMethod(
                org.objectweb.asm.Opcodes.ACC_PRIVATE | org.objectweb.asm.Opcodes.ACC_STATIC
                        | org.objectweb.asm.Opcodes.ACC_SYNTHETIC,
                lambdaName, "()V", null, null);
        lambda.visitCode();
        lambda.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        lambda.visitMaxs(0, 0);
        lambda.visitEnd();
        org.objectweb.asm.MethodVisitor run = writer.visitMethod(
                org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_STATIC,
                "run", "()V", null, null);
        run.visitCode();
        run.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESTATIC, "com/demo/Lambda", lambdaName, "()V", false);
        run.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        run.visitMaxs(0, 0);
        run.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    private void writeRaw(Path file, byte[] content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, content);
    }

    private String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private void createWar(Path war, Map<String, String> entries) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(war))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(entry.getKey()));
                zos.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
    }

    private List<String> listZipEntries(Path zip) throws IOException {
        List<String> names = new ArrayList<String>();
        try (java.util.zip.ZipFile zipFile = new java.util.zip.ZipFile(zip.toFile())) {
            java.util.Enumeration<? extends ZipEntry> e = zipFile.entries();
            while (e.hasMoreElements()) {
                names.add(e.nextElement().getName());
            }
        }
        return names;
    }
}
