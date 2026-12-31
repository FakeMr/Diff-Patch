package net.transino.diffpatch.service;

import net.transino.diffpatch.domain.PublishReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 补丁发布服务：清单校验 + 覆盖 / 新增 / 删除部署。
 */
class PatchPublishServiceTest {

    private final PatchPublishService service = new PatchPublishService();

    @TempDir
    Path temp;

    @Test
    void deployMatchesManifest_replacesAddsAndDeletes() throws IOException {
        Path patch = buildPatch();
        Path target = buildTarget();

        PublishReport validated = service.validate(patch.toString(), target.toString());
        assertThat(validated.isOk()).isTrue();
        assertThat(validated.isUpToDate()).isFalse();
        assertThat(validated.getMissingInPackage()).isEmpty();
        assertThat(validated.getExtraInPackage()).isEmpty();
        assertThat(validated.getSizeMismatch()).isEmpty();

        PublishReport report = service.deploy(patch.toString(), target.toString());

        assertThat(report.isOk()).isTrue();
        assertThat(report.getAddedCount()).isEqualTo(1);
        assertThat(report.getReplacedCount()).isEqualTo(2);
        assertThat(report.getDeletedCount()).isEqualTo(1);
        assertThat(report.getAbsentCount()).isZero();

        // 新增：目标原本没有
        assertThat(Files.exists(target.resolve("WEB-INF/lib/new.jar"))).isTrue();
        // 替换：内容已是新补丁里的 100 字节
        assertThat(Files.size(target.resolve("WEB-INF/classes/Updated.class"))).isEqualTo(100);
        // 删除：清单要求删的旧类已不在目标目录
        assertThat(Files.exists(target.resolve("WEB-INF/classes/Old.class"))).isFalse();
        // 版本变化：旧 jar 清掉、新 jar 落地
        assertThat(Files.exists(target.resolve("WEB-INF/lib/demo-1.0.0.jar"))).isFalse();
        assertThat(Files.exists(target.resolve("WEB-INF/lib/demo-2.0.0.jar"))).isTrue();
        // 清单没提到的文件保持不动
        assertThat(Files.exists(target.resolve("WEB-INF/keep.properties"))).isTrue();
    }

    @Test
    void deployWhenTargetAlreadyLatest_skipsPublish() throws IOException {
        Path patch = buildPatch();
        Path target = buildLatestTarget();

        PublishReport validated = service.validate(patch.toString(), target.toString());
        assertThat(validated.isOk()).isTrue();
        assertThat(validated.isUpToDate()).isTrue();
        assertThat(validated.getMessage()).contains("已是最新");

        PublishReport report = service.deploy(patch.toString(), target.toString());
        assertThat(report.isOk()).isTrue();
        assertThat(report.isUpToDate()).isTrue();
        assertThat(report.getAddedCount()).isZero();
        assertThat(report.getReplacedCount()).isZero();
        assertThat(report.getDeletedCount()).isZero();

        // 目标目录保持现状：新内容已在、旧 jar 已清、旧类已不存在
        assertThat(Files.size(target.resolve("WEB-INF/lib/new.jar"))).isEqualTo(50);
        assertThat(Files.size(target.resolve("WEB-INF/classes/Updated.class"))).isEqualTo(100);
        assertThat(Files.exists(target.resolve("WEB-INF/lib/demo-1.0.0.jar"))).isFalse();
        assertThat(Files.exists(target.resolve("WEB-INF/classes/Old.class"))).isFalse();
    }

    @Test
    void deployWithExtraPackageFile_doesNotPublish() throws IOException {
        Path patch = buildPatch();
        // 包里多塞一个清单没列的文件
        Files.write(patch.resolve("WEB-INF/lib/secret.jar"), new byte[20]);
        Path target = buildTarget();

        PublishReport report = service.deploy(patch.toString(), target.toString());

        assertThat(report.isOk()).isFalse();
        assertThat(report.getExtraInPackage()).hasSize(1);
        // 不一致：不能动目标目录，删除项还在
        assertThat(Files.exists(target.resolve("WEB-INF/classes/Old.class"))).isTrue();
        assertThat(Files.exists(target.resolve("WEB-INF/lib/new.jar"))).isFalse();
    }

    @Test
    void deployWithMissingManifestEntry_doesNotPublish() throws IOException {
        Path patch = buildPatch();
        // 把清单里列的新文件从包里删掉
        Files.delete(patch.resolve("WEB-INF/lib/new.jar"));
        Path target = buildTarget();

        PublishReport report = service.deploy(patch.toString(), target.toString());

        assertThat(report.isOk()).isFalse();
        assertThat(report.getMissingInPackage()).hasSize(1);
        assertThat(Files.exists(target.resolve("WEB-INF/classes/Old.class"))).isTrue();
    }

