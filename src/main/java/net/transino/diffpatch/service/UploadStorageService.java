package net.transino.diffpatch.service;

import net.transino.diffpatch.config.DiffPatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 服务器对比模式：把浏览器选择的文件夹 / war 包落到 jar 包所在目录下的 uploads，返回可直接作为比对来源的路径。
 *
 * <p>为什么需要它：浏览器拿不到本机真实路径（只有 C:\fakepath\xxx 这种假路径），
 * 部署在远端服务器上又弹不出系统选择框，只能把内容上传上来。</p>
 */
@Service
public class UploadStorageService {

    private static final Logger log = LoggerFactory.getLogger(UploadStorageService.class);

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** 临时上传目录保留多久，超过后启动时清理 */
    private static final long RETENTION_MILLIS = 24L * 60 * 60 * 1000;

    private final Path root;

    public UploadStorageService(DiffPatchProperties properties) {
        String configured = properties.getUploadDir();
        if (configured == null || configured.trim().isEmpty()) {
            // 默认放在 jar 包所在目录下（开发时跑 classes 就是工作目录），便于在服务器上直接找到上传内容
            this.root = baseDir().resolve("uploads");
        } else {
            this.root = Paths.get(configured.trim()).toAbsolutePath();
        }
    }

    /**
     * jar 包所在目录：用 CodeSource 定位当前运行的 jar（或 classes）位置。
     *
     * <p>java -jar D:/app/diff-patch.jar 时返回 D:/app/diff-patch/uploads；</p>
     * <p>IDEA 里跑 classes 时返回工程目录下的 uploads；</p>
     * <p>CodeSource 拿不到（极少见）时退回进程工作目录下的 uploads。</p>
     */
    private static Path baseDir() {
        try {
            URL location = UploadStorageService.class.getProtectionDomain().getCodeSource().getLocation();
            Path path = locate(location);
            if (path == null) {
                return fallbackDir();
            }
            path = path.toAbsolutePath().normalize();
            if (Files.isRegularFile(path)) {
                // 运行的是 jar：取 jar 所在目录
                return path.getParent();
            }
            // 运行的是 classes 目录：取它的上级（目标目录一般叫 classes/，退回上一级更像"工程目录"）
            if ("classes".equalsIgnoreCase(String.valueOf(path.getFileName()))) {
                Path parent = path.getParent();
                if (parent != null) {
                    return parent;
                }
            }
            return path;
        } catch (Exception e) {
            return fallbackDir();
        }
    }

    /**
     * 解析 CodeSource 位置。Spring Boot 的 fat jar 里类的地址形如
     * <code>jar:file:/D:/app/diff-patch.jar!/BOOT-INF/classes!/</code>，不能直接用 Paths.get(URI)，
     * 需要把 <code>file:</code> 到第一个 <code>!/</code> 之间的部分取出来。
     */
    private static Path locate(URL location) {
        if (location == null) {
            return null;
        }
        String raw = location.toString();
        try {
            if (raw.startsWith("jar:")) {
                String inner = raw.substring(4);
                int bang = inner.indexOf("!/");
                if (bang > 0) {
                    inner = inner.substring(0, bang);
                }
                return Paths.get(URI.create(inner));
            }
            return Paths.get(location.toURI());
        } catch (Exception e) {
            return null;
        }
    }

    /** 拿不到 CodeSource 时的兜底：进程工作目录 */
    private static Path fallbackDir() {
        return Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
    }

    public Path getRoot() {
        return root;
    }

    /** 启动时清掉超过 24 小时的旧上传目录，避免临时空间越积越多 */
    @PostConstruct
    public void cleanExpired() {
        if (!Files.isDirectory(root)) {
            return;
        }
        long now = System.currentTimeMillis();
        try {
            Files.list(root).forEach(dir -> {
                try {
                    long modified = Files.getLastModifiedTime(dir).toMillis();
                    if (now - modified > RETENTION_MILLIS) {
                        deleteRecursively(dir);
                        log.info("清理过期上传目录: {}", dir);
                    }
                } catch (IOException e) {
                    log.debug("清理上传目录失败: {}", dir, e);
                }
            });
        } catch (IOException e) {
            log.debug("扫描上传目录失败", e);
        }
    }

