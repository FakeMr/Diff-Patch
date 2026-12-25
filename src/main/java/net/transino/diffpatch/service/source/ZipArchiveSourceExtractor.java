package net.transino.diffpatch.service.source;

import org.springframework.stereotype.Component;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 归档包来源：war / jar / zip 都按 zip 结构解压后参与比对。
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
        Path root = workDir;
        Files.createDirectories(root);
        Charset charset = Charset.forName("UTF-8");
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(source), charset)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                Path target = root.resolve(entry.getName()).normalize();
                if (!target.startsWith(root)) {
                    throw new IOException("非法压缩包条目: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (OutputStream os = new BufferedOutputStream(Files.newOutputStream(target))) {
                    copy(zis, os);
                }
                zis.closeEntry();
            }
        }
        return root;
    }

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[8192];
        int len;
        while ((len = in.read(buffer)) != -1) {
            out.write(buffer, 0, len);
        }
        out.flush();
    }

    @Override
    public String typeName() {
        return "压缩包";
    }
}
