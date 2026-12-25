package net.transino.diffpatch.service;

import net.transino.diffpatch.config.DiffPatchProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 浏览器上传落盘的路径还原规则：不能出现根目录重复嵌套。
 */
class UploadStorageServiceTest {

    @TempDir
    Path tempDir;

    private UploadStorageService service() {
        DiffPatchProperties properties = new DiffPatchProperties();
        properties.setUploadDir(tempDir.toString());
        return new UploadStorageService(properties);
    }

    @Test
    void shouldRestoreFolderStructureWithoutNestingRootTwice() throws Exception {
        UploadStorageService service = service();
        Path batch = service.newBatchDir();
        Path root = service.folderRootOf(batch, "webapp/WEB-INF/web.xml");

        assertThat(root.getFileName().toString()).isEqualTo("webapp");

        service.storeFolderFile("webapp/WEB-INF/web.xml",
                new MockMultipartFile("files", "web.xml", null, "x".getBytes()), root);
        service.storeFolderFile("webapp/static/index.html",
                new MockMultipartFile("files", "index.html", null, "y".getBytes()), root);

        assertThat(root.resolve("WEB-INF/web.xml")).exists();
        assertThat(root.resolve("static/index.html")).exists();
        assertThat(Files.notExists(root.resolve("webapp"))).isTrue();
    }

    @Test
    void shouldFallbackToUploadDirWhenOnlySingleFile() throws Exception {
        UploadStorageService service = service();
        Path batch = service.newBatchDir();
        Path root = service.folderRootOf(batch, "only.txt");

        assertThat(root.getFileName().toString()).isEqualTo("upload");
        service.storeFolderFile("only.txt",
                new MockMultipartFile("files", "only.txt", null, "z".getBytes()), root);
        assertThat(root.resolve("only.txt")).exists();
    }

    @Test
    void shouldCleanRelativePathAndKeepArchiveName() throws Exception {
        UploadStorageService service = service();
        Path batch = service.newBatchDir();
        Path root = service.folderRootOf(batch, "C:\\webapp\\../conf/app.yml");

        service.storeFolderFile("C:\\webapp\\../conf/app.yml",
                new MockMultipartFile("files", "app.yml", null, "k".getBytes()), root);
        // .. 段被丢弃，文件落在 root/conf/app.yml
        assertThat(root.resolve("conf/app.yml")).exists();

        Path archive = service.storeArchive("../../demo-app-v2.war",
                new MockMultipartFile("files", "demo-app-v2.war", null, "w".getBytes()));
        assertThat(archive.getFileName().toString()).isEqualTo("demo-app-v2.war");
        assertThat(archive.startsWith(tempDir)).isTrue();
    }
}
