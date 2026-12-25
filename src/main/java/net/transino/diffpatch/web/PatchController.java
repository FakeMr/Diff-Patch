package net.transino.diffpatch.web;

import net.transino.diffpatch.config.ExpiryGuard;
import net.transino.diffpatch.domain.PatchRequest;
import net.transino.diffpatch.domain.PatchResult;
import net.transino.diffpatch.domain.TaskInfo;
import net.transino.diffpatch.service.DesktopService;
import net.transino.diffpatch.service.PatchTaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 补丁生成接口。
 */
@RestController
@RequestMapping("/api/patch")
public class PatchController {

    private static final Logger log = LoggerFactory.getLogger(PatchController.class);

    private final PatchTaskService taskService;

    private final DesktopService desktopService;

    private final ExpiryGuard expiryGuard;

    public PatchController(PatchTaskService taskService, DesktopService desktopService, ExpiryGuard expiryGuard) {
        this.taskService = taskService;
        this.desktopService = desktopService;
        this.expiryGuard = expiryGuard;
    }

    /** 提交生成任务，立即返回 taskId，页面轮询进度 */
    @PostMapping("/generate")
    public ApiResponse<Map<String, Object>> generate(@Validated @RequestBody PatchRequest request) {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        if (expiryGuard.isExpired()) {
            log.warn("拒绝生成补丁：{}", ExpiryGuard.EXPIRED_TEXT);
            return ApiResponse.fail(expiryGuard.getExpiredMessage());
        }
        try {
            TaskInfo task = taskService.submit(request);
            data.put("taskId", task.getId());
            return ApiResponse.ok(data, "任务已提交");
        } catch (Exception e) {
            log.warn("提交补丁任务失败: {}", e.getMessage());
            return ApiResponse.fail(e.getMessage());
        }
    }

    @GetMapping("/tasks/{id}")
    public ApiResponse<TaskInfo> task(@PathVariable String id) {
        TaskInfo task = taskService.get(id);
        if (task == null) {
            return ApiResponse.fail("任务不存在或已过期: " + id);
        }
        return ApiResponse.ok(task);
    }

    /** 下载补丁压缩包 */
    @GetMapping("/tasks/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable String id) throws UnsupportedEncodingException {
        TaskInfo task = taskService.get(id);
        if (task == null || task.getResult() == null) {
            return ResponseEntity.notFound().build();
        }
        PatchResult result = task.getResult();
        Path zip = Paths.get(result.getZipFile());
        if (!Files.isRegularFile(zip)) {
            return ResponseEntity.notFound().build();
        }
        Resource resource = new FileSystemResource(zip);
        String fileName = URLEncoder.encode(zip.getFileName().toString(), "UTF-8").replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + fileName)
                .contentLength(zip.toFile().length())
                .body(resource);
    }

    /** 在资源管理器中打开补丁目录或输出目录 */
    @PostMapping("/tasks/{id}/open")
    public ApiResponse<Map<String, Object>> open(@PathVariable String id,
                                                @RequestBody(required = false) Map<String, String> body) {
        TaskInfo task = taskService.get(id);
        if (task == null || task.getResult() == null) {
            return ApiResponse.fail("任务不存在或尚未完成");
        }
        String target = body != null && body.get("target") != null ? body.get("target") : "patchDir";
        PatchResult result = task.getResult();
        String path = "zip".equalsIgnoreCase(target) ? parentOf(result.getZipFile()) : result.getPatchDir();
        try {
            desktopService.openDirectory(path);
            return ApiResponse.ok(null, "已在资源管理器中打开");
        } catch (Exception e) {
            log.warn("打开目录失败: {}", e.getMessage());
            return ApiResponse.fail(e.getMessage());
        }
    }

    /** 前端初始化时读取运行环境信息 */
    @GetMapping("/env")
    public ApiResponse<Map<String, Object>> env() {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("pickerAvailable", desktopService.isPickerAvailable());
        data.put("os", System.getProperty("os.name"));
        data.put("javaVersion", System.getProperty("java.version"));
        Path defaultOutput = Paths.get(System.getProperty("user.home", "."), "diff-patch", "patches");
        data.put("defaultOutputDir", defaultOutput.toAbsolutePath().toString());
        // 有效期：页面据此在顶部提示「该版本已经过期，请使用新版本」并禁用生成按钮
        data.put("expired", expiryGuard.isExpired());
        data.put("expireDate", expiryGuard.getExpireDateText());
        data.put("expiredMessage", expiryGuard.getExpiredMessage());
        return ApiResponse.ok(data);
    }

    private String parentOf(String file) {
        Path path = Paths.get(file);
        Path parent = path.getParent();
        return parent == null ? file : parent.toString();
    }
}
