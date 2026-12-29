package net.transino.diffpatch.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 页面「设置」的持久化配置。写在 ~/diff-patch/settings.json，重启后仍然生效。
 *
 * <p>页面可配置：对比模式、是否忽略行分隔符差异、是否生成 patch-manifest.txt、
 * 是否忽略 class 编译差异、是否忽略 class 里的字符串拼接写法差异。这些项的默认值都来自 application.yml，
 * 页面保存过之后以保存值为准。</p>
 *
 * <p><b>只认 application.yml 的项</b>：最大补丁文件数量（{@code default-max-patch-files}）、
 * 视为文本的文件后缀（{@code text-extensions}）。页面只展示、不提供修改入口，也不写进 settings.json。</p>
 */
@Service
public class SettingsService {

    private static final Logger log = LoggerFactory.getLogger(SettingsService.class);

    private final ObjectMapper objectMapper = new ObjectMapper()
            .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private final Path settingsFile;

    /** 配置（最大补丁文件数量、文本后缀每次直接从这里读，保证以 yml 为准） */
    private final DiffPatchProperties properties;

    /** 默认值：来自配置文件 diff-patch.default-max-patch-files（也是唯一来源，页面不可改） */
    private final int defaultMaxPatchFiles;

    /** 默认值：来自配置文件 diff-patch.ignore-line-endings */
    private final boolean defaultIgnoreLineEndings;

    /** 默认值：来自配置文件 diff-patch.manifest-enabled */
    private final boolean defaultManifestEnabled;

    /** 默认值：来自配置文件 diff-patch.ignore-class-compile-noise */
    private final boolean defaultIgnoreClassCompileNoise;

    /** 默认值：来自配置文件 diff-patch.ignore-concat-compile-noise */
    private final boolean defaultIgnoreConcatCompileNoise;

    /** 默认值：来自配置文件 diff-patch.picker-mode（local / browser） */
    private final String defaultPickerMode;

    /** 默认值：来自配置文件 diff-patch.exclude-config-extensions（默认勾选的排除后缀） */
    private final List<String> defaultExcludedExtensions;

    private volatile boolean ignoreLineEndings;

    private volatile boolean manifestEnabled;

    /** 是否忽略 .class 的编译噪音（调试信息、@Generated、常量池顺序） */
    private volatile boolean ignoreClassCompileNoise;

    /** 是否连字符串拼接写法差异也当噪音（append("A")+append("B") 与 append("AB")） */
    private volatile boolean ignoreConcatCompileNoise;

    /** 来源选择方式：local / browser */
    private volatile String pickerMode;

    /** 命中这些后缀的文件差异不放进补丁（只在清单里提示），默认空 = 不排除 */
    private volatile List<String> excludedExtensions;

    public SettingsService(DiffPatchProperties properties) {
        this.properties = properties;
        String configured = properties.getSettingsFile();
        if (configured == null || configured.trim().isEmpty()) {
            this.settingsFile = Paths.get(System.getProperty("user.home", "."), "diff-patch", "settings.json");
        } else {
            this.settingsFile = Paths.get(configured.trim()).toAbsolutePath();
        }
        this.defaultMaxPatchFiles = Math.max(1, properties.getDefaultMaxPatchFiles());
        this.defaultIgnoreLineEndings = properties.isIgnoreLineEndings();
        this.defaultManifestEnabled = properties.isManifestEnabled();
        this.defaultIgnoreClassCompileNoise = properties.isIgnoreClassCompileNoise();
        this.defaultIgnoreConcatCompileNoise = properties.isIgnoreConcatCompileNoise();
        this.defaultPickerMode = normalizePickerMode(properties.getPickerMode(), "local");
        this.defaultExcludedExtensions = Collections.unmodifiableList(normalize(properties.getExcludeConfigExtensions()));

        this.ignoreLineEndings = defaultIgnoreLineEndings;
        this.manifestEnabled = defaultManifestEnabled;
        this.ignoreClassCompileNoise = defaultIgnoreClassCompileNoise;
        this.ignoreConcatCompileNoise = defaultIgnoreConcatCompileNoise;
        this.pickerMode = defaultPickerMode;
        this.excludedExtensions = defaultExcludedExtensions;
        log.info("设置初始值来自配置：最大补丁文件数量={}（只认 application.yml），忽略行分隔符={}，生成清单={}，"
                        + "忽略 class 编译差异={}，忽略字符串拼接写法差异={}，对比模式={}，视为文本的后缀={}（只认 application.yml），"
                        + "排除配置文件后缀={}",
                defaultMaxPatchFiles, ignoreLineEndings, manifestEnabled, ignoreClassCompileNoise,
                ignoreConcatCompileNoise, pickerMode, getTextExtensions(), excludedExtensions);
    }

