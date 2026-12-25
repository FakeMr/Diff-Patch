package net.transino.diffpatch.service;

import net.transino.diffpatch.config.DiffPatchProperties;
import net.transino.diffpatch.config.SettingsService;
import net.transino.diffpatch.domain.ChangeType;
import net.transino.diffpatch.domain.DiffSummary;
import net.transino.diffpatch.domain.FileChange;
import net.transino.diffpatch.domain.PatchRequest;
import net.transino.diffpatch.domain.PatchResult;
import net.transino.diffpatch.service.source.ResolvedSource;
import net.transino.diffpatch.service.source.SourceResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 补丁生成核心：扫描两版文件、逐文件比对内容、按相对路径把差异文件写入补丁目录并打 zip。
 */
@Component
public class PatchGenerator {

    private static final Logger log = LoggerFactory.getLogger(PatchGenerator.class);

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /**
     * 视为文本的后缀来自 application.yml 的 diff-patch.text-extensions（页面「设置」里可改），
     * 代码里不再内置一份列表。
     */

    /** 单个文件的比对结论 */
    private enum CompareResult {
        /** 内容完全相同 */
        SAME,
        /** 只差行分隔符（CRLF / LF / CR），按未变化处理 */
        SAME_BY_LINE_ENDINGS,
        /** 只差 class 编译噪音（调试信息 / @Generated / 常量池顺序），按未变化处理 */
        SAME_BY_CLASS_NOISE,
        /** 确实修改 */
        DIFFERENT
    }

    /** 明确按二进制处理的后缀：这些文件不会做行尾归一化，永远逐字节比 */
    private static final List<String> BINARY_EXTENSIONS = Collections.unmodifiableList(Arrays.asList(
            "class", "jar", "war", "ear", "zip", "rar", "7z", "gz", "tgz", "bz2", "xz", "dat", "bin", "db", "sqlite",
            "so", "dll", "exe", "lib", "pdb", "png", "jpg", "jpeg", "gif", "bmp", "ico", "webp", "psd",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "rtf",
            "ttf", "otf", "woff", "woff2", "eot", "mp3", "mp4", "avi", "mov", "wav", "flac", "p12", "jks", "keystore"));

    /** 未知后缀当文本判断时，最多检查多少字节、最大允许多大文件 */
    private static final long UNKNOWN_EXT_TEXT_MAX_SIZE = 4L * 1024 * 1024;

    private static final int TEXT_SNIFF_BYTES = 4096;

    /** 进度回调 */
    public interface Progress {

        void update(String phase, long current, long total, String message);
    }

    private final SourceResolver sourceResolver;

    private final DiffPatchProperties properties;

    private final SettingsService settingsService;

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public PatchGenerator(SourceResolver sourceResolver, DiffPatchProperties properties,
                         SettingsService settingsService) {
        this.sourceResolver = sourceResolver;
        this.properties = properties;
        this.settingsService = settingsService;
    }

