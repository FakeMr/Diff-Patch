package net.transino.diffpatch.web;

import net.transino.diffpatch.domain.TaskInfo;
import net.transino.diffpatch.service.PatchTaskService;
import net.transino.diffpatch.service.TextDiffService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 单个文本文件的左右对照：点「详情」时才请求，现场读取新旧两份原文并算逐行差异。
 */
@RestController
@RequestMapping("/api/patch")
public class TextDiffController {

    private static final Logger log = LoggerFactory.getLogger(TextDiffController.class);

    private final PatchTaskService taskService;

    private final TextDiffService textDiffService;

    public TextDiffController(PatchTaskService taskService, TextDiffService textDiffService) {
        this.taskService = taskService;
        this.textDiffService = textDiffService;
    }

    @GetMapping("/tasks/{id}/text-diff")
    public ApiResponse<Map<String, Object>> textDiff(@PathVariable String id,
                                                    @RequestParam("path") String path) {
        TaskInfo task = taskService.get(id);
        if (task == null) {
            return ApiResponse.fail("任务不存在或已过期: " + id);
        }
        try {
            return ApiResponse.ok(textDiffService.diff(task, path));
        } catch (Exception e) {
            log.warn("读取文本差异失败 {} {}: {}", id, path, e.getMessage());
            return ApiResponse.fail(e.getMessage() == null ? "读取失败" : e.getMessage());
        }
    }
}
