package net.transino.diffpatch.config;

import org.junit.jupiter.api.AfterAll;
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
        // 「忽略 class 编译差异」默认关闭，保守：class 严格逐字节比；「忽略字符串拼接写法差异」默认开启
        assertThat(settingsService.isDefaultIgnoreClassCompileNoise()).isFalse();
        assertThat(settingsService.isIgnoreClassCompileNoise()).isFalse();
        assertThat(settingsService.isDefaultIgnoreConcatCompileNoise()).isTrue();
        assertThat(settingsService.isIgnoreConcatCompileNoise()).isTrue();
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

    @Test
    @Order(4)
    void excludedConfigExtensionsCanBeSavedAndMatched() throws Exception {
        // 候选项只认 application.yml 的 config-extensions
        assertThat(settingsService.getConfigExtensionCandidates())
                .contains("properties", "yml", "yaml", "conf", "ini");
        // 默认一个都不排除
        assertThat(settingsService.getExcludedExtensions()).isEmpty();
        assertThat(settingsService.isExcludedByConfigExtension("WEB-INF/classes/config.properties")).isFalse();

        // 保存时容错：带点、大写、混在一个字符串里都能归一化
        settingsService.updateSettings(null, null, null, null, null,
                java.util.Arrays.asList(".Properties", "YML", "conf,cfg"));
        assertThat(settingsService.getExcludedExtensions())
                .containsExactly("properties", "yml", "conf", "cfg");
        assertThat(settingsService.isExcludedByConfigExtension("WEB-INF/classes/config.properties")).isTrue();
        assertThat(settingsService.isExcludedByConfigExtension("conf/application.yml")).isTrue();
        assertThat(settingsService.isExcludedByConfigExtension("WEB-INF/web.xml")).isFalse();
        // 没有后缀的文件（如 Dockerfile）不会被误判
        assertThat(settingsService.isExcludedByConfigExtension("script/start")).isFalse();

        String json = new String(Files.readAllBytes(settingsService.getSettingsFile()), "UTF-8");
        assertThat(json).contains("excludedExtensions");

        // 保存空列表 = 全部不排除
        settingsService.updateSettings(null, null, null, null, null, new java.util.ArrayList<String>());
        assertThat(settingsService.getExcludedExtensions()).isEmpty();
        assertThat(settingsService.isExcludedByConfigExtension("a.properties")).isFalse();
    }

    /** 跑完把这个测试专用设置文件删掉：留着会被下一次不 clean 的 test 跑进来当「页面保存过的值」，默认值断言就假失败 */
    @AfterAll
    static void cleanTestSettingsFile() throws Exception {
        Files.deleteIfExists(java.nio.file.Paths.get("target/test-config-settings.json"));
    }
}
