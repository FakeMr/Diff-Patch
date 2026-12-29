package net.transino.diffpatch.service.source;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 归档包来源：war / jar / zip 都按 zip 结构解压后参与比对。
 *
 * <p>解压走 {@link ZipArchive}（逐条目按 UTF-8 / GBK 兼容解码），以兼容用 GBK 打包、条目名不是 UTF-8 的压缩包。</p>
 */
@Component
public class ZipArchiveSourceExtractor implements SourceExtractor {

    private static final Set<String> SUPPORTED = new HashSet<String>(
            Arrays.asList("war", "jar", "zip"));

    @Override
    public boolean supports(Path source) {
        if (!Files.isRegularFile(source)) {
            return false;
        }
        String name = source.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return dot > 0 && SUPPORTED.contains(name.substring(dot + 1));
    }

    @Override
    public Path extract(Path source, Path workDir) throws IOException {
        Files.createDirectories(workDir);
        ZipArchive.extract(source, workDir);
        return workDir;
    }

    @Override
    public String typeName() {
        return "压缩包";
    }
}