    @Test
    void deployWithoutManifest_failsAndDoesNotTouchTarget() throws IOException {
        Path patch = temp.resolve("patch");
        Files.createDirectories(patch.resolve("WEB-INF/classes"));
        Files.write(patch.resolve("WEB-INF/classes/A.class"), new byte[10]);
        Path target = buildTarget();

        PublishReport report = service.deploy(patch.toString(), target.toString());

        assertThat(report.isOk()).isFalse();
        assertThat(report.getMessage()).contains("patch-manifest.txt");
        assertThat(Files.exists(target.resolve("WEB-INF/classes/Old.class"))).isTrue();
    }

    @Test
    void deployWithUnsafeManifestPath_doesNotPublish() throws IOException {
        Path patch = buildPatch();
        String manifest = new String(Files.readAllBytes(patch.resolve("patch-manifest.txt")), StandardCharsets.UTF_8);
        // 清单被人工改成想跳出目标目录的路径
        Files.write(patch.resolve("patch-manifest.txt"), manifest
                .replace("[新增] WEB-INF/lib/new.jar  (50 bytes)",
                        "[新增] ../outside/evil.txt  (50 bytes)")
                .getBytes(StandardCharsets.UTF_8));
        Path target = buildTarget();

        PublishReport report = service.deploy(patch.toString(), target.toString());

        assertThat(report.isOk()).isFalse();
        assertThat(report.getInvalidPaths()).hasSize(1);
        assertThat(report.getInvalidPaths().get(0)).contains("不能跳出目标目录");
        assertThat(Files.exists(target.getParent().resolve("outside/evil.txt"))).isFalse();
        assertThat(Files.exists(target.resolve("WEB-INF/classes/Old.class"))).isTrue();
    }

    // ------------------------------------------------------------------ 构造测试数据

    private Path buildPatch() throws IOException {
        Path root = temp.resolve("patch");
        Files.createDirectories(root.resolve("WEB-INF/classes"));
        Files.createDirectories(root.resolve("WEB-INF/lib"));
        writeBytes(root.resolve("WEB-INF/classes/Updated.class"), 100);
        writeBytes(root.resolve("WEB-INF/lib/new.jar"), 50);
        writeBytes(root.resolve("WEB-INF/lib/demo-2.0.0.jar"), 200);

        String manifest = "补丁清单\n"
                + "生成时间: 2026-12-31 10:00:00\n"
                + "新版本来源: new\n"
                + "旧版本来源: old\n"
                + "新增: 1 个，修改: 1 个，版本变化: 1 个（其中升级 1 个 / 降级 0 个）\n"
                + "已删除: 1 个\n\n"
                + "== 新增 / 修改 / 版本变化 ==\n"
                + "[新增] WEB-INF/lib/new.jar  (50 bytes)\n"
                + "[修改] WEB-INF/classes/Updated.class  (100 bytes)\n"
                + "[版本变化] WEB-INF/lib/demo-2.0.0.jar  (200 bytes)  ← WEB-INF/lib/demo-1.0.0.jar (150 bytes)  （1.0.0 → 2.0.0，升级）\n\n"
                + "== 旧版本中存在、新版本已删除（需人工确认是否清理） ==\n"
                + "[删除] WEB-INF/classes/Old.class  (120 bytes)\n";
        Files.write(root.resolve("patch-manifest.txt"), manifest.getBytes(StandardCharsets.UTF_8));
        return root;
    }

    private Path buildTarget() throws IOException {
        Path root = temp.resolve("target");
        Files.createDirectories(root.resolve("WEB-INF/classes"));
        Files.createDirectories(root.resolve("WEB-INF/lib"));
        writeBytes(root.resolve("WEB-INF/classes/Updated.class"), 90);
        writeBytes(root.resolve("WEB-INF/classes/Old.class"), 120);
        writeBytes(root.resolve("WEB-INF/lib/demo-1.0.0.jar"), 150);
        writeBytes(root.resolve("WEB-INF/keep.properties"), 10);
        return root;
    }

    private Path buildLatestTarget() throws IOException {
        Path root = temp.resolve("target-latest");
        Files.createDirectories(root.resolve("WEB-INF/classes"));
        Files.createDirectories(root.resolve("WEB-INF/lib"));
        // 与补丁包内容一致：新增文件已在、修改文件已是新内容、版本变化新 jar 已落地、旧 jar 已清
        writeBytes(root.resolve("WEB-INF/lib/new.jar"), 50);
        writeBytes(root.resolve("WEB-INF/classes/Updated.class"), 100);
        writeBytes(root.resolve("WEB-INF/lib/demo-2.0.0.jar"), 200);
        return root;
    }

    private static void writeBytes(Path file, int size) throws IOException {
        Files.write(file, new byte[size]);
    }
}
