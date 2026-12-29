package net.transino.diffpatch.service.source;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 压缩包读取：中文目录名可能用 GBK 打包（条目头没有 UTF-8 标志），
 * JDK 的 ZipFile 会直接抛 MALFORMED，这里验证自己的读取器能兼容。
 */
class ZipArchiveTest {

    @Test
    void shouldReadUtf8Archive(@TempDir Path temp) throws Exception {
        Path archive = writeZip(temp.resolve("utf8.zip"), StandardCharsets.UTF_8,
                "WEB-INF/web.xml", "css/样式/app.css", "excel模板/示例表.zip");

        List<String> names = names(archive);
        assertThat(names).containsExactlyInAnyOrder("WEB-INF/web.xml", "css/样式/app.css", "excel模板/示例表.zip");

        byte[] content = ZipArchive.read(archive, "css/样式/app.css", 4 * 1024 * 1024);
        assertThat(new String(content, StandardCharsets.UTF_8)).isEqualTo("content of css/样式/app.css");
    }

    @Test
    void shouldReadGbkArchiveWithoutUtf8Flag(@TempDir Path temp) throws Exception {
        Path archive = writeZip(temp.resolve("gbk.zip"), Charset.forName("GBK"),
                "WEB-INF/web.xml", "全量/CIRS-MYSQL.sql", "excel模板/企业信息模板.zip");

        List<String> names = names(archive);
        assertThat(names).containsExactlyInAnyOrder("WEB-INF/web.xml", "全量/CIRS-MYSQL.sql", "excel模板/企业信息模板.zip");

        Path work = temp.resolve("extract");
        ZipArchive.extract(archive, work);
        Path sql = work.resolve("全量").resolve("CIRS-MYSQL.sql");
        assertThat(Files.exists(sql)).isTrue();
        assertThat(new String(Files.readAllBytes(sql), StandardCharsets.UTF_8))
                .isEqualTo("content of 全量/CIRS-MYSQL.sql");

        byte[] content = ZipArchive.read(archive, "excel模板/企业信息模板.zip", 4 * 1024 * 1024);
        assertThat(new String(content, StandardCharsets.UTF_8))
                .isEqualTo("content of excel模板/企业信息模板.zip");
    }

    @Test
    void shouldListTopLevelNamesForGbkArchive(@TempDir Path temp) throws Exception {
        Path archive = writeZip(temp.resolve("gbk-top.zip"), Charset.forName("GBK"),
                "全量/1.sql", "全量/2.sql", "login.html", "WEB-INF/classes/a.txt");

        List<String> names = names(archive);
        assertThat(names).contains("全量/1.sql");
        // 顶层目录只出现一次（TreeSet 去重由 SourceResolver 负责，这里验证名字能取到）
        assertThat(names.stream().filter(n -> n.startsWith("全量/")).count()).isEqualTo(2);
    }

    @Test
    void shouldRejectMissingEntry(@TempDir Path temp) throws Exception {
        Path archive = writeZip(temp.resolve("utf8-missing.zip"), StandardCharsets.UTF_8, "a.txt");
        try {
            ZipArchive.read(archive, "b.txt", 4 * 1024 * 1024);
            org.junit.jupiter.api.Assertions.fail("应当抛异常");
        } catch (java.io.IOException e) {
            assertThat(e.getMessage()).contains("没有这个文件");
        }
    }

    private List<String> names(Path archive) throws Exception {
        List<String> names = new ArrayList<String>();
        for (ZipArchive.Entry entry : ZipArchive.list(archive)) {
            names.add(entry.getName());
        }
        return names;
    }

    private Path writeZip(Path target, Charset charset, String... entries) throws Exception {
        try (OutputStream out = Files.newOutputStream(target);
             ZipOutputStream zos = new ZipOutputStream(out, charset)) {
            for (String name : entries) {
                zos.putNextEntry(new ZipEntry(name));
                zos.write(("content of " + name).getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return target;
    }
}
