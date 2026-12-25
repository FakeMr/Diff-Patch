package net.transino.diffpatch.config;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 设置项的默认值来自 application.yml（不再写死），页面能改的项改完落盘。
 *
 * <p>最大补丁文件数量是例外：它只认 application.yml，页面不提供修改入口，也不会写进 settings.json。</p>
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
        // 文本后缀的默认列表来自 application.yml
        assertThat(settingsService.getDefaultTextExtensions()).isNotEmpty();
        assertThat(settingsService.getTextExtensions())
                .isEqualTo(settingsService.getDefaultTextExtensions())
                .contains("html", "css", "setting");
        // 「忽略 class 编译差异」默认关闭，保守：class 严格逐字节比
        assertThat(settingsService.isDefaultIgnoreClassCompileNoise()).isFalse();
        assertThat(settingsService.isIgnoreClassCompileNoise()).isFalse();
    }

    @Test
    @Order(2)
    void maxPatchFilesIsOnlyReadFromConfiguration() throws Exception {
        // 配置文件改多少就是多少，不经过任何页面保存值、也没有 1 ~ N 的上限校验
        properties.setDefaultMaxPatchFiles(8);
        assertThat(settingsService.getMaxPatchFiles()).isEqualTo(8);

        settingsService.updateSettings(null, null, null, null, "browser");
        assertThat(settingsService.getMaxPatchFiles()).isEqualTo(8);

        // settings.json 里不再出现最大补丁文件数量
        String json = new String(Files.readAllBytes(settingsService.getSettingsFile()), "UTF-8");
        assertThat(json).doesNotContain("maxPatchFiles");

        properties.setDefaultMaxPatchFiles(5);
        assertThat(settingsService.getMaxPatchFiles()).isEqualTo(5);
    }

    @Test
    @Order(3)
    void switchesAndTextExtensionsCanBeSaved() throws Exception {
        settingsService.updateSettings(false, false, Arrays.asList("HTML", ".css", "css", " setting "), null, null);

        assertThat(settingsService.isIgnoreLineEndings()).isFalse();
        assertThat(settingsService.isManifestEnabled()).isFalse();
        // 去点号、去空格、转小写、去重
        assertThat(settingsService.getTextExtensions()).containsExactly("html", "css", "setting");

        String json = new String(Files.readAllBytes(settingsService.getSettingsFile()), "UTF-8");
        assertThat(json).contains("\"ignoreLineEndings\":false")
                .contains("\"manifestEnabled\":false")
                .contains("\"textExtensions\"");

        // 传空列表表示恢复 application.yml 里的默认文本后缀列表
        settingsService.updateSettings(true, true, Collections.<String>emptyList(), null, null);
        assertThat(settingsService.isIgnoreLineEndings()).isTrue();
        assertThat(settingsService.isManifestEnabled()).isTrue();
        assertThat(settingsService.getTextExtensions()).isEqualTo(settingsService.getDefaultTextExtensions());

        // 第 5 项：忽略 class 编译差异可保存、可落盘
        settingsService.updateSettings(null, null, null, true, null);
        assertThat(settingsService.isIgnoreClassCompileNoise()).isTrue();
        String saved = new String(Files.readAllBytes(settingsService.getSettingsFile()), "UTF-8");
        assertThat(saved).contains("\"ignoreClassCompileNoise\":true");
        assertThat(settingsService.getPickerMode()).isEqualTo("browser");
        // 改回默认，避免影响其它测试类
        settingsService.updateSettings(null, null, null, false, "local");
    }
}
