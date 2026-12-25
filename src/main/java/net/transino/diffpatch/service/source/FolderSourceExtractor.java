package net.transino.diffpatch.service.source;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 文件夹来源：直接使用原目录，不复制内容，速度最快。
 */
@Component
public class FolderSourceExtractor implements SourceExtractor {

    @Override
    public boolean supports(Path source) {
        return Files.isDirectory(source);
    }

    @Override
    public Path extract(Path source, Path workDir) throws IOException {
        return source.toRealPath();
    }

    @Override
    public String typeName() {
        return "文件夹";
    }
}
