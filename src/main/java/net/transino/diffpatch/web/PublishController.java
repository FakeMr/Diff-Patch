package net.transino.diffpatch.web;

import net.transino.diffpatch.domain.PublishReport;
import net.transino.diffpatch.domain.PublishRequest;
import net.transino.diffpatch.service.PatchPublishService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 补丁发布接口：先按 patch-manifest.txt 校验，一致后才覆盖到目标部署目录，
 * 并回传本次新增 / 替换 / 删除的文件清单。
 */
@RestController
@RequestMapping("/api/publish")
public class PublishController {

    private static final Logger log = LoggerFactory.getLogger(PublishController.class);

    private final PatchPublishService publishService;

    public PublishController(PatchPublishService publishService) {
        this.publishService = publishService;
    }

    /** 只校验清单与补丁包是否一致，不落盘；目标路径非空时顺带判断程序是否已是最新 */
    @PostMapping("/validate")
    public ApiResponse<PublishReport> validate(@Validated @RequestBody PublishRequest request) {
        try {
            return ApiResponse.ok(publishService.validate(request.getPatchPath(), request.getTargetPath()));
        } catch (Exception e) {
            log.warn("补丁校验失败: {}", e.getMessage());
            return ApiResponse.fail(e.getMessage());
        }
    }

    /** 先校验，一致后发布到目标目录；不一致直接返回，不做任何覆盖 / 删除 */
    @PostMapping("/deploy")
    public ApiResponse<PublishReport> deploy(@Validated @RequestBody PublishRequest request) {
        try {
            PublishReport report = publishService.deploy(request.getPatchPath(), request.getTargetPath());
            if (!report.isOk()) {
                return ApiResponse.fail(report.getMessage(), report);
            }
            return ApiResponse.ok(report, report.getMessage());
        } catch (Exception e) {
            log.warn("发布补丁失败: {}", e.getMessage(), e);
            return ApiResponse.fail(e.getMessage());
        }
    }
}
