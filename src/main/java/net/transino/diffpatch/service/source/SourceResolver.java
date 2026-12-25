package net.transino.diffpatch.service.source;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 来源解析入口：根据来源形式选择合适的解析器，并返回统一的比对根目录。
 */
@Component
public class SourceResolver {

    private final List<SourceExtractor> extractors = new ArrayList<SourceExtractor>();

    public SourceResolver(List<SourceExtractor> extractors) {
        this.extractors.addAll(extractors);
    }

    public ResolvedSource resolve(String rawPath, Path workDir) throws IOException {
        Path source = requireSource(rawPath);
        for (SourceExtractor extractor : extractors) {
            if (extractor.supports(source)) {
                Path root = extractor.extract(source, workDir);
                return new ResolvedSource(source, root, extractor.typeName());
            }
        }
        throw new IllegalArgumentException(
                "不支持的来源类型: " + source + "（目前支持文件夹、war / zip / jar 包）");
    }

    /**
     * 只识别来源类型，不解压、不扫描，用于提交任务前的快速校验。
     */
    public String detectType(String rawPath) {
        Path source = requireSource(rawPath);
        for (SourceExtractor extractor : extractors) {
            if (extractor.supports(source)) {
                return extractor.typeName();
            }
        }
        throw new IllegalArgumentException(
                "不支持的来源类型: " + source + "（目前支持文件夹、war / zip / jar 包）");
    }

    /**
     * 顶层结构校验：两边第一层条目（目录名 + 文件名）至少有一个重名。
     * 完全没有交集时说明不是同一个工程的两个版本（最常见是文件夹多选了一层目录），直接终止比对。
     *
     * @param newPath 新版本来源（文件夹或 war / zip / jar）
     * @param oldPath 旧版本来源（可以与新版本是不同形式，压缩包会先解压再比）
     */
    public void ensureSameTopLevel(String newPath, String oldPath) throws IOException {
        ensureSameTopLevel(requireSource(newPath), requireSource(oldPath));
    }

    /**
     * 顶层结构校验（已解析后的目录版本）。
     */
    public void ensureSameTopLevel(Path newer, Path older) throws IOException {
        List<String> newTop = topLevelNames(newer);
        List<String> oldTop = topLevelNames(older);
        if (newTop.isEmpty() || oldTop.isEmpty()) {
            return;
        }
        Set<String> oldNames = new HashSet<String>(oldTop);
        for (String name : newTop) {
            if (oldNames.contains(name)) {
                return;
            }
        }
        throw new IllegalArgumentException("新旧两版的第一层目录 / 文件完全不相同（新版本："
                + preview(newTop) + "；旧版本：" + preview(oldTop)
                + "），看起来不是同一个工程的两个版本，已终止比对。请确认是否多选了一层目录，或选错了来源。");
    }

    /**
     * 列出某个来源的第一层条目名：文件夹直接列子项，war / zip / jar 只读压缩包的条目表（不解压内容）。
     */
    private List<String> topLevelNames(Path source) throws IOException {
        if (Files.isDirectory(source)) {
            List<String> names = new ArrayList<String>();
            try (Stream<Path> children = Files.list(source)) {
                children.forEach(child -> names.add(child.getFileName().toString()));
            }
            Collections.sort(names);
            return names;
        }
        String fileName = source.getFileName().toString().toLowerCase(Locale.ROOT);
        if (fileName.endsWith(".war") || fileName.endsWith(".zip") || fileName.endsWith(".jar")) {
            Set<String> names = new TreeSet<String>();
            try (ZipFile archive = new ZipFile(source.toFile())) {
                Enumeration<? extends ZipEntry> entries = archive.entries();
                while (entries.hasMoreElements()) {
                    String entryName = entries.nextElement().getName().replace('\\', '/');
                    int slash = entryName.indexOf('/');
                    String first = slash > 0 ? entryName.substring(0, slash) : (slash < 0 ? entryName : "");
                    if (!first.isEmpty() && !".".equals(first)) {
                        names.add(first);
                    }
                }
            }
            return new ArrayList<String>(names);
        }
        throw new IllegalArgumentException("不支持的来源类型: " + source + "（目前支持文件夹、war / zip / jar 包）");
    }

    private String preview(List<String> names) {
        int limit = Math.min(6, names.size());
        String joined = String.join("、", names.subList(0, limit));
        return names.size() > limit ? joined + " 等 " + names.size() + " 项" : joined;
    }

    private Path requireSource(String rawPath) {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            throw new IllegalArgumentException("来源路径为空");
        }
        Path source = Paths.get(rawPath.trim()).toAbsolutePath().normalize();
        if (!Files.exists(source)) {
            throw new IllegalArgumentException("路径不存在: " + source);
        }
        return source;
    }
}
