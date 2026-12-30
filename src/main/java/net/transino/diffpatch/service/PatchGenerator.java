package net.transino.diffpatch.service;

import net.transino.diffpatch.config.DiffPatchProperties;
import net.transino.diffpatch.config.SettingsService;
import net.transino.diffpatch.domain.ChangeType;
import net.transino.diffpatch.domain.DiffSummary;
import net.transino.diffpatch.domain.FileChange;
import net.transino.diffpatch.domain.IgnoredFile;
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
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
    public static final List<String> BINARY_EXTENSIONS = Collections.unmodifiableList(Arrays.asList(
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

        // 校验：两边第一层目录 / 文件完全不相同 → 直接终止，避免把两个不相干的工程硬比
        sourceResolver.ensureSameTopLevel(newer.getRoot(), older.getRoot());

        progress.update("SCAN", 0, 0, "扫描新版本文件");
        Map<String, Path> newFiles = scan(newer.getRoot());
        progress.update("SCAN", 0, 0, "扫描旧版本文件");
        Map<String, Path> oldFiles = scan(older.getRoot());

        List<FileChange> changes = new ArrayList<FileChange>();
        List<IgnoredFile> ignoredFiles = new ArrayList<IgnoredFile>();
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
            } else {
                CompareResult outcome = compare(newFile, oldFile, relative);
                if (outcome == CompareResult.DIFFERENT) {
                    changes.add(new FileChange(relative, ChangeType.MODIFIED, newSize, Files.size(oldFile)));
                } else if (outcome == CompareResult.SAME_BY_LINE_ENDINGS) {
                    // 大小不同却判定为相同 → 只差行分隔符，记录下来方便核对
                    lineEndingIgnored++;
                    ignoredFiles.add(new IgnoredFile(relative, Files.size(oldFile), newSize, IgnoredFile.LINE_ENDING));
                } else if (outcome == CompareResult.SAME_BY_CLASS_NOISE) {
                    // .class 只差编译噪音（调试信息 / @Generated / 常量池顺序）
                    classNoiseIgnored++;
                    ignoredFiles.add(new IgnoredFile(relative, Files.size(oldFile), newSize, IgnoredFile.CLASS_NOISE));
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
            }
        }

        Collections.sort(ignoredFiles, (a, b) -> a.getPath().compareTo(b.getPath()));

        // 识别「jar 包版本变化」：同一目录下同一 artifact 的旧 jar 消失、新版本 jar 出现 → 算修改，不算新增/删除
        int upgraded = pairJarUpgrades(changes);

        // 设置里勾选了「排除配置文件后缀」：这些文件的差异不进补丁，单独归为「已排除」（只在清单里提示）
        applyConfigExclusions(changes);

        Collections.sort(changes, (a, b) -> a.getPath().compareTo(b.getPath()));

        // 页面上手动排除的路径（单个文件 / 整个目录）：照常比对、照样出现在差异树里，但不写进补丁
        int manualExcluded = applyManualExclusions(changes, request.getExcludedPaths(), request.getIncludedPaths());

        // 配对之后再统一统计（版本变化计入修改；两类「已排除」分开算）
        int added = 0;
        int modified = 0;
        int deleted = 0;
        int jarUpgrade = 0;
        int jarDowngrade = 0;
        int excludedConfig = 0;
        int excludedManual = 0;
        long excludedInNew = 0L;
        for (FileChange change : changes) {
            ChangeType type = change.getType();
            if (type == ChangeType.ADDED) {
                added++;
            } else if (type == ChangeType.DELETED) {
                deleted++;
            } else if (type == ChangeType.EXCLUDED) {
                if ("manual".equals(change.getExcludeReason())) {
                    excludedManual++;
                } else {
                    excludedConfig++;
                }
                if (change.getExcludedFrom() != ChangeType.DELETED) {
                    // 新版本里有这个文件，但它既不进补丁也不算「未变化」
                    excludedInNew++;
                }
            } else {
                // MODIFIED 和 UPGRADED 都算修改
                modified++;
                if (type == ChangeType.UPGRADED) {
                    if ("upgrade".equals(change.getVersionDirection())) {
                        jarUpgrade++;
                    } else if ("downgrade".equals(change.getVersionDirection())) {
                        jarDowngrade++;
                    }
                }
            }
        }
        long unchanged = (long) newFiles.size() - added - modified - excludedInNew;

        // 为每条差异补上新旧 SHA-256，页面点开文件时可以直接对比
        fillHashes(changes, newFiles, oldFiles, progress);

        int patchFileCount = added + modified;
        int maxPatchFiles = settingsService.getMaxPatchFiles();
        boolean limitExceeded = patchFileCount > maxPatchFiles;
        if (request.isWritePatch() && limitExceeded) {
            throw new PatchLimitExceededException("本次差异文件 " + patchFileCount + " 个，超过最大补丁文件数量 "
                    + maxPatchFiles + " 个。如果补丁文件太多建议升级版本，或联系项目作者郏高阳。",
                    new DiffSummary(newFiles.size(), oldFiles.size(), added, modified, deleted, unchanged, upgraded,
                            excludedConfig + excludedManual, jarUpgrade, jarDowngrade));
        }

        // 只做「文件差异」时不建目录、不写文件、不压 zip；确认排除结果后再点「生成补丁」才落盘
        Path patchDir = null;
        Path zipFile = null;
        Path manifestFile = null;
        long copiedBytes = 0L;
        long copied = 0L;
        if (request.isWritePatch()) {
            Path outputDir = resolveOutputDir(request.getOutputDir(), newer.getSource());
            String baseName = resolvePatchName(request.getPatchName(), older.getSource());
            patchDir = createPatchDir(outputDir, baseName);
            zipFile = outputDir.resolve(patchDir.getFileName().toString() + ".zip");

            progress.update("COPY", 0, changes.size(), "写入差异文件");
            long copyTotal = patchFileCount;
            for (FileChange change : changes) {
                if (!change.getType().isPatchable()) {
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

            if (settingsService.isManifestEnabled()) {
                progress.update("COPY", copyTotal, copyTotal, "生成补丁清单");
                manifestFile = writeManifest(patchDir, request, newer, older, changes, added, modified, deleted,
                        upgraded, excludedConfig, excludedManual, jarUpgrade, jarDowngrade,
                        ignoredFiles);
            }

            // 一个目录里的差异全被排掉了就不该在补丁里留空目录：从下往上清一遍
            pruneEmptyDirectories(patchDir);

            progress.update("ZIP", 0, copied + (manifestFile == null ? 0 : 1), "压缩补丁包");
            zipDirectory(patchDir, zipFile, (current, total) -> progress.update("ZIP", current, total,
                    "压缩文件 " + current + " / " + total));
        }

        PatchResult result = new PatchResult();
        result.setPreview(!request.isWritePatch());
        result.setNewSourceType(newer.getTypeName());
        result.setOldSourceType(older.getTypeName());
        result.setNewRoot(newer.getRoot().toString());
        result.setOldRoot(older.getRoot().toString());
        result.setPatchDir(patchDir == null ? null : patchDir.toString());
        result.setZipFile(zipFile == null ? null : zipFile.toString());
        result.setManifestFile(manifestFile == null ? null : manifestFile.toString());
        result.setNewFileCount(newFiles.size());
        result.setOldFileCount(oldFiles.size());
        result.setAddedCount(added);
        result.setModifiedCount(modified);
        result.setDeletedCount(deleted);
        result.setUpgradedCount(upgraded);
        result.setJarUpgradeCount(jarUpgrade);
        result.setJarDowngradeCount(jarDowngrade);
        result.setExcludedCount(excludedConfig);
        result.setManualExcludedCount(excludedManual);
        result.setPatchFileCount(patchFileCount);
        result.setLimitExceeded(limitExceeded);
        result.setUnchangedCount(unchanged);
        result.setLineEndingIgnoredCount(lineEndingIgnored);
        result.setClassNoiseIgnoredCount(classNoiseIgnored);
        result.setIgnoredFiles(ignoredFiles);
        result.setCopiedBytes(copiedBytes);
        result.setZipBytes(zipFile == null ? 0L : Files.size(zipFile));
        result.setDurationMs(System.currentTimeMillis() - startedAt);

        // 明细返回给页面时按条数截断，但截断顺序要「先保新增 / 修改，删除排最后」：
        // 删除项往往成千上万（尤其是旧包里残留的运行时临时文件），如果按路径顺序直接切前 N 条，
        // 会被删除项吃满名额，把用户真正要看的修改项全挤掉（页面统计 59、树里只剩 15 就是这个问题）。
        int limit = Math.max(properties.getMaxDetailSize(), 0);
        List<FileChange> patchableChanges = new ArrayList<FileChange>();
        List<FileChange> deletedChanges = new ArrayList<FileChange>();
        for (FileChange change : changes) {
            if (change.getType() == ChangeType.DELETED) {
                deletedChanges.add(change);
            } else {
                patchableChanges.add(change);
            }
        }
        boolean truncated = false;
        List<FileChange> keptPatchable = patchableChanges;
        if (keptPatchable.size() > limit) {
            keptPatchable = new ArrayList<FileChange>(patchableChanges.subList(0, limit));
            truncated = true;
        }
        int room = limit - keptPatchable.size();
        int keptDeleted = Math.min(deletedChanges.size(), Math.max(room, 0));
        if (keptDeleted < deletedChanges.size()) {
            truncated = true;
        }
        List<FileChange> returned = new ArrayList<FileChange>(keptPatchable);
        returned.addAll(deletedChanges.subList(0, keptDeleted));
        result.setChanges(returned);
        result.setDetailTruncated(truncated);
        result.setDetailDeletedOmitted(deletedChanges.size() - keptDeleted);

        log.info("{}完成: 新增 {} 个, 修改 {} 个（其中 jar 版本变化 {} 个：升级 {} / 降级 {}）, 删除 {} 个, "
                        + "已排除(配置文件) {} 个, 已排除(手动) {} 个, 仅行分隔符不同(已忽略) {} 个, "
                        + "class 编译差异(已忽略) {} 个, 输出 {}",
                request.isWritePatch() ? "补丁生成" : "文件差异比对",
                added, modified, upgraded, jarUpgrade, jarDowngrade, deleted, excludedConfig, excludedManual,
                lineEndingIgnored, classNoiseIgnored, request.isWritePatch() ? patchDir : "（未生成补丁）");
        return result;
    }

    // ------------------------------------------------------------------ jar 包版本升级识别

    /** 常见 Maven 分类器后缀；带这些后缀的 jar 只和带同样后缀的 jar 配对（避免把 sources 包配到主包上） */
    private static final List<String> JAR_CLASSIFIERS = Collections.unmodifiableList(Arrays.asList(
            "sources", "javadoc", "tests", "test-sources"));

    private static final Comparator<FileChange> JAR_PATH_ORDER = new Comparator<FileChange>() {
        @Override
        public int compare(FileChange a, FileChange b) {
            return a.getPath().compareTo(b.getPath());
        }
    };

    /** jar 文件名解析结果：目录 + artifact 名 + 版本 + 分类器 */
    static final class JarArtifact {

        final String dir;

        final String base;

        final String version;

        final String classifier;

        JarArtifact(String dir, String base, String version, String classifier) {
            this.dir = dir;
            this.base = base;
            this.version = version;
            this.classifier = classifier;
        }

        /** 配对用的 key：同目录 + 同 artifact + 同分类器 */
        String groupKey() {
            return dir + "|" + base.toLowerCase(Locale.ROOT) + "|" + classifier;
        }
    }

    /**
     * 解析 {@code xxx-1.2.3.jar}：版本号从「最后一个以数字开头的 - 分段」开始，所以
     * {@code bcprov-jdk15on-1.69.jar} 的 artifact 是 {@code bcprov-jdk15on}、版本是 {@code 1.69}；
     * {@code spring-expression-4.3.29.RELEASE.jar} 的 artifact 是 {@code spring-expression}、版本是 {@code 4.3.29.RELEASE}。
     * 不是 .jar 或解析不出 artifact/版本时返回 null。
     */
    static JarArtifact parseJarArtifact(String relativePath) {
        if (relativePath == null) {
            return null;
        }
        int slash = relativePath.lastIndexOf('/');
        String dir = slash >= 0 ? relativePath.substring(0, slash) : "";
        String name = slash >= 0 ? relativePath.substring(slash + 1) : relativePath;
        if (!name.toLowerCase(Locale.ROOT).endsWith(".jar") || name.length() <= 4) {
            return null;
        }
        String[] parts = name.substring(0, name.length() - 4).split("-");
        if (parts.length < 2) {
            return null;
        }
        int versionStart = -1;
        for (int i = parts.length - 1; i >= 1; i--) {
            String part = parts[i];
            if (!part.isEmpty() && Character.isDigit(part.charAt(0))) {
                versionStart = i;
                break;
            }
        }
        if (versionStart < 1) {
            return null;
        }
        StringBuilder base = new StringBuilder();
        for (int i = 0; i < versionStart; i++) {
            if (i > 0) {
                base.append('-');
            }
            base.append(parts[i]);
        }
        StringBuilder version = new StringBuilder();
        for (int i = versionStart; i < parts.length; i++) {
            if (i > versionStart) {
                version.append('-');
            }
            version.append(parts[i]);
        }
        if (base.length() == 0 || version.length() == 0) {
            return null;
        }
        String versionText = version.toString();
        String classifier = "";
        int dash = versionText.lastIndexOf('-');
        if (dash > 0) {
            String tail = versionText.substring(dash + 1).toLowerCase(Locale.ROOT);
            if (JAR_CLASSIFIERS.contains(tail)) {
                classifier = tail;
            }
        }
        return new JarArtifact(dir, base.toString(), versionText, classifier);
    }

    /**
     * 把「同一目录下同 artifact、版本号不同」的一对「新增 jar + 删除 jar」合并成一条「版本升级」：
     * 升级按修改处理（写补丁时复制新 jar），不再单独算新增和删除。
     *
     * @return 合并出的版本升级条数
     */
    private int pairJarUpgrades(List<FileChange> changes) {
        Map<String, List<FileChange>> addedGroups = new HashMap<String, List<FileChange>>();
        Map<String, List<FileChange>> deletedGroups = new HashMap<String, List<FileChange>>();

        for (FileChange change : changes) {
            JarArtifact artifact = parseJarArtifact(change.getPath());
            if (artifact == null) {
                continue;
            }
            if (change.getType() == ChangeType.ADDED) {
                group(addedGroups, artifact.groupKey()).add(change);
            } else if (change.getType() == ChangeType.DELETED) {
                group(deletedGroups, artifact.groupKey()).add(change);
            }
        }

        List<FileChange> consumed = new ArrayList<FileChange>();
        int paired = 0;
        for (Map.Entry<String, List<FileChange>> entry : addedGroups.entrySet()) {
            List<FileChange> deletedList = deletedGroups.get(entry.getKey());
            if (deletedList == null || deletedList.isEmpty()) {
                continue;
            }
            List<FileChange> addedList = new ArrayList<FileChange>(entry.getValue());
            Collections.sort(addedList, JAR_PATH_ORDER);
            Collections.sort(deletedList, JAR_PATH_ORDER);
            int count = Math.min(addedList.size(), deletedList.size());
            for (int i = 0; i < count; i++) {
                FileChange addedChange = addedList.get(i);
                FileChange deletedChange = deletedList.get(i);
                if (addedChange.getPath().equals(deletedChange.getPath())) {
                    continue;
                }
                addedChange.setType(ChangeType.UPGRADED);
                addedChange.setOldPath(deletedChange.getPath());
                addedChange.setOldSize(deletedChange.getOldSize());
                JarArtifact oldArtifact = parseJarArtifact(deletedChange.getPath());
                JarArtifact newArtifact = parseJarArtifact(addedChange.getPath());
                String oldVersion = oldArtifact == null ? null : oldArtifact.version;
                String newVersion = newArtifact == null ? null : newArtifact.version;
                addedChange.setOldVersion(oldVersion);
                addedChange.setNewVersion(newVersion);
                addedChange.setVersionDirection(versionDirection(oldVersion, newVersion));
                consumed.add(deletedChange);
                paired++;
                log.debug("jar 版本变化: {} -> {}（{} -> {}，{}）", deletedChange.getPath(), addedChange.getPath(),
                        oldVersion, newVersion, addedChange.getVersionDirection());
            }
        }
        if (!consumed.isEmpty()) {
            changes.removeAll(consumed);
        }
        if (paired > 0) {
            log.info("识别到 {} 组 jar 包版本变化（按修改处理，不单独算新增/删除）", paired);
        }
        return paired;
    }

    private List<FileChange> group(Map<String, List<FileChange>> groups, String key) {
        List<FileChange> list = groups.get(key);
        if (list == null) {
            list = new ArrayList<FileChange>();
            groups.put(key, list);
        }
        return list;
    }

    // ------------------------------------------------------------------ 排除配置文件后缀

    /**
     * 把命中设置里「排除配置文件后缀」的差异改成「已排除」：内容照样比对、照样统计，但不写进补丁。
     * 这类文件（config.properties / redis.properties / application.yml 等）在真实部署环境里常被现场改过，
     * 直接覆盖会把生产配置冲掉，所以默认不放进补丁，只在清单里提示需要人工合并。
     *
     * @return {已排除总数, 其中来自「删除」的条数}
     */
    private int[] applyConfigExclusions(List<FileChange> changes) {
        List<String> extensions = settingsService.getExcludedExtensions();
        if (extensions == null || extensions.isEmpty()) {
            return new int[]{0, 0};
        }
        int total = 0;
        int deleted = 0;
        for (FileChange change : changes) {
            if (change.getType() == ChangeType.UPGRADED) {
                continue;
            }
            if (!settingsService.isExcludedByConfigExtension(change.getPath())) {
                continue;
            }
            boolean wasDeleted = change.getType() == ChangeType.DELETED;
            change.setExcludedFrom(change.getType());
            change.setType(ChangeType.EXCLUDED);
            change.setExcludeReason("config");
            total++;
            if (wasDeleted) {
                deleted++;
            }
        }
        if (total > 0) {
            log.info("按设置里的排除后缀 {} 跳过了 {} 个配置文件（不放进补丁）", extensions, total);
        }
        return new int[]{total, deleted};
    }

    /**
     * 应用页面上手动排除的路径，并把「恢复」的文件放回补丁。
     *
     * <p>排除项两种写法：以 {@code /} 结尾的当目录前缀（排除该目录下所有文件），否则当单个文件。</p>
     *
     * <p>{@code includedPaths} 是优先级更高的「放回名单」：既用于「排除整个目录后又单独恢复」的个别文件，
     * 也用于「按后缀被自动排除（已排除）但这次想跟着发布」的配置文件。</p>
     *
     * @return 被手动排除的条数
     */
    private int applyManualExclusions(List<FileChange> changes, List<String> excludedPaths,
                                      List<String> includedPaths) {
        Set<String> reIncluded = new HashSet<String>();
        if (includedPaths != null) {
            for (String raw : includedPaths) {
                String value = normalizePath(raw);
                if (!value.isEmpty()) {
                    reIncluded.add(value);
                }
            }
        }
        if ((excludedPaths == null || excludedPaths.isEmpty()) && reIncluded.isEmpty()) {
            return 0;
        }
        Set<String> prefixes = new HashSet<String>();
        Set<String> exact = new HashSet<String>();
        if (excludedPaths != null) {
            for (String raw : excludedPaths) {
                String value = normalizePath(raw);
                if (value.isEmpty()) {
                    continue;
                }
                if (value.endsWith("/")) {
                    prefixes.add(value);
                } else {
                    exact.add(value);
                }
            }
        }
        int total = 0;
        int restored = 0;
        for (FileChange change : changes) {
            ChangeType type = change.getType();
            String path = change.getPath();
            // 恢复名单优先级最高：按后缀被自动排除的配置文件，放回它本来的类型（新增 / 修改 / 版本变化）
            if (reIncluded.contains(path)) {
                if (type == ChangeType.EXCLUDED && change.getExcludedFrom() != ChangeType.DELETED) {
                    change.setType(change.getExcludedFrom());
                    change.setExcludeReason(null);
                    restored++;
                }
                continue;
            }
            if (type == ChangeType.DELETED || type == ChangeType.EXCLUDED) {
                continue;
            }
            boolean hit = exact.contains(path);
            if (!hit) {
                for (String prefix : prefixes) {
                    if (path.startsWith(prefix)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (!hit) {
                continue;
            }
            change.setExcludedFrom(type);
            change.setType(ChangeType.EXCLUDED);
            change.setExcludeReason("manual");
            total++;
        }
        if (total > 0) {
            log.info("手动排除了 {} 个差异文件（不放进补丁）", total);
        }
        if (restored > 0) {
            log.info("按页面选择恢复了 {} 个原本被排除的文件（放回补丁）", restored);
        }
        return total;
    }

    /** 统一成 / 分隔、去掉首尾空白与开头的 ./ ；目录保留结尾的 / */
    private static String normalizePath(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim().replace('\\', '/');
        while (value.startsWith("./")) {
            value = value.substring(2);
        }
        return value;
    }

    /**
     * 比较两个版本号文本：{@code 1.3.7} 与 {@code 1.3.6} 比大小，{@code 4.3.29.RELEASE} 这类也按分段比。
     * 数字分段按数值比，字母分段忽略大小写按字典序比；完全相同返回 0。
     */
    static int compareVersionText(String left, String right) {
        if (left == null || right == null) {
            return 0;
        }
        String[] a = left.split("[._\\-+]");
        String[] b = right.split("[._\\-+]");
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            String x = i < a.length ? a[i] : "";
            String y = i < b.length ? b[i] : "";
            if (x.equals(y)) {
                continue;
            }
            boolean xNumber = x.matches("\\d+");
            boolean yNumber = y.matches("\\d+");
            if (xNumber && yNumber) {
                int cmp = Long.compare(Long.parseLong(x), Long.parseLong(y));
                if (cmp != 0) {
                    return cmp > 0 ? 1 : -1;
                }
            } else if (xNumber != yNumber) {
                // 数字段排在字母段后面（1.0 > 1.0.RC1 这种预发布版号）
                return xNumber ? 1 : -1;
            } else {
                int cmp = x.compareToIgnoreCase(y);
                if (cmp != 0) {
                    return cmp > 0 ? 1 : -1;
                }
            }
        }
        return 0;
    }

    /** 版本变化方向：upgrade / downgrade / change（版本号相同或解析不出来） */
    static String versionDirection(String oldVersion, String newVersion) {
        if (oldVersion == null || newVersion == null || oldVersion.isEmpty() || newVersion.isEmpty()) {
            return "change";
        }
        int cmp = compareVersionText(newVersion, oldVersion);
        if (cmp > 0) {
            return "upgrade";
        }
        return cmp < 0 ? "downgrade" : "change";
    }

    // ------------------------------------------------------------------ 文件哈希

    /** 给每条差异补上新旧文件的 SHA-256，页面点开某个文件时可以直接对比哈希 */
    private void fillHashes(List<FileChange> changes, Map<String, Path> newFiles, Map<String, Path> oldFiles,
                            Progress progress) throws IOException {
        progress.update("HASH", 0, changes.size(), "计算文件哈希");
        int index = 0;
        for (FileChange change : changes) {
            if (change.getType() != ChangeType.DELETED) {
                Path file = newFiles.get(change.getPath());
                if (file != null) {
                    change.setNewHash(sha256(file));
                }
            }
            String oldKey = change.getType() == ChangeType.UPGRADED ? change.getOldPath() : change.getPath();
            if (change.getType() != ChangeType.ADDED && oldKey != null) {
                Path file = oldFiles.get(oldKey);
                if (file != null) {
                    change.setOldHash(sha256(file));
                }
            }
            index++;
            if (index % 20 == 0 || index == changes.size()) {
                progress.update("HASH", index, changes.size(),
                        "计算文件哈希 " + index + " / " + changes.size());
            }
        }
    }

    private String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("当前 JVM 不支持 SHA-256", e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        byte[] bytes = digest.digest();
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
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
     * 1) 大小相同 → 逐字节比，一样就算没变；
     * 2) 字节不同 + .class + 忽略编译噪音 → 规范化 class 结构再比一次（合成方法序号等噪音大小可能不变，必须比结构）；
     * 3) 大小不同 + 文本文件 + 忽略行分隔符 → 去掉 CR 再比一次。
     */
    private CompareResult compare(Path left, Path right, String relative) throws IOException {
        long size = Files.size(left);
        long rightSize = Files.size(right);
        if (size == rightSize && !byteDifferent(left, right)) {
            return CompareResult.SAME;
        }
        if (size != rightSize && settingsService.isIgnoreLineEndings() && isTextFile(relative, left, right)
                && !differentIgnoringLineEndings(left, right)) {
            return CompareResult.SAME_BY_LINE_ENDINGS;
        }
        if (settingsService.isIgnoreClassCompileNoise() && isClassFile(relative)
                && ClassFileNoiseComparator.sameIgnoringCompileNoise(left, right,
                        settingsService.isIgnoreConcatCompileNoise())) {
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
                               List<FileChange> changes, int added, int modified, int deleted, int upgraded,
                               int excludedConfig, int excludedManual, int jarUpgrade, int jarDowngrade,
                               List<IgnoredFile> ignoredFiles) throws IOException {
        Path manifest = patchDir.resolve("patch-manifest.txt");
        List<String> lines = new ArrayList<String>();
        lines.add("补丁清单");
        lines.add("生成时间: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        lines.add("新版本来源: " + newer.getSource() + " [" + newer.getTypeName() + "]");
        lines.add("旧版本来源: " + older.getSource() + " [" + older.getTypeName() + "]");
        lines.add("新增: " + added + " 个，修改: " + modified + " 个"
                + (upgraded > 0 ? "（其中 jar 版本变化: " + upgraded + " 个，升级 " + jarUpgrade
                + " / 降级 " + jarDowngrade + "）" : "")
                + "，删除: " + deleted + " 个"
                + (excludedConfig > 0 ? "，已排除(配置文件): " + excludedConfig + " 个" : "")
                + (excludedManual > 0 ? "，已排除(手动): " + excludedManual + " 个" : ""));
        int lineEndingIgnored = 0;
        int classNoiseIgnored = 0;
        for (IgnoredFile ignored : ignoredFiles) {
            if (ignored.isLineEnding()) {
                lineEndingIgnored++;
            } else if (ignored.isClassNoise()) {
                classNoiseIgnored++;
            }
        }
        if (lineEndingIgnored > 0) {
            lines.add("仅行分隔符不同(CRLF/LF)，已忽略: " + lineEndingIgnored + " 个");
        }
        if (classNoiseIgnored > 0) {
            lines.add("class 只差编译信息(调试信息/@Generated/常量池顺序)，已忽略: " + classNoiseIgnored + " 个");
        }
        lines.add("");
        lines.add("文件结构与被比较的来源保持一致，可直接覆盖到旧版本部署目录（或重新打包）。");
        lines.add("说明：[版本变化] 指同一目录下同一 artifact 的旧 jar 被新版本文件取代（按修改处理，补丁里放的是新文件），"
                + "括号里给出方向与版本号（升级 / 降级）。");
        if (excludedConfig > 0) {
            lines.add("说明：[已排除] 命中设置里勾选的「排除配置文件后缀」，只在清单里提示，不放进补丁；"
                    + "这些文件通常要按各环境的实际配置手工合并。");
        }
        if (excludedManual > 0) {
            lines.add("说明：[已排除(手动)] 生成时在页面上手动排除了这些文件 / 目录，本次没有放进补丁。");
        }
        lines.add("");
        lines.add("== 新增 / 修改 / 版本变化 ==");
        for (FileChange change : changes) {
            if (change.getType() == ChangeType.DELETED || change.getType() == ChangeType.EXCLUDED) {
                continue;
            }
            if (change.getType() == ChangeType.UPGRADED) {
                lines.add("[版本变化] " + change.getPath() + "  (" + change.getNewSize() + " bytes)"
                        + "  ← " + change.getOldPath() + " (" + change.getOldSize() + " bytes)"
                        + versionNote(change));
            } else {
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
        if (excludedConfig > 0) {
            lines.add("");
            lines.add("== 已排除（按后缀跳过，未放入补丁，需人工合并） ==");
            for (FileChange change : changes) {
                if (!isExcludedBy(change, "config")) {
                    continue;
                }
                ChangeType from = change.getExcludedFrom();
                String origin = from == ChangeType.DELETED ? "新版本已删除"
                        : (from == ChangeType.ADDED ? "新版本新增" : "两版内容不同");
                long size = from == ChangeType.DELETED ? change.getOldSize() : change.getNewSize();
                lines.add("[已排除] " + change.getPath() + "  (" + size + " bytes)"
                        + "  " + origin + "，后缀 ." + SettingsService.extensionOf(change.getPath()));
            }
        }
        if (excludedManual > 0) {
            lines.add("");
            lines.add("== 已排除（手动排除，未放入补丁） ==");
            for (FileChange change : changes) {
                if (!isExcludedBy(change, "manual")) {
                    continue;
                }
                ChangeType from = change.getExcludedFrom();
                String origin = from == ChangeType.ADDED ? "新版本新增"
                        : (from == ChangeType.UPGRADED ? "版本变化" : "两版内容不同");
                lines.add("[已排除(手动)] " + change.getPath() + "  (" + change.getNewSize() + " bytes)"
                        + "  " + origin);
            }
        }
        if (!ignoredFiles.isEmpty()) {
            lines.add("");
            lines.add("== 已忽略（字节不同但运行时等价，未放入补丁） ==");
            lines.add("这些文件和旧版本字节不完全一样，但差别只在调试信息 / 常量池顺序 / 行分隔符上，跑起来行为一致，"
                    + "所以不算修改、不覆盖旧文件；列出来方便核对「为什么它没出现在差异树里」。");
            for (IgnoredFile ignored : ignoredFiles) {
                lines.add("[已忽略] " + ignored.getPath() + "  (" + ignored.getOldSize() + " → "
                        + ignored.getNewSize() + " bytes)  " + ignored.getReasonText());
            }
        }
        Files.write(manifest, lines, UTF8);
        return manifest;
    }

    /** 某条「已排除」是不是指定原因造成的 */
    private static boolean isExcludedBy(FileChange change, String reason) {
        return change.getType() == ChangeType.EXCLUDED
                && (reason.equals(change.getExcludeReason())
                || (change.getExcludeReason() == null && "config".equals(reason)));
    }

    /** 版本变化的补充说明：升级/降级 + 旧版本号 → 新版本号 */
    private String versionNote(FileChange change) {
        String oldVersion = change.getOldVersion();
        String newVersion = change.getNewVersion();
        if (oldVersion == null && newVersion == null) {
            return "";
        }
        String direction = "upgrade".equals(change.getVersionDirection()) ? "升级"
                : ("downgrade".equals(change.getVersionDirection()) ? "降级" : "版本号未变");
        return "  （" + oldVersion + " → " + newVersion + "，" + direction + "）";
    }

    /** 清掉补丁目录里的空目录（目录下的差异全被排掉时会出现），根目录本身保留 */
    private void pruneEmptyDirectories(Path patchDir) throws IOException {
        Files.walkFileTree(patchDir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                if (dir.equals(patchDir)) {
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
