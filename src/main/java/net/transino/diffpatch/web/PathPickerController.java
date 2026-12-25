package net.transino.diffpatch.web;

import net.transino.diffpatch.config.ExpiryGuard;
import net.transino.diffpatch.service.DesktopService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 系统文件 / 文件夹选择接口。请求会阻塞到用户在弹窗里选定或取消。
 */
@RestController
@RequestMapping("/api/path")
public class PathPickerController {

    private static final Logger log = LoggerFactory.getLogger(PathPickerController.class);

    private final DesktopService desktopService;

    private final ExpiryGuard expiryGuard;

    public PathPickerController(DesktopService desktopService, ExpiryGuard expiryGuard) {
        this.desktopService = desktopService;
        this.expiryGuard = expiryGuard;
    }

    @GetMapping("/pick")
    public ApiResponse<Map<String, Object>> pick(@RequestParam String type,
                                                @RequestParam(required = false) String ext,
                                                @RequestParam(required = false) String title) {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        if (expiryGuard.isExpired()) {
            return ApiResponse.fail(expiryGuard.getExpiredMessage());
        }
        try {
            String path = "file".equalsIgnoreCase(type)
                    ? desktopService.pickFile(title, ext)
                    : desktopService.pickDirectory(title);
            data.put("path", path);
            data.put("cancelled", path == null);
            return ApiResponse.ok(data);
        } catch (Exception e) {
            log.warn("弹出选择框失败: {}", e.getMessage());
            return ApiResponse.fail(e.getMessage());
        }
    }
}