    @PostConstruct
    public void load() {
        if (!Files.isRegularFile(settingsFile)) {
            return;
        }
        try (InputStream in = Files.newInputStream(settingsFile)) {
            SettingsData data = objectMapper.readValue(in, SettingsData.class);
            if (data == null) {
                return;
            }
            if (data.getIgnoreLineEndings() != null) {
                ignoreLineEndings = data.getIgnoreLineEndings();
            }
            if (data.getManifestEnabled() != null) {
                manifestEnabled = data.getManifestEnabled();
            }
            if (data.getIgnoreClassCompileNoise() != null) {
                ignoreClassCompileNoise = data.getIgnoreClassCompileNoise();
            }
            if (data.getIgnoreConcatCompileNoise() != null) {
                ignoreConcatCompileNoise = data.getIgnoreConcatCompileNoise();
            }
            if (data.getPickerMode() != null) {
                pickerMode = normalizePickerMode(data.getPickerMode(), defaultPickerMode);
            }
            if (data.getExcludedExtensions() != null) {
                excludedExtensions = Collections.unmodifiableList(normalize(data.getExcludedExtensions()));
            }
            log.info("读取设置: 忽略行分隔符={}，生成清单={}，忽略 class 编译差异={}，忽略字符串拼接写法差异={}，"
                            + "对比模式={}，排除配置文件后缀={}（最大补丁文件数量、文本后缀仍按 application.yml）",
                    ignoreLineEndings, manifestEnabled, ignoreClassCompileNoise, ignoreConcatCompileNoise, pickerMode,
                    excludedExtensions);
        } catch (IOException e) {
            log.warn("读取设置文件失败，使用配置默认值: {}", settingsFile, e);
        }
    }

    /** 最大补丁文件数量：只认 application.yml（diff-patch.default-max-patch-files），页面不可改 */
    public int getMaxPatchFiles() {
        return Math.max(1, properties.getDefaultMaxPatchFiles());
    }

    public int getDefaultMaxPatchFiles() {
        return defaultMaxPatchFiles;
    }

    public boolean isIgnoreLineEndings() {
        return ignoreLineEndings;
    }

    public boolean isManifestEnabled() {
        return manifestEnabled;
    }

    /** 视为文本的文件后缀：只认 application.yml（diff-patch.text-extensions），页面只展示 */
    public List<String> getTextExtensions() {
        return normalize(properties.getTextExtensions());
    }

    public boolean isDefaultIgnoreLineEndings() {
        return defaultIgnoreLineEndings;
    }

    public boolean isDefaultManifestEnabled() {
        return defaultManifestEnabled;
    }

    public boolean isIgnoreClassCompileNoise() {
        return ignoreClassCompileNoise;
    }

    public boolean isDefaultIgnoreClassCompileNoise() {
        return defaultIgnoreClassCompileNoise;
    }

    public boolean isIgnoreConcatCompileNoise() {
        return ignoreConcatCompileNoise;
    }

    public boolean isDefaultIgnoreConcatCompileNoise() {
        return defaultIgnoreConcatCompileNoise;
    }

    /** 对比模式：local（本机对比） / browser（服务器对比） */
    public String getPickerMode() {
        return pickerMode;
    }

    public String getDefaultPickerMode() {
        return defaultPickerMode;
    }

    public boolean isBrowserPicker() {
        return "browser".equals(pickerMode);
    }