    /**
     * 保存一个上传的压缩包（war / zip / jar）。
     *
     * @return 落盘后的绝对路径（可以直接填进「新版来源 / 旧版来源」）
     */
    public Path storeArchive(String originalName, MultipartFile file) throws IOException {
        String name = safeFileName(originalName, "upload.zip");
        Path batch = newBatchDir();
        Path target = batch.resolve(name);
        copy(file, target);
        log.info("已保存上传的压缩包: {} ({} bytes)", target, Files.size(target));
        return target;
    }

    /**
     * 保存上传的文件夹：按浏览器给出的相对路径还原目录结构。
     *
     * @param relativePath 相对路径，例如 webapp/WEB-INF/web.xml
     * @return 落盘后的根目录绝对路径（可直接填进「新版来源 / 旧版来源」）
     */
    public Path storeFolderFile(String relativePath, MultipartFile file, Path folderRoot) throws IOException {
        String relative = normalizeRelative(relativePath);
        Path target = folderRoot.resolve(relativeToFolderRoot(folderRoot, relative));
        Files.createDirectories(target.getParent());
        copy(file, target);
        return target;
    }

    /**
     * 去掉相对路径里代表根目录的第一段。
     *
     * <p>浏览器的 webkitRelativePath 形如 <code>webapp/WEB-INF/web.xml</code>，而 folderRoot 已经是
     * <code>&lt;batch&gt;/webapp</code>，不剥掉第一段就会出现 <code>batch/webapp/webapp/WEB-INF/web.xml</code>
     * 这种重复嵌套，导致新旧两个文件夹的比对路径对不上。</p>
     */
    private static String relativeToFolderRoot(Path folderRoot, String relative) {
        int slash = relative.indexOf('/');
        if (slash < 0) {
            return relative;
        }
        Path folderName = folderRoot.getFileName();
        if (folderName != null && relative.substring(0, slash).equals(folderName.toString())) {
            return relative.substring(slash + 1);
        }
        return relative;
    }

    /** 新建一批上传的临时目录 */
    public Path newBatchDir() throws IOException {
        Path batch = root.resolve(LocalDateTime.now().format(STAMP) + "-" + UUID.randomUUID().toString().substring(0, 8));
        Files.createDirectories(batch);
        return batch;
    }

    /**
     * 文件夹上传的根目录：取相对路径的第一段作为目录名，例如 webapp/WEB-INF/web.xml → <batch>/webapp。
     */
    public Path folderRootOf(Path batch, String relativePath) throws IOException {
        String relative = normalizeRelative(relativePath);
        int slash = relative.indexOf('/');
        String first = slash > 0 ? relative.substring(0, slash) : "upload";
        if (slash < 0) {
            // 只选了一个文件，没有目录层级，放进 upload 目录里
            first = "upload";
        }
        Path folderRoot = batch.resolve(safeFileName(first, "upload"));
        Files.createDirectories(folderRoot);
        return folderRoot;
    }

    /** 相对路径清洗：统一 / 分隔、去掉盘符和 ..，防止写到临时目录之外 */
    private static String normalizeRelative(String raw) {
        String value = raw == null ? "" : raw.replace('\\', '/').trim();
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        // 浏览器个别情况下会带上盘符
        int colon = value.indexOf(':');
        if (colon >= 0) {
            value = value.substring(colon + 1);
            while (value.startsWith("/")) {
                value = value.substring(1);
            }
        }
        String[] parts = value.split("/");
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            String segment = safeFileName(part, "");
            if (segment.isEmpty() || "..".equals(segment)) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append('/');
            }
            builder.append(segment);
        }
        return builder.length() == 0 ? "upload.bin" : builder.toString();
    }

    private static String safeFileName(String raw, String fallback) {
        String name = raw == null ? "" : raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\u0000-\\u001f\"*?<>|]", "_");
        return name.isEmpty() ? fallback : name;
    }

    private void copy(MultipartFile file, Path target) throws IOException {
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // 兜底：部分容器下 getInputStream 会失效，用 getBytes 再写一次
            try (OutputStream out = Files.newOutputStream(target)) {
                out.write(file.getBytes());
            }
        }
    }

    private void deleteRecursively(Path dir) throws IOException {
        if (Files.isDirectory(dir)) {
            try (java.util.stream.Stream<Path> children = Files.list(dir)) {
                for (Path child : (Iterable<Path>) children::iterator) {
                    deleteRecursively(child);
                }
            }
        }
        Files.deleteIfExists(dir);
    }
}
