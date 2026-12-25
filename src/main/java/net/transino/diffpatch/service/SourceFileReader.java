package net.transino.diffpatch.service;

import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 按需读取来源里的单个文件：来源是 war / zip / jar 时直接在压缩包里定位条目读取（不整体解压），
 * 来源是文件夹时直接读对应文件。用于页面点「详情」看单个文本文件的差异，比对阶段不参与。
 */
@Component
public class SourceFileReader {

    /** 单个文件最多读这么多字节，超过就认为不适合在页面里看 */
    private static final long MAX_BYTES = 4L * 1024 * 1024;

    public boolean isArchive(String sourcePath) {
        if (sourcePath == null) {
            return false;
        }
        String name = sourcePath.toLowerCase();
        return name.endsWith(".war") || name.endsWith(".zip") || name.endsWith(".jar") || name.endsWith(".ear");
    }

    /**
     * 读取来源里相对路径为 relative 的文件内容。
     *
     * @param sourcePath 新版本或旧版本的来源（war / zip / jar 路径，或文件夹路径）
     * @param relative   相对路径，用 / 分隔，与差异清单里的 path 一致
     */
    public byte[] read(String sourcePath, String relative) throws IOException {
        if (sourcePath == null || sourcePath.trim().isEmpty()) {
            throw new IOException("来源路径为空");
        }
        if (relative == null || relative.trim().isEmpty() || relative.contains("..")) {
            throw new IOException("非法的文件路径");
        }
        if (isArchive(sourcePath)) {
            return readFromArchive(sourcePath, relative);
        }
        return readFromDirectory(sourcePath, relative);
    }

    private byte[] readFromArchive(String archivePath, String relative) throws IOException {
        File file = new File(archivePath);
        if (!file.isFile()) {
            throw new IOException("来源文件已不存在：" + archivePath);
        }
        ZipFile zip = null;
        try {
            zip = new ZipFile(file);
            ZipEntry entry = zip.getEntry(relative);
            if (entry == null) {
                // 有些包里的条目名以 / 开头，兜底再试一次
                entry = zip.getEntry("/" + relative);
            }
            if (entry == null) {
                throw new IOException("压缩包里没有这个文件：" + relative);
            }
            return readLimited(zip.getInputStream(entry));
        } finally {
            if (zip != null) {
                zip.close();
            }
        }
    }

    private byte[] readFromDirectory(String dirPath, String relative) throws IOException {
        Path file = Paths.get(dirPath).resolve(relative.replace('/', File.separatorChar));
        if (!Files.isRegularFile(file)) {
            throw new IOException("来源目录里没有这个文件：" + file);
        }
        if (Files.size(file) > MAX_BYTES) {
            throw new IOException("文件过大");
        }
        return Files.readAllBytes(file);
    }

    private byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) > 0) {
                total += read;
                if (total > MAX_BYTES) {
                    throw new IOException("文件过大");
                }
                out.write(buffer, 0, read);
            }
        } finally {
            in.close();
        }
        return out.toByteArray();
    }
}