    public PatchResult generate(PatchRequest request, Path workDir, Progress progress) throws IOException {
        long startedAt = System.currentTimeMillis();

        Path newWorkDir = Files.createDirectories(workDir.resolve("new"));
        Path oldWorkDir = Files.createDirectories(workDir.resolve("old"));

        progress.update("SCAN", 0, 0, "解析新版本来源");
        ResolvedSource newer = sourceResolver.resolve(request.getNewPath(), newWorkDir);
        progress.update("SCAN", 0, 0, "解析旧版本来源");
        ResolvedSource older = sourceResolver.resolve(request.getOldPath(), oldWorkDir);

        // 校验：新旧两个来源必须是同一种格式（同为文件夹，或同为 war / zip / jar 包）
        sourceResolver.ensureSameFormat(newer, older);

        progress.update("SCAN", 0, 0, "扫描新版本文件");
        Map<String, Path> newFiles = scan(newer.getRoot());
        progress.update("SCAN", 0, 0, "扫描旧版本文件");
        Map<String, Path> oldFiles = scan(older.getRoot());

        List<FileChange> changes = new ArrayList<FileChange>();
        int added = 0;
        int modified = 0;
        int deleted = 0;
        long lineEndingIgnored = 0L;
        long classNoiseIgnored = 0L;
        long compareTotal = newFiles.size();
        long processed = 0;

        for (Map.Entry<String, Path> entry : newFiles.entrySet()) {
            String relative = entry.getKey();
            Path newFile = entry.getValue();
            long newSize = Files.size(newFile);
            Path oldFile = oldFiles.get(relative);
            if (oldFile == null) {
                changes.add(new FileChange(relative, ChangeType.ADDED, newSize, -1L));
                added++;
            } else {
                CompareResult outcome = compare(newFile, oldFile, relative);
                if (outcome == CompareResult.DIFFERENT) {
                    changes.add(new FileChange(relative, ChangeType.MODIFIED, newSize, Files.size(oldFile)));
                    modified++;
                } else if (outcome == CompareResult.SAME_BY_LINE_ENDINGS) {
                    // 大小不同却判定为相同 → 只差行分隔符，记录下来方便核对
                    lineEndingIgnored++;
                } else if (outcome == CompareResult.SAME_BY_CLASS_NOISE) {
                    // .class 只差编译噪音（调试信息 / @Generated / 常量池顺序）
                    classNoiseIgnored++;
                }
            }
            processed++;
            if (processed % 20 == 0 || processed == compareTotal) {
                progress.update("COMPARE", processed, compareTotal,
                        "比对文件 " + processed + " / " + compareTotal);
            }
        }

        for (String relative : oldFiles.keySet()) {
            if (!newFiles.containsKey(relative)) {
                changes.add(new FileChange(relative, ChangeType.DELETED, 0L, Files.size(oldFiles.get(relative))));
                deleted++;
            }
        }

        Collections.sort(changes, (a, b) -> a.getPath().compareTo(b.getPath()));

        // 设置里的「最大补丁文件数量」上限校验
        int patchFileCount = added + modified;
        int maxPatchFiles = settingsService.getMaxPatchFiles();
        if (patchFileCount > maxPatchFiles) {
            long unchanged = (long) newFiles.size() - added - modified;
            throw new PatchLimitExceededException("本次差异文件 " + patchFileCount + " 个，超过最大补丁文件数量 "
                    + maxPatchFiles + " 个。如果补丁文件太多建议升级版本，或联系项目作者郏高阳。",
                    new DiffSummary(newFiles.size(), oldFiles.size(), added, modified, deleted, unchanged));
        }

        Path outputDir = resolveOutputDir(request.getOutputDir(), newer.getSource());
        String baseName = resolvePatchName(request.getPatchName(), older.getSource());
        Path patchDir = createPatchDir(outputDir, baseName);
        Path zipFile = outputDir.resolve(patchDir.getFileName().toString() + ".zip");

        progress.update("COPY", 0, changes.size(), "写入差异文件");
        long copiedBytes = 0L;
        long copyTotal = added + modified;
        long copied = 0L;
        for (FileChange change : changes) {
            if (change.getType() == ChangeType.DELETED) {
                continue;
            }
            Path source = newFiles.get(change.getPath());
            Path target = patchDir.resolve(toRelativePath(change.getPath()));
            Files.createDirectories(target.getParent());
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            copiedBytes += change.getNewSize();
            copied++;
            if (copied % 20 == 0 || copied == copyTotal) {
                progress.update("COPY", copied, copyTotal, "写入文件 " + copied + " / " + copyTotal);
            }
        }

        Path manifestFile = null;
        if (settingsService.isManifestEnabled()) {
            progress.update("COPY", copyTotal, copyTotal, "生成补丁清单");
            manifestFile = writeManifest(patchDir, request, newer, older, changes, added, modified, deleted,
                    lineEndingIgnored, classNoiseIgnored);
        }

        progress.update("ZIP", 0, copied + (manifestFile == null ? 0 : 1), "压缩补丁包");
        zipDirectory(patchDir, zipFile, (current, total) -> progress.update("ZIP", current, total,
                "压缩文件 " + current + " / " + total));

        PatchResult result = new PatchResult();
        result.setNewSourceType(newer.getTypeName());
        result.setOldSourceType(older.getTypeName());
        result.setNewRoot(newer.getRoot().toString());
        result.setOldRoot(older.getRoot().toString());
        result.setPatchDir(patchDir.toString());
        result.setZipFile(zipFile.toString());
        result.setManifestFile(manifestFile == null ? null : manifestFile.toString());
        result.setNewFileCount(newFiles.size());
        result.setOldFileCount(oldFiles.size());
        result.setAddedCount(added);
        result.setModifiedCount(modified);
        result.setDeletedCount(deleted);
        result.setUnchangedCount((long) newFiles.size() - added - modified);
        result.setLineEndingIgnoredCount(lineEndingIgnored);
        result.setClassNoiseIgnoredCount(classNoiseIgnored);
        result.setCopiedBytes(copiedBytes);
        result.setZipBytes(Files.size(zipFile));
        result.setDurationMs(System.currentTimeMillis() - startedAt);

        int limit = Math.max(properties.getMaxDetailSize(), 0);
        if (changes.size() > limit) {
            result.setChanges(new ArrayList<FileChange>(changes.subList(0, limit)));
            result.setDetailTruncated(true);
        } else {
            result.setChanges(changes);
        }

        log.info("补丁生成完成: 新增 {} 个, 修改 {} 个, 删除 {} 个, 仅行分隔符不同(已忽略) {} 个, "
                        + "class 编译差异(已忽略) {} 个, 输出 {}",
                added, modified, deleted, lineEndingIgnored, classNoiseIgnored, patchDir);
        return result;
    }

