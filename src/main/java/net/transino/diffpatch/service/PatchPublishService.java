package net.transino.diffpatch.service;

import net.transino.diffpatch.domain.PublishEntry;
import net.transino.diffpatch.domain.PublishReport;
import net.transino.diffpatch.service.source.ZipArchive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 补丁发布服务：
 *
 * <ol>
 *   <li>打开补丁（zip / war / jar 包先解压到临时目录，补丁目录直接用）；</li>
 *   <li>读取补丁目录里的 {@code patch-manifest.txt} 清单，逐条与补丁包实际文件核对：
 *   清单列了但包里没有、包里有但清单没列、大小对不上，都算不一致，不发布；</li>
 *   <li>校验通过后把新增 / 修改 / 版本变化的文件覆盖到目标部署目录，清单里标注删除的文件从目标目录删掉，
 *   最后列出本次替换、新增、删除了哪些文件。</li>
 * </ol>
 */
@Service
public class PatchPublishService {

    private static final Logger log = LoggerFactory.getLogger(PatchPublishService.class);

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static final String MANIFEST_NAME = "patch-manifest.txt";

    /**
     * 清单条目行：
     * <pre>
     * [新增] WEB-INF/lib/x.jar  (120 bytes)
     * [修改] WEB-INF/classes/A.class  (345 bytes)
     * [版本变化] WEB-INF/lib/demo-1.2.0.jar  (959 bytes)  ← WEB-INF/lib/demo-1.0.0.jar (957 bytes)  （1.0.0 → 1.2.0，升级）
     * [删除] WEB-INF/classes/Old.class  (111 bytes)
     * </pre>
     */
    private static final Pattern ENTRY_PATTERN = Pattern.compile(
            "^\\[(新增|修改|版本变化|删除)\\]\\s+(\\S.*?)\\s+\\((\\d+) bytes\\)"
                    + "(?:\\s+←\\s+(\\S.*?)\\s+\\((\\d+) bytes\\))?(?:\\s+（.*）)?\\s*$");

    private static final String SECTION_PATCHABLE = "新增 / 修改 / 版本变化";
    private static final String SECTION_DELETED = "旧版本中存在、新版本已删除";

    /** 打开后的补丁根目录：可能是用户选的目录，也可能是解压出来的临时目录 */
    private static final class PatchRoot {
        final Path dir;
        final boolean temporary;

        PatchRoot(Path dir, boolean temporary) {
            this.dir = dir;
            this.temporary = temporary;
        }
    }

    /** 只做清单校验，不落盘、不碰目标目录；目标路径非空时顺带判断程序是否已是最新 */
    public PublishReport validate(String patchPath, String targetPath) {
        PublishReport report = new PublishReport();
        report.setPatchPath(patchPath);
        report.setTargetPath(targetPath);
        PatchRoot root = openPatch(patchPath);
        try {
            fillManifest(report, root.dir);
            if (!report.isOk()) {
                return report;
            }
            try {
                verifyAgainstPackage(report, root.dir);
            } catch (IOException e) {
                report.setOk(false);
                report.setMessage("扫描补丁包失败: " + e.getMessage());
                return report;
            }
            if (report.isOk() && targetPath != null && !targetPath.trim().isEmpty()) {
                assessUpToDate(report, root.dir, targetPath);
            }
            return report;
        } finally {
            cleanup(root);
        }
    }