    /** 设置弹框里「排除配置文件后缀」的可勾选候选项：只认 application.yml 的 diff-patch.config-extensions */
    public List<String> getConfigExtensionCandidates() {
        return normalize(properties.getConfigExtensions());
    }

    /** 当前勾选的排除后缀（小写、不含点）；空表示不排除任何文件 */
    public List<String> getExcludedExtensions() {
        return excludedExtensions;
    }

    public List<String> getDefaultExcludedExtensions() {
        return defaultExcludedExtensions;
    }

    /**
     * 这个相对路径的文件后缀是否在「排除配置文件后缀」里。
     * 命中后对比仍然照做，但差异不进补丁（按「已排除」单独提示），避免把现场环境的配置直接覆盖掉。
     */
    public boolean isExcludedByConfigExtension(String relative) {
        List<String> extensions = excludedExtensions;
        if (extensions == null || extensions.isEmpty() || relative == null) {
            return false;
        }
        String extension = extensionOf(relative);
        return !extension.isEmpty() && extensions.contains(extension);
    }

    /** 取文件后缀（小写、不含点）；没有后缀返回空串 */
    public static String extensionOf(String relative) {
        String name = relative;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT) : "";
    }

    public Path getSettingsFile() {
        return settingsFile;
    }

    /**
     * 保存设置：传入 null 表示这一项不改。
     * 最大补丁文件数量、视为文本的后缀不在这里（只认 application.yml）。
     *
     * @param ignoreLineEndings       是否忽略行分隔符差异
     * @param manifestEnabled         是否生成 patch-manifest.txt
     * @param ignoreClassCompileNoise 是否忽略 .class 的编译噪音，null 表示不改
     * @param ignoreConcatCompileNoise 是否连字符串拼接写法差异也当噪音，null 表示不改
     * @param pickerMode              对比模式 local / browser，null 表示不改
     */
    public synchronized void updateSettings(Boolean ignoreLineEndings, Boolean manifestEnabled,
                                            Boolean ignoreClassCompileNoise, Boolean ignoreConcatCompileNoise,
                                            String pickerMode) {
        updateSettings(ignoreLineEndings, manifestEnabled, ignoreClassCompileNoise, ignoreConcatCompileNoise,
                pickerMode, null);
    }

    /**
     * 保存设置（带「排除配置文件后缀」）。
     *
     * @param excludedExtensions 勾选的排除后缀，null 表示不改；传空列表表示全不排除
     */
    public synchronized void updateSettings(Boolean ignoreLineEndings, Boolean manifestEnabled,
                                            Boolean ignoreClassCompileNoise, Boolean ignoreConcatCompileNoise,
                                            String pickerMode, List<String> excludedExtensions) {
        boolean dirty = false;
        if (ignoreLineEndings != null) {
            this.ignoreLineEndings = ignoreLineEndings;
            dirty = true;
        }
        if (manifestEnabled != null) {
            this.manifestEnabled = manifestEnabled;
            dirty = true;
        }
        if (ignoreClassCompileNoise != null) {
            this.ignoreClassCompileNoise = ignoreClassCompileNoise;
            dirty = true;
        }
        if (ignoreConcatCompileNoise != null) {
            this.ignoreConcatCompileNoise = ignoreConcatCompileNoise;
            dirty = true;
        }
        if (pickerMode != null) {
            String value = normalizePickerMode(pickerMode, null);
            if (value == null) {
                throw new IllegalArgumentException("对比模式只能是 local（本机对比）或 browser（服务器对比）");
            }
            this.pickerMode = value;
            dirty = true;
        }
        if (excludedExtensions != null) {
            this.excludedExtensions = Collections.unmodifiableList(normalize(excludedExtensions));
            dirty = true;
        }
        if (dirty) {
            persist();
            log.info("设置已更新: 忽略行分隔符={}，生成清单={}，忽略 class 编译差异={}，忽略字符串拼接写法差异={}，"
                            + "对比模式={}，排除配置文件后缀={}（最大补丁文件数量、文本后缀仍按 application.yml）",
                    this.ignoreLineEndings, this.manifestEnabled, this.ignoreClassCompileNoise,
                    this.ignoreConcatCompileNoise, this.pickerMode, this.excludedExtensions);
        }
    }

    /** local / browser 归一化，非法值返回 failover（failover 为 null 时返回 null） */
    private static String normalizePickerMode(String raw, String failover) {
        String value = raw == null ? "" : raw.trim().toLowerCase();
        if ("local".equals(value) || "browser".equals(value)) {
            return value;
        }
        return failover;
    }

    private void persist() {
        SettingsData data = new SettingsData();
        data.setIgnoreLineEndings(ignoreLineEndings);
        data.setManifestEnabled(manifestEnabled);
        data.setIgnoreClassCompileNoise(ignoreClassCompileNoise);
        data.setIgnoreConcatCompileNoise(ignoreConcatCompileNoise);
        data.setPickerMode(pickerMode);
        data.setExcludedExtensions(excludedExtensions);
        try {
            Path parent = settingsFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(settingsFile, objectMapper.writeValueAsBytes(data));
        } catch (IOException e) {
            throw new IllegalStateException("保存设置失败: " + e.getMessage(), e);
        }
    }

    /**
     * 后缀归一化：去空格、去前导点、转小写；空的直接丢掉。
     * 传入 null 返回空列表。
     */
    private static List<String> normalize(List<String> source) {
        List<String> result = new ArrayList<String>();
        if (source == null) {
            return result;
        }
        for (String item : source) {
            if (item == null) {
                continue;
            }
            // 支持用逗号 / 空格写在一个字符串里
            for (String part : item.split("[,，\\s]+")) {
                String value = part.trim();
                if (value.isEmpty()) {
                    continue;
                }
                while (value.startsWith(".")) {
                    value = value.substring(1);
                }
                if (value.isEmpty()) {
                    continue;
                }
                value = value.toLowerCase();
                if (!result.contains(value)) {
                    result.add(value);
                }
            }
        }
        return result;
    }

    /**
     * 设置文件结构。
     *
     * <p>注意：这里故意没有 maxPatchFiles 和 textExtensions —— 最大补丁文件数量、视为文本的后缀
     * 都只认 application.yml，页面不提供修改入口。旧版本留下的这些字段读的时候直接忽略。</p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public static class SettingsData {

        private Boolean ignoreLineEndings;

        private Boolean manifestEnabled;

        private Boolean ignoreClassCompileNoise;

        private Boolean ignoreConcatCompileNoise;

        private String pickerMode;

        /** 勾选的「排除配置文件后缀」（小写、不含点）；null 表示用的是默认值 */
        private List<String> excludedExtensions;

        public Boolean getIgnoreLineEndings() {
            return ignoreLineEndings;
        }

        public void setIgnoreLineEndings(Boolean ignoreLineEndings) {
            this.ignoreLineEndings = ignoreLineEndings;
        }

        public Boolean getManifestEnabled() {
            return manifestEnabled;
        }

        public void setManifestEnabled(Boolean manifestEnabled) {
            this.manifestEnabled = manifestEnabled;
        }

        public Boolean getIgnoreClassCompileNoise() {
            return ignoreClassCompileNoise;
        }

        public void setIgnoreClassCompileNoise(Boolean ignoreClassCompileNoise) {
            this.ignoreClassCompileNoise = ignoreClassCompileNoise;
        }

        public Boolean getIgnoreConcatCompileNoise() {
            return ignoreConcatCompileNoise;
        }

        public void setIgnoreConcatCompileNoise(Boolean ignoreConcatCompileNoise) {
            this.ignoreConcatCompileNoise = ignoreConcatCompileNoise;
        }

        public String getPickerMode() {
            return pickerMode;
        }

        public void setPickerMode(String pickerMode) {
            this.pickerMode = pickerMode;
        }

        public List<String> getExcludedExtensions() {
            return excludedExtensions;
        }

        public void setExcludedExtensions(List<String> excludedExtensions) {
            this.excludedExtensions = excludedExtensions;
        }
    }
}
