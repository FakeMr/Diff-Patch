package net.transino.diffpatch.config;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 设置项的默认值来自 application.yml（不再写死），页面能改的项改完落盘。
 *
 * <p>最大补丁文件数量、视为文本的文件后缀是例外：它们只认 application.yml，
 * 页面不提供修改入口，也不会写进 settings.json。</p>
 */
@SpringBootTest(properties = {
        "diff-patch.settings-file=target/test-config-settings.json",
        "diff-patch.default-max-patch-files=5"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SettingsServiceTest {

    @Autowired
    private SettingsService settingsService;

    @Autowired
    private DiffPatchProperties properties;

    @Test
    @Order(1)
    void defaultValuesComeFromConfiguration() throws Exception {
        Files.deleteIfExists(settingsService.getSettingsFile());

        assertThat(properties.getDefaultMaxPatchFiles()).isEqualTo(5);
        assertThat(settingsService.getDefaultMaxPatchFiles()).isEqualTo(5);
        // 没有保存过设置时，各项都用配置里的默认值
        assertThat(settingsService.getMaxPatchFiles()).isEqualTo(5);
        assertThat(settingsService.isIgnoreLineEndings()).isTrue();
        assertThat(settingsService.isManifestEnabled()).isTrue();
        // 文本后缀只认 application.yml，页面只展示
        assertThat(settingsService.getTextExtensions())
                .isNotEmpty()
                .contains("html", "css", "setting");
        // 「忽略 class 编译差异」「忽略字符串拼接写法差异」默认关闭，保守：class 严格逐字节比
        assertThat(settingsService.isDefaultIgnoreClassCompileNoise()).isFalse();
        assertThat(settingsService.isIgnoreClassCompileNoise()).isFalse();
        assertThat(settingsService.isDefaultIgnoreConcatCompileNoise()).isFalse();
        assertThat(settingsService.isIgnoreConcatCompileNoise()).isFalse();
    }

    @Test
    @Order(2)
    void maxPatchFilesAndTextExtensionsAreOnlyReadFromConfiguration() throws Exception {
        // 配置文件改多少就是多少，不经过任何页面保存值、也没有 1 ~ N 的上限校验
        properties.setDefaultMaxPatchFiles(8);
        assertThat(settingsService.getMaxPatchFiles()).isEqualTo(8);

        settingsService.updateSettings(null, null, null, null, "browser");
        assertThat(settingsService.getMaxPatchFiles()).isEqualTo(8);

        // 文本后缀同样只认 yml：页面保存不会改动它
        properties.setTextExtensions(java.util.Arrays.asList("html", "csv"));
        assertThat(settingsService.getTextExtensions()).containsExactly("html", "csv");

        // settings.json 里不出现最大补丁文件数量、也不出现文本后缀
        String json = new String(Files.readAllBytes(settingsService.getSettingsFile()), "UTF-8");
        assertThat(json).doesNotContain("maxPatchFiles").doesNotContain("textExtensions");

        properties.setDefaultMaxPatchFiles(5);
        properties.setTextExtensions(new java.util.ArrayList<String>());
        assertThat(settingsService.getMaxPatchFiles()).isEqualTo(5);
    }

    @Test
    @Order(3)
    void switchesCanBeSaved() throws Exception {
        settingsService.updateSettings(false, false, null, null, null);

        assertThat(settingsService.isIgnoreLineEndings()).isFalse();
        assertThat(settingsService.isManifestEnabled()).isFalse();

        String json = new String(Files.readAllBytes(settingsService.getSettingsFile()), "UTF-8");
        assertThat(json).contains("\"ignoreLineEndings\":false")
                .contains("\"manifestEnabled\":false");

        settingsService.updateSettings(true, true, null, null, null);
        assertThat(settingsService.isIgnoreLineEndings()).isTrue();
        assertThat(settingsService.isManifestEnabled()).isTrue();

        // 忽略 class 编译差异、忽略字符串拼接写法差异都可以保存、可以落盘
        settingsService.updateSettings(null, null, true, true, null);
        assertThat(settingsService.isIgnoreClassCompileNoise()).isTrue();
        assertThat(settingsService.isIgnoreConcatCompileNoise()).isTrue();
        String saved = new String(Files.readAllBytes(settingsService.getSettingsFile()), "UTF-8");
        assertThat(saved).contains("\"ignoreClassCompileNoise\":true")
                .contains("\"ignoreConcatCompileNoise\":true");
        assertThat(settingsService.getPickerMode()).isEqualTo("browser");
        // 改回默认，避免影响其它测试类
        settingsService.updateSettings(null, null, false, false, "local");
    }
}