    /** 先按清单校验，一致后才发布到目标目录；不一致直接返回失败结果，不做任何覆盖 / 删除 */
    public PublishReport deploy(String patchPath, String targetPath) {
        PublishReport report = validate(patchPath, targetPath);
        report.setTargetPath(targetPath);
        if (!report.isOk()) {
            return report;
        }
        // 目标目录已经和补丁内容一致：不重复发布，也不改动目标目录
        if (report.isUpToDate()) {
            report.setMessage("无需发布补丁，程序已是最新的，重复发布不会再改动文件。");
            log.info("补丁无需发布: 目标 {} 已是最新，跳过部署", targetPath);
            return report;
        }
        Path target = resolveTarget(targetPath);
        PatchRoot root = openPatch(patchPath);
        try {
            Map<String, Path> packageFiles = scanPackage(root.dir);
            for (PublishEntry entry : report.getPatchable()) {
                Path source = packageFiles.get(entry.getPath());
                if (source == null) {
                    // 校验阶段已拦住，这里兜底：不要把缺文件的条目当成新增写进去
                    report.getMissingInPackage().add(entry.getType() + " " + entry.getPath() + "：补丁包里找不到");
                    continue;
                }
                Path dest = target.resolve(toRelative(entry.getPath()));
                boolean existed = Files.isRegularFile(dest);
                long oldSize = existed ? Files.size(dest) : entry.getOldSize();
                if (dest.getParent() != null) {
                    Files.createDirectories(dest.getParent());
                }
                Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
                // 版本变化属于旧制品升级替换，统一归入「替换」；其它类型按目标目录里原本有没有来区分新增 / 替换
                if ("UPGRADED".equals(entry.getType()) || existed) {
                    entry.setStatus("REPLACED");
                    entry.setOldSize(oldSize);
                    report.getReplaced().add(entry);
                } else {
                    entry.setStatus("ADDED");
                    report.getAdded().add(entry);
                }
                // 版本变化：新 jar 已复制，旧 jar 需要从目标目录清掉
                if ("UPGRADED".equals(entry.getType()) && entry.getOldPath() != null) {
                    Path oldDest = target.resolve(toRelative(entry.getOldPath()));
                    if (Files.isRegularFile(oldDest)) {
                        Files.delete(oldDest);
                        entry.setNote("旧文件 " + entry.getOldPath() + " 已删除");
                    }
                }
            }

            for (PublishEntry entry : report.getDeletedEntries()) {
                Path dest = target.resolve(toRelative(entry.getPath()));
                if (Files.isRegularFile(dest)) {
                    Files.delete(dest);
                    entry.setStatus("DELETED");
                    report.getDeleted().add(entry);
                } else {
                    entry.setStatus("ABSENT");
                    entry.setNote("目标目录里原本就没有这个文件");
                    report.getAbsent().add(entry);
                }
            }

            pruneEmptyDirectories(target);
            report.setOk(true);
            report.setMessage("发布完成：新增 " + report.getAddedCount() + " 个，替换 " + report.getReplacedCount()
                    + " 个，删除 " + report.getDeletedCount() + " 个"
                    + (report.getAbsentCount() > 0 ? "（另有 " + report.getAbsentCount() + " 个清单删除项原本已不存在）" : ""));
            log.info("补丁发布完成: 补丁 {} -> 目标 {}，新增 {}，替换 {}，删除 {}，已不存在 {}",
                    patchPath, target, report.getAddedCount(), report.getReplacedCount(),
                    report.getDeletedCount(), report.getAbsentCount());
            return report;
        } catch (IOException e) {
            log.warn("发布补丁失败: {}", e.getMessage(), e);
            report.setOk(false);
            report.setMessage("发布过程中出错：" + e.getMessage());
            return report;
        } finally {
            cleanup(root);
        }
    }

    // ------------------------------------------------------------------ 清单解析

