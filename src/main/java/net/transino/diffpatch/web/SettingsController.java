package net.transino.diffpatch.web;

import net.transino.diffpatch.config.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 页面右上角「设置」的读写接口。
 */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private static final Logger log = LoggerFactory.getLogger(SettingsController.class);

    private final SettingsService settingsService;

    public SettingsController(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> get() {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        // 最大补丁文件数量只认 application.yml，这里只给页面展示用的当前值（不含可修改入口）
        data.put("maxPatchFiles", settingsService.getMaxPatchFiles());
        data.put("ignoreLineEndings", settingsService.isIgnoreLineEndings());
        data.put("defaultIgnoreLineEndings", settingsService.isDefaultIgnoreLineEndings());
        data.put("manifestEnabled", settingsService.isManifestEnabled());
        data.put("defaultManifestEnabled", settingsService.isDefaultManifestEnabled());
        data.put("textExtensions", settingsService.getTextExtensions());
        data.put("ignoreClassCompileNoise", settingsService.isIgnoreClassCompileNoise());
        data.put("defaultIgnoreClassCompileNoise", settingsService.isDefaultIgnoreClassCompileNoise());
        data.put("ignoreConcatCompileNoise", settingsService.isIgnoreConcatCompileNoise());
        data.put("defaultIgnoreConcatCompileNoise", settingsService.isDefaultIgnoreConcatCompileNoise());
        data.put("configExtensionCandidates", settingsService.getConfigExtensionCandidates());
        data.put("excludedExtensions", settingsService.getExcludedExtensions());
        data.put("defaultExcludedExtensions", settingsService.getDefaultExcludedExtensions());
        data.put("pickerMode", settingsService.getPickerMode());
        data.put("defaultPickerMode", settingsService.getDefaultPickerMode());
        data.put("settingsFile", settingsService.getSettingsFile().toString());
        return ApiResponse.ok(data);
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        try {
            Map<String, Object> payload = body == null ? new LinkedHashMap<String, Object>() : body;
            // 最大补丁文件数量、视为文本的后缀不从页面改：payload 里带了也直接忽略，始终用 application.yml
            Boolean ignoreLineEndings = toBoolean(payload.get("ignoreLineEndings"));
            Boolean manifestEnabled = toBoolean(payload.get("manifestEnabled"));
            Boolean ignoreClassCompileNoise = toBoolean(payload.get("ignoreClassCompileNoise"));
            Boolean ignoreConcatCompileNoise = toBoolean(payload.get("ignoreConcatCompileNoise"));
            String pickerMode = payload.get("pickerMode") == null ? null : String.valueOf(payload.get("pickerMode"));
            List<String> excludedExtensions = toStringList(payload.get("excludedExtensions"));

            settingsService.updateSettings(ignoreLineEndings, manifestEnabled,
                    ignoreClassCompileNoise, ignoreConcatCompileNoise, pickerMode, excludedExtensions);

            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("maxPatchFiles", settingsService.getMaxPatchFiles());
            data.put("ignoreLineEndings", settingsService.isIgnoreLineEndings());
            data.put("manifestEnabled", settingsService.isManifestEnabled());
            data.put("textExtensions", settingsService.getTextExtensions());
            data.put("ignoreClassCompileNoise", settingsService.isIgnoreClassCompileNoise());
            data.put("ignoreConcatCompileNoise", settingsService.isIgnoreConcatCompileNoise());
            data.put("excludedExtensions", settingsService.getExcludedExtensions());
            data.put("pickerMode", settingsService.getPickerMode());
            return ApiResponse.ok(data, "设置已保存");
        } catch (Exception e) {
            log.warn("保存设置失败: {}", e.getMessage());
            return ApiResponse.fail(e.getMessage());
        }
    }

    /**
     * 页面上传的「排除后缀」勾选结果：数组 / 逗号分隔字符串都认，null 表示这一项不改。
     */
    private List<String> toStringList(Object raw) {
        if (raw == null) {
            return null;
        }
        List<String> result = new ArrayList<String>();
        if (raw instanceof List) {
            for (Object item : (List<?>) raw) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
            return result;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return result;
        }
        return new ArrayList<String>(java.util.Arrays.asList(text.split("[,，\\s]+")));
    }

    private Boolean toBoolean(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Boolean) {
            return (Boolean) raw;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        if ("true".equalsIgnoreCase(text) || "1".equals(text) || "是".equals(text)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text) || "否".equals(text)) {
            return Boolean.FALSE;
        }
        throw new IllegalArgumentException("开关项只能是 true / false");
    }
}
