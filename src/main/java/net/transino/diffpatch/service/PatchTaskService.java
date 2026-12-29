package net.transino.diffpatch.service;

import net.transino.diffpatch.domain.PatchRequest;
import net.transino.diffpatch.domain.PatchResult;
import net.transino.diffpatch.domain.TaskInfo;
import net.transino.diffpatch.service.source.SourceResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 补丁任务管理：提交后异步执行，页面通过 taskId 轮询进度。
 * 单线程池顺序执行，避免同时弹窗选目录、同时大量写盘。
 */
@Service
public class PatchTaskService {

    private static final Logger log = LoggerFactory.getLogger(PatchTaskService.class);

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PatchGenerator patchGenerator;

    private final SourceResolver sourceResolver;

    private final Map<String, TaskInfo> tasks = new ConcurrentHashMap<String, TaskInfo>();

    private final ExecutorService executor = Executors.newFixedThreadPool(2, new ThreadFactory() {
        private final AtomicInteger index = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "patch-task-" + index.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        }
    });

    public PatchTaskService(PatchGenerator patchGenerator, SourceResolver sourceResolver) {
        this.patchGenerator = patchGenerator;
        this.sourceResolver = sourceResolver;
    }

    public TaskInfo submit(PatchRequest request) {
        // 提交前先做轻量校验：两边第一层目录 / 文件至少要有重合，避免把不相干的工程排进队列
        try {
            sourceResolver.ensureSameTopLevel(request.getNewPath(), request.getOldPath());
        } catch (IOException e) {
            throw new IllegalArgumentException("读取来源失败: " + e.getMessage(), e);
        }

        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        TaskInfo task = new TaskInfo();
        task.setId(id);
        task.setState(TaskInfo.State.PENDING);
        task.setPhase("PENDING");
        task.setMessage("已提交，准备开始");
        task.setCreatedAt(LocalDateTime.now().format(TIME_FORMAT));
        task.setRequest(request);
        tasks.put(id, task);

        executor.submit(() -> run(task, request));
        return task;
    }

    public TaskInfo get(String id) {
        return tasks.get(id);
    }

    private void run(TaskInfo task, PatchRequest request) {
        Path workDir = null;
        task.setState(TaskInfo.State.RUNNING);
        task.setPhase("SCAN");
        try {
            workDir = Files.createTempDirectory("diff-patch-");
            PatchResult result = patchGenerator.generate(request, workDir,
                    (phase, current, total, message) -> {
                        task.setPhase(phase);
                        task.setCurrent(current);
                        task.setTotal(total);
                        task.setMessage(message);
                    });
            task.setResult(result);
            task.setState(TaskInfo.State.SUCCESS);
            task.setPhase("DONE");
            task.setCurrent(task.getTotal());
            task.setMessage(request.isWritePatch() ? "补丁生成完成" : "文件差异比对完成");
        } catch (Exception e) {
            log.error("{}失败", request.isWritePatch() ? "补丁生成" : "文件差异比对", e);
            task.setState(TaskInfo.State.FAILED);
            task.setPhase("FAILED");
            task.setError(messageOf(e));
            task.setMessage(messageOf(e));
            if (e instanceof PatchLimitExceededException) {
                // 超限时把统计带上，页面「差异详情」只做展示
                task.setSummary(((PatchLimitExceededException) e).getSummary());
            }
        } finally {
            task.setFinishedAt(LocalDateTime.now().format(TIME_FORMAT));
            cleanup(workDir);
        }
    }

    private String messageOf(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return e.getClass().getSimpleName();
        }
        return message;
    }

    private void cleanup(Path workDir) {
        if (workDir == null) {
            return;
        }
        try {
            Files.walkFileTree(workDir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.warn("临时目录清理失败: {}", workDir, e);
        }
    }
}