    /** 读取并解析清单；清单缺失或读不出来时直接在 report 里标成不通过 */
    private void fillManifest(PublishReport report, Path rootDir) {
        Path manifest = rootDir.resolve(MANIFEST_NAME);
        if (!Files.isRegularFile(manifest)) {
            report.setOk(false);
            report.setMessage("补丁里没有 " + MANIFEST_NAME + " 清单，无法按清单校验，发布已中止。"
                    + "请用本工具重新生成补丁，并在设置里保持「生成 patch-manifest.txt 清单」开启。");
            return;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(manifest, UTF8);
        } catch (IOException e) {
            report.setOk(false);
            report.setMessage("读取补丁清单失败: " + e.getMessage());
            return;
        }
        // 个别编辑器 / 工具写出的清单会带 UTF-8 BOM，剥掉，避免首行标题匹配不上
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i) != null && !lines.get(i).trim().isEmpty()) {
                lines.set(i, lines.get(i).replace("\uFEFF", ""));
                break;
            }
        }

        String section = "";
        List<String> summaryLines = new ArrayList<String>();
        for (String rawLine : lines) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("==")) {
                if (line.contains(SECTION_PATCHABLE)) {
                    section = "patchable";
                } else if (line.contains(SECTION_DELETED)) {
                    section = "deleted";
                } else {
                    section = "other";
                }
                continue;
            }
            if (section.isEmpty()) {
                // 清单头部：标题之外的说明行收起来给页面展示
                if (!"补丁清单".equals(line)) {
                    summaryLines.add(line);
                }
                continue;
            }
            if ("other".equals(section)) {
                continue;
            }
            PublishEntry entry = parseEntry(line);
            if (entry == null) {
                continue;
            }
            if ("deleted".equals(section)) {
                report.getDeletedEntries().add(entry);
            } else {
                report.getPatchable().add(entry);
            }
        }
        report.setManifestSummary(String.join("；", summaryLines));
        report.setOk(true);
    }

    /** 解析一条清单记录；格式对不上返回 null（说明行、空行等跳过） */
    private PublishEntry parseEntry(String line) {
        Matcher matcher = ENTRY_PATTERN.matcher(line);
        if (!matcher.matches()) {
            return null;
        }
        String badge = matcher.group(1);
        String path = matcher.group(2).trim();
        long newSize = Long.parseLong(matcher.group(3));
        String oldPath = matcher.group(4) == null ? null : matcher.group(4).trim();
        long oldSize = matcher.group(5) == null ? -1L : Long.parseLong(matcher.group(5));
        String type;
        if ("新增".equals(badge)) {
            type = "ADDED";
        } else if ("修改".equals(badge)) {
            type = "MODIFIED";
        } else if ("版本变化".equals(badge)) {
            type = "UPGRADED";
        } else {
            type = "DELETED";
        }
        PublishEntry entry = new PublishEntry(normalize(path), type, newSize, oldSize);
        entry.setOldPath(oldPath == null ? null : normalize(oldPath));
        return entry;
    }

    // ------------------------------------------------------------------ 校验

    /** 清单条目与补丁包实际文件双向核对 */
    private void verifyAgainstPackage(PublishReport report, Path rootDir) throws IOException {
        Map<String, Path> packageFiles = scanPackage(rootDir);
        Set<String> manifestPaths = new HashSet<String>();
        for (PublishEntry entry : report.getPatchable()) {
            manifestPaths.add(entry.getPath());
            if (!checkPath(report, entry)) {
                continue;
            }
            Path file = packageFiles.get(entry.getPath());
            if (file == null) {
                report.getMissingInPackage().add(labelOf(entry.getType()) + " " + entry.getPath()
                        + "：清单里有，但补丁包里找不到");
                continue;
            }
        }
        for (PublishEntry entry : report.getDeletedEntries()) {
            checkPath(report, entry);
        }
        for (Map.Entry<String, Path> item : packageFiles.entrySet()) {
            String rel = item.getKey();
            if (!manifestPaths.contains(rel)) {
                report.getExtraInPackage().add(rel + "：补丁包里有，但清单里没有列");
                continue;
            }
            PublishEntry matched = null;
            for (PublishEntry entry : report.getPatchable()) {
                if (entry.getPath().equals(rel)) {
                    matched = entry;
                    break;
                }
            }
            if (matched != null) {
                long actual = Files.size(item.getValue());
                if (actual != matched.getNewSize()) {
                    report.getSizeMismatch().add(rel + "：清单记录 " + matched.getNewSize()
                            + " 字节，补丁包实际 " + actual + " 字节");
                }
            }
        }
        boolean ok = report.getMissingInPackage().isEmpty()
                && report.getExtraInPackage().isEmpty()
                && report.getSizeMismatch().isEmpty()
                && report.getInvalidPaths().isEmpty();
        report.setOk(ok);
        report.setMessage(ok
                ? "清单与补丁包一致（新增 / 修改 / 版本变化 " + report.getPatchable().size()
                        + " 个，删除 " + report.getDeletedEntries().size() + " 个），可以发布"
                : "清单与补丁包不一致，已中止发布，没有改动目标目录");
    }

    /** 清单里的路径是否落在目标目录内；不合法时记进 invalidPaths，返回 false */
    private boolean checkPath(PublishReport report, PublishEntry entry) {
        try {
            toRelative(entry.getPath());
            if (entry.getOldPath() != null) {
                toRelative(entry.getOldPath());
            }
            return true;
        } catch (IllegalArgumentException e) {
            report.getInvalidPaths().add(labelOf(entry.getType()) + " " + entry.getPath() + "：" + e.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------------ 目标状态比对

    /**
     * 对比补丁包内容与目标部署目录的当前状态：
     * 新增 / 修改文件在目标里已存在且内容一致、版本变化的新 jar 已落地且旧 jar 已清理、
     * 删除项在目标里已经不存在，即认为程序已是最新，不需要重复发布。
     */
    private void assessUpToDate(PublishReport report, Path patchDir, String targetPath) {
        Path target;
        Map<String, Path> packageFiles;
        try {
            target = resolveTarget(targetPath);
            packageFiles = scanPackage(patchDir);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("比对目标目录状态失败，按需要发布处理: {}", e.getMessage());
            return;
        }
        boolean latest = true;
        for (PublishEntry entry : report.getPatchable()) {
            Path source = packageFiles.get(entry.getPath());
            Path dest = target.resolve(toRelative(entry.getPath()));
            if (source == null) {
                latest = false;
                continue;
            }
            boolean contentMatch;
            try {
                contentMatch = Files.isRegularFile(dest) && sameContent(source, dest);
            } catch (IOException e) {
                contentMatch = false;
            }
            if (!contentMatch) {
                latest = false;
                continue;
            }
            // 版本变化：新 jar 内容一致，还要确认旧 jar 已被清掉
            if ("UPGRADED".equals(entry.getType()) && entry.getOldPath() != null) {
                Path oldDest = target.resolve(toRelative(entry.getOldPath()));
                if (Files.isRegularFile(oldDest)) {
                    latest = false;
                }
            }
        }
        for (PublishEntry entry : report.getDeletedEntries()) {
            Path dest = target.resolve(toRelative(entry.getPath()));
            if (Files.isRegularFile(dest)) {
                latest = false;
            }
        }
        report.setUpToDate(latest);
        if (latest) {
            report.setMessage("无需发布补丁，程序已是最新的，重复发布不会再改动文件。");
        }
    }

    /** 两个文件内容是否一致：先比大小，再比 SHA-256；哈希算不出来时退回字节比较 */
    private boolean sameContent(Path a, Path b) throws IOException {
        try {
            if (Files.size(a) != Files.size(b)) {
                return false;
            }
            return sha256(a).equals(sha256(b));
        } catch (NoSuchAlgorithmException e) {
            return java.util.Arrays.equals(Files.readAllBytes(a), Files.readAllBytes(b));
        }
    }

    private String sha256(Path file) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[8192];
        try (java.io.InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    // ------------------------------------------------------------------ 补丁打开 / 扫描

    /** 打开补丁来源：目录直接用；zip / war / jar 解压到临时目录；包内只有一层包裹目录时自动下沉一层 */
    private PatchRoot openPatch(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("补丁路径为空");
        }
        Path source = Paths.get(raw.trim()).toAbsolutePath().normalize();
        if (!Files.exists(source)) {
            throw new IllegalArgumentException("补丁路径不存在: " + source);
        }
        if (Files.isDirectory(source)) {
            try {
                return new PatchRoot(findPatchRoot(source), false);
            } catch (IOException e) {
                throw new IllegalArgumentException("读取补丁目录失败: " + e.getMessage(), e);
            }
        }
        String name = source.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".zip") || name.endsWith(".war") || name.endsWith(".jar")) {
            Path work = null;
            try {
                work = createTempDir();
                ZipArchive.extract(source, work);
                return new PatchRoot(findPatchRoot(work), true);
            } catch (IOException e) {
                cleanup(new PatchRoot(work, work != null));
                throw new IllegalArgumentException("解压补丁包失败: " + e.getMessage(), e);
            }
        }
        throw new IllegalArgumentException("不支持的补丁格式: " + source + "（请选择补丁 zip 包或补丁目录）");
    }

    /** 根目录没有清单、但只有一个子目录（外层多套了一层目录）时，进到那一层再找清单 */
    private Path findPatchRoot(Path dir) throws IOException {
        if (Files.isRegularFile(dir.resolve(MANIFEST_NAME))) {
            return dir;
        }
        List<Path> children = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                children.add(child);
            }
        }
        if (children.size() == 1 && Files.isDirectory(children.get(0))) {
            Path child = children.get(0);
            if (Files.isRegularFile(child.resolve(MANIFEST_NAME))) {
                return child;
            }
        }
        return dir;
    }

    /** 扫描补丁包里的全部普通文件，返回 相对路径 -> 实际文件 */
    private Map<String, Path> scanPackage(Path root) throws IOException {
        final Map<String, Path> result = new LinkedHashMap<String, Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    String rel = root.relativize(file).toString().replace('\\', '/');
                    if (!MANIFEST_NAME.equals(rel)) {
                        result.put(rel, file);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return result;
    }

    private Path resolveTarget(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("程序路径（目标部署目录）为空");
        }
        Path target = Paths.get(raw.trim()).toAbsolutePath().normalize();
        if (!Files.isDirectory(target)) {
            throw new IllegalArgumentException("程序路径不存在或不是文件夹: " + target);
        }
        return target;
    }

    /** 发布删除文件后，清掉目标目录里变空的子目录（目标根目录本身保留） */
    private void pruneEmptyDirectories(Path target) throws IOException {
        Files.walkFileTree(target, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                if (dir.equals(target)) {
                    return FileVisitResult.CONTINUE;
                }
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                    if (!stream.iterator().hasNext()) {
                        Files.delete(dir);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String normalize(String path) {
        String value = path == null ? "" : path.trim().replace('\\', '/');
        while (value.startsWith("./")) {
            value = value.substring(2);
        }
        return value;
    }

    private static String labelOf(String type) {
        if ("ADDED".equals(type)) {
            return "新增";
        }
        if ("MODIFIED".equals(type)) {
            return "修改";
        }
        if ("UPGRADED".equals(type)) {
            return "版本变化";
        }
        if ("DELETED".equals(type)) {
            return "删除";
        }
        return type;
    }

    private static Path toRelative(String relative) {
        String normalized = normalize(relative);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("清单里的路径为空");
        }
        // 清单来自补丁包，可能被人工改过：绝对路径 / 盘符 / .. 一律拒绝，避免写到目标目录之外
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("清单里的路径不能是绝对路径: " + relative);
        }
        Path path = null;
        String[] parts = normalized.split("/");
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                throw new IllegalArgumentException("清单里的路径不能跳出目标目录: " + relative);
            }
            path = path == null ? Paths.get(part) : path.resolve(part);
        }
        if (path == null) {
            throw new IllegalArgumentException("清单里的路径为空: " + relative);
        }
        return path;
    }

    private static Path createTempDir() throws IOException {
        return Files.createTempDirectory("diff-patch-publish-");
    }

    private void cleanup(PatchRoot root) {
        if (root == null || !root.temporary) {
            return;
        }
        try {
            Files.walkFileTree(root.dir, new SimpleFileVisitor<Path>() {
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
            log.warn("补丁临时目录清理失败: {}", root.dir, e);
        }
    }
}