    // ------------------------------------------------------------------ 扫描

    private Map<String, Path> scan(Path root) throws IOException {
        final Map<String, Path> result = new TreeMap<String, Path>();
        Files.walkFileTree(root, Collections.<FileVisitOption>emptySet(), Integer.MAX_VALUE,
                new SimpleFileVisitor<Path>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (attrs.isRegularFile()) {
                            String relative = toRelative(root, file);
                            if (!isExcluded(relative)) {
                                result.put(relative, file);
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
        return result;
    }

    private String toRelative(Path root, Path file) {
        String relative = root.relativize(file).toString().replace('\\', '/');
        return relative;
    }

    private boolean isExcluded(String relative) {
        if (properties.getExcludes() == null || properties.getExcludes().isEmpty()) {
            return false;
        }
        for (String pattern : properties.getExcludes()) {
            if (pattern != null && !pattern.trim().isEmpty() && pathMatcher.match(pattern.trim(), relative)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 比对

    /**
     * 比对两个文件：
     * 1) 大小相同 → 逐字节比；
     * 2) 大小不同 + 文本文件 + 忽略行分隔符 → 去掉 CR 再比一次；
     * 3) 大小不同 + .class + 忽略编译噪音 → 规范化 class 结构再比一次。
     */
    private CompareResult compare(Path left, Path right, String relative) throws IOException {
        long size = Files.size(left);
        if (size == Files.size(right)) {
            return byteDifferent(left, right) ? CompareResult.DIFFERENT : CompareResult.SAME;
        }
        if (settingsService.isIgnoreLineEndings() && isTextFile(relative, left, right)
                && !differentIgnoringLineEndings(left, right)) {
            return CompareResult.SAME_BY_LINE_ENDINGS;
        }
        if (settingsService.isIgnoreClassCompileNoise() && isClassFile(relative)
                && ClassFileNoiseComparator.sameIgnoringCompileNoise(left, right)) {
            return CompareResult.SAME_BY_CLASS_NOISE;
        }
        return CompareResult.DIFFERENT;
    }

    private boolean isClassFile(String relative) {
        String name = relative;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        return name.lastIndexOf('.') > 0
                && "class".equals(name.substring(name.lastIndexOf('.') + 1).toLowerCase());
    }

    /** 逐字节比：完全相同返回 false，有任何不同返回 true */
    private boolean byteDifferent(Path left, Path right) throws IOException {
        try (InputStream in1 = Files.newInputStream(left); InputStream in2 = Files.newInputStream(right)) {
            byte[] buffer1 = new byte[8192];
            byte[] buffer2 = new byte[8192];
            int read1;
            while ((read1 = in1.read(buffer1)) != -1) {
                int read2 = 0;
                while (read2 < read1) {
                    int once = in2.read(buffer2, read2, read1 - read2);
                    if (once == -1) {
                        return true;
                    }
                    read2 += once;
                }
                for (int i = 0; i < read1; i++) {
                    if (buffer1[i] != buffer2[i]) {
                        return true;
                    }
                }
            }
            return in2.read(buffer2) != -1;
        }
    }

    /** 忽略 CR 字节后再逐字节比：只有行分隔符不同的文件返回 false（视为内容相同） */
    private boolean differentIgnoringLineEndings(Path left, Path right) throws IOException {
        try (InputStream in1 = new BufferedInputStream(Files.newInputStream(left));
             InputStream in2 = new BufferedInputStream(Files.newInputStream(right))) {
            int b1 = nextNonCr(in1);
            int b2 = nextNonCr(in2);
            while (b1 != -1 && b2 != -1) {
                if (b1 != b2) {
                    return true;
                }
                b1 = nextNonCr(in1);
                b2 = nextNonCr(in2);
            }
            return b1 != b2;
        }
    }

    private int nextNonCr(InputStream in) throws IOException {
        int value = in.read();
        while (value == '\r') {
            value = in.read();
        }
        return value;
    }

    /**
     * 判断是不是文本文件：
     * 1) 后缀在「视为文本的后缀」列表里（页面设置里的值，默认值来自 application.yml）→ 文本；
     * 2) 后缀在明确的二进制列表里（.class / .jar 等）→ 二进制，永远逐字节比；
     * 3) 其余未知后缀只在文件不大、且两边前 4KB 都没有 NUL 字节时按文本处理。
     */
    private boolean isTextFile(String relative, Path left, Path right) {
        String name = relative;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        String extension = dot > 0 ? name.substring(dot + 1).toLowerCase() : "";

        List<String> texts = settingsService.getTextExtensions();
        if (!extension.isEmpty()) {
            if (texts != null && texts.contains(extension)) {
                return true;
            }
            if (BINARY_EXTENSIONS.contains(extension)) {
                return false;
            }
        }
        try {
            if (Files.size(left) > UNKNOWN_EXT_TEXT_MAX_SIZE || Files.size(right) > UNKNOWN_EXT_TEXT_MAX_SIZE) {
                return false;
            }
        } catch (IOException e) {
            return false;
        }
        return !hasNulByte(left) && !hasNulByte(right);
    }

    private boolean hasNulByte(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] head = new byte[TEXT_SNIFF_BYTES];
            int read = in.read(head);
            for (int i = 0; i < read; i++) {
                if (head[i] == 0) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    // ------------------------------------------------------------------ 输出

    /**
     * 输出目录：请求里留空时默认与新版本来源放在同一个目录（war 包则是包所在目录）。
     */
    private Path resolveOutputDir(String outputDir, Path newSource) throws IOException {
        String raw = outputDir == null ? "" : outputDir.trim();
        Path dir;
        if (raw.isEmpty()) {
            Path parent = newSource.toAbsolutePath().normalize().getParent();
            if (parent == null) {
                throw new IllegalArgumentException("无法推断输出目录，请手动指定");
            }
            dir = parent;
        } else {
            dir = Paths.get(raw).toAbsolutePath().normalize();
        }
        if (Files.exists(dir) && !Files.isDirectory(dir)) {
            throw new IllegalArgumentException("输出目录不是文件夹: " + dir);
        }
        Files.createDirectories(dir);
        return dir;
    }

    /**
     * 补丁名称：用户填了就用用户的，留空则默认「旧版本名称-patch」。
     * 文件夹取目录名，war/zip/jar 取去掉后缀的文件名。
     */
    private String resolvePatchName(String patchName, Path oldSource) {
        String base = patchName == null ? "" : patchName.trim();
        if (base.isEmpty()) {
            String oldName = oldSourceFileName(oldSource);
            base = oldName.isEmpty() ? "patch" : oldName + "-patch";
        }
        return base.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private String oldSourceFileName(Path oldSource) {
        if (oldSource == null || oldSource.getFileName() == null) {
            return "";
        }
        String name = oldSource.getFileName().toString();
        int dot = name.lastIndexOf('.');
        // 只在后缀看起来是压缩包时才去掉，避免把目录名里的点误伤
        if (dot > 0 && Files.isRegularFile(oldSource)) {
            name = name.substring(0, dot);
        }
        return name.trim();
    }


    private Path createPatchDir(Path outputDir, String baseName) throws IOException {
        String stamp = LocalDateTime.now().format(TIME_FORMAT);
        Path patchDir = outputDir.resolve(baseName + "-" + stamp);
        int index = 1;
        while (Files.exists(patchDir)) {
            patchDir = outputDir.resolve(baseName + "-" + stamp + "-" + index);
            index++;
        }
        Files.createDirectories(patchDir);
        return patchDir;
    }

    private Path toRelativePath(String relative) {
        // 统一用 / 分隔的相对路径转换成当前平台的 Path
        String[] parts = relative.split("/");
        Path path = Paths.get(parts[0]);
        for (int i = 1; i < parts.length; i++) {
            path = path.resolve(parts[i]);
        }
        return path;
    }

    private Path writeManifest(Path patchDir, PatchRequest request, ResolvedSource newer, ResolvedSource older,
                               List<FileChange> changes, int added, int modified, int deleted,
                               long lineEndingIgnored, long classNoiseIgnored) throws IOException {
        Path manifest = patchDir.resolve("patch-manifest.txt");
        List<String> lines = new ArrayList<String>();
        lines.add("补丁清单");
        lines.add("生成时间: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        lines.add("新版本来源: " + newer.getSource() + " [" + newer.getTypeName() + "]");
        lines.add("旧版本来源: " + older.getSource() + " [" + older.getTypeName() + "]");
        lines.add("新增: " + added + " 个，修改: " + modified + " 个，删除: " + deleted + " 个");
        if (lineEndingIgnored > 0) {
            lines.add("仅行分隔符不同(CRLF/LF)，已忽略: " + lineEndingIgnored + " 个");
        }
        if (classNoiseIgnored > 0) {
            lines.add("class 只差编译信息(调试信息/@Generated/常量池顺序)，已忽略: " + classNoiseIgnored + " 个");
        }
        lines.add("");
        lines.add("文件结构与被比较的来源保持一致，可直接覆盖到旧版本部署目录（或重新打包）。");
        lines.add("");
        lines.add("== 新增 / 修改 ==");
        for (FileChange change : changes) {
            if (change.getType() != ChangeType.DELETED) {
                lines.add("[" + change.getType().getLabel() + "] " + change.getPath()
                        + "  (" + change.getNewSize() + " bytes)");
            }
        }
        if (deleted > 0) {
            lines.add("");
            lines.add("== 旧版本中存在、新版本已删除（需人工确认是否清理） ==");
            for (FileChange change : changes) {
                if (change.getType() == ChangeType.DELETED) {
                    lines.add("[删除] " + change.getPath() + "  (" + change.getOldSize() + " bytes)");
                }
            }
        }
        Files.write(manifest, lines, UTF8);
        return manifest;
    }

    private void zipDirectory(Path sourceDir, Path zipFile, ZipProgressListener listener) throws IOException {
        List<Path> entries = new ArrayList<Path>();
        Files.walkFileTree(sourceDir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    entries.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(entries);
        long total = entries.size();
        long current = 0;
        try (ZipOutputStream zos = new ZipOutputStream(
                new BufferedOutputStream(Files.newOutputStream(zipFile)), UTF8)) {
            byte[] buffer = new byte[8192];
            for (Path file : entries) {
                String name = sourceDir.relativize(file).toString().replace('\\', '/');
                ZipEntry entry = new ZipEntry(name);
                zos.putNextEntry(entry);
                try (InputStream in = Files.newInputStream(file)) {
                    int len;
                    while ((len = in.read(buffer)) != -1) {
                        zos.write(buffer, 0, len);
                    }
                }
                zos.closeEntry();
                current++;
                listener.onProgress(current, total);
            }
        }
    }

    private interface ZipProgressListener {

        void onProgress(long current, long total);
    }
}
