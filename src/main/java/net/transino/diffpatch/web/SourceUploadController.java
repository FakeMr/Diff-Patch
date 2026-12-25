package net.transino.diffpatch.web;

import net.transino.diffpatch.config.ExpiryGuard;
import net.transino.diffpatch.config.SettingsService;
import net.transino.diffpatch.service.UploadStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 服务器对比模式：接收浏览器选择的文件夹 / war 包，落到服务端（默认 jar 所在目录下的 uploads）并返回路径。
 *
 * <p>页面拿到返回的路径后，直接填进「新版来源 / 旧版来源」，后续比对流程完全不变。</p>
 */
@RestController
@RequestMapping("/api/source")
public class SourceUploadController {

    private static final Logger log = LoggerFactory.getLogger(SourceUploadController.class);

    private final UploadStorageService uploadStorageService;

    private final SettingsService settingsService;

    private final ExpiryGuard expiryGuard;

    public SourceUploadController(UploadStorageService uploadStorageService, SettingsService settingsService,
                                  ExpiryGuard expiryGuard) {
        this.uploadStorageService = uploadStorageService;
        this.settingsService = settingsService;
        this.expiryGuard = expiryGuard;
    }

    /**
     * @param kind      folder = 文件夹（多个文件，每个文件带相对路径）；archive = war / zip / jar
     * @param relativePaths 与 files 一一对应的相对路径（文件夹上传时用浏览器给的 webkitRelativePath）
     * @param files     上传的文件
     */
    @PostMapping("/upload")
    public ApiResponse<Map<String, Object>> upload(
            @RequestParam("kind") String kind,
            @RequestParam(value = "relativePaths", required = false) String[] relativePaths,
            @RequestParam(value = "files", required = false) MultipartFile[] files) {
        if (expiryGuard.isExpired()) {
            return ApiResponse.fail(expiryGuard.getExpiredMessage());
        }
        if (!settingsService.isBrowserPicker()) {
            return ApiResponse.fail("当前对比模式是「本机对比」，请在设置里切换为「服务器对比」后再上传");
        }
        MultipartFile[] uploads = files == null ? new MultipartFile[0] : files;
        if (uploads.length == 0) {
            return ApiResponse.fail("没有收到任何文件");
        }
        String mode = kind == null ? "" : kind.trim().toLowerCase();
        try {
            long bytes = 0L;
            for (MultipartFile file : uploads) {
                bytes += file.getSize();
            }
            if ("archive".equals(mode)) {
                if (uploads.length != 1) {
                    return ApiResponse.fail("压缩包一次只能上传一个文件");
                }
                Path saved = uploadStorageService.storeArchive(uploads[0].getOriginalFilename(), uploads[0]);
                return ApiResponse.ok(describe(saved, "archive", 1, bytes), "上传完成");
            }

            Path batch = uploadStorageService.newBatchDir();
            Path folderRoot = null;
            for (int i = 0; i < uploads.length; i++) {
                MultipartFile file = uploads[i];
                String relative = relativeOf(uploads, relativePaths, i);
                if (folderRoot == null) {
                    folderRoot = uploadStorageService.folderRootOf(batch, relative);
                }
                uploadStorageService.storeFolderFile(relative, file, folderRoot);
            }
            if (folderRoot == null) {
                return ApiResponse.fail("没有收到任何文件");
            }
            log.info("文件夹上传完成: {} 个文件, {} bytes -> {}", uploads.length, bytes, folderRoot);
            return ApiResponse.ok(describe(folderRoot, "folder", uploads.length, bytes), "上传完成");
        } catch (IOException e) {
            log.warn("保存上传文件失败: {}", e.getMessage(), e);
            return ApiResponse.fail("保存上传文件失败: " + e.getMessage());
        }
    }

    /** 取第 index 个文件的相对路径：优先用下标对齐的 relativePaths，其次退回 filename */
    private String relativeOf(MultipartFile[] uploads, String[] relativePaths, int index) {
        if (relativePaths != null && relativePaths.length == uploads.length && relativePaths[index] != null) {
            return relativePaths[index];
        }
        return uploads[index].getOriginalFilename();
    }

    private Map<String, Object> describe(Path path, String kind, int fileCount, long bytes) throws IOException {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("path", path.toAbsolutePath().toString());
        data.put("kind", kind);
        data.put("fileCount", fileCount);
        data.put("bytes", bytes);
        data.put("isDirectory", Files.isDirectory(path));
        return data;
    }
}
