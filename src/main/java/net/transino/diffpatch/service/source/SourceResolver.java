package net.transino.diffpatch.service.source;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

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
     * 校验新旧两个来源是否为同一种格式，返回共同的类型名称。
     * 目前仅支持「文件夹 对 文件夹」或「war/zip/jar 对 war/zip/jar」，格式混用会直接给出提示。
     */
    public String ensureSameFormat(String newPath, String oldPath) {
        String newType = detectType(newPath);
        String oldType = detectType(oldPath);
        if (!newType.equals(oldType)) {
            throw new IllegalArgumentException("两个来源的格式不同（新版本：" + newType
                    + "，旧版本：" + oldType + "），目前仅支持同格式文件：同为文件夹，或同为 war / zip / jar 包");
        }
        return newType;
    }

    /**
     * 校验两个已解析来源是否为同一种格式。
     */
    public void ensureSameFormat(ResolvedSource newer, ResolvedSource older) {
        if (!newer.getTypeName().equals(older.getTypeName())) {
            throw new IllegalArgumentException("两个来源的格式不同（新版本：" + newer.getTypeName()
                    + "，旧版本：" + older.getTypeName() + "），目前仅支持同格式文件：同为文件夹，或同为 war / zip / jar 包");
        }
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
