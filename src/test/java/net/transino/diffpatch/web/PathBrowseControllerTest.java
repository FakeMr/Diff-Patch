package net.transino.diffpatch.web;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 页面里的「浏览本机目录」接口：确认默认桌面、目录 / 文件模式、后缀过滤和「已选文件」都对得上。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PathBrowseControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private net.transino.diffpatch.service.DesktopService desktopService;

    private Path root;

    @BeforeEach
    void setUp() throws IOException {
        root = Files.createTempDirectory("dp-browse-");
        Files.createDirectories(root.resolve("webapp"));
        Files.write(root.resolve("new.war"), "war".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("notes.txt"), "txt".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("old.zip"), "zip".getBytes(StandardCharsets.UTF_8));
    }

    @AfterEach
    void tearDown() throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理失败不影响断言
                }
            });
        }
    }

    @Test
    void fileModeShouldOnlyListMatchingArchives() throws Exception {
        String body = browse(get("/api/path/browse")
                .param("path", root.toString())
                .param("mode", "file")
                .param("ext", "war,zip"));
        assertThat(body).contains("\"ok\":true");
        assertThat(body).contains("new.war");
        assertThat(body).contains("old.zip");
        assertThat(body).doesNotContain("notes.txt");
        assertThat(body).contains("webapp");
        assertThat(body).contains("\"fileMode\":true");
    }

    @Test
    void dirModeShouldListOnlyDirectories() throws Exception {
        String body = browse(get("/api/path/browse")
                .param("path", root.toString())
                .param("mode", "dir"));
        assertThat(body).contains("\"ok\":true");
        assertThat(body).contains("webapp");
        assertThat(body).contains("\"files\":[]");
        assertThat(body).doesNotContain("new.war");
    }

    @Test
    void givenFilePathShouldOpenParentAndMarkItPicked() throws Exception {
        Path file = root.resolve("new.war");
        String body = browse(get("/api/path/browse")
                .param("path", file.toString())
                .param("mode", "file"));
        assertThat(body).contains("\"ok\":true");
        assertThat(body).contains("\"picked\":" + "\"" + jsonEscape(file.toString()) + "\"");
        assertThat(body).contains(jsonEscape(root.toString()));
    }

    @Test
    void unknownPathShouldFallBackToExistingParent() throws Exception {
        String missing = root.resolve("not-exists").resolve("deeper").toString();
        String body = browse(get("/api/path/browse")
                .param("path", missing)
                .param("mode", "dir"));
        assertThat(body).contains("\"ok\":true");
        assertThat(body).contains(jsonEscape(root.toString()));
    }

    @Test
    void blankPathShouldOpenDesktopByDefault() throws Exception {
        String body = browse(get("/api/path/browse").param("mode", "dir"));
        assertThat(body).contains("\"ok\":true");
        assertThat(body).contains(jsonEscape(desktopService.defaultStartDirectory().toString()));
        assertThat(body).contains("桌面");
    }

    private String browse(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    /** JSON 里的反斜杠会被转义成两个，断言时按转义后的样子比对 */
    private String jsonEscape(String value) {
        return value.replace("\\", "\\\\");
    }
}
