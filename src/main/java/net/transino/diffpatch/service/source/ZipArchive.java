package net.transino.diffpatch.service.source;

import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipException;

/**
 * 自带的 zip 读取器：只做 Diff Patch 需要的事 —— 列条目、解压、按需读单个文件。
 *
 * <p>不用 JDK 的 {@link java.util.zip.ZipFile} / {@link java.util.zip.ZipInputStream}，是因为它们用
 * 单一字符集解码所有条目名：遇到 GBK 打包（中文目录名、没有设置 UTF-8 通用标志）的包，用 UTF-8 解码会
 * 直接抛 {@code IllegalArgumentException: MALFORMED}，整个包连打开都打不开。这里改成<b>逐条目</b>解码：
 * 先按 UTF-8 严格解码，失败再按 GBK 解，仍失败就用 UTF-8 宽松解码兜底，保证任何包都能读出来。</p>
 */
public final class ZipArchive {

    private static final int SIG_LOCAL = 0x04034b50;
    private static final int SIG_CEN = 0x02014b50;
    private static final int SIG_EOCD = 0x06054b50;
    private static final int SIG_ZIP64_EOCD = 0x06064b50;
    private static final int SIG_ZIP64_LOCATOR = 0x07064b50;

    private static final int METHOD_STORED = 0;
    private static final int METHOD_DEFLATED = 8;

    private static final Charset GBK = charsetOrNull("GBK");
    private static final Charset GB18030 = charsetOrNull("GB18030");

    private ZipArchive() {
    }

    /**
     * 压缩包里的一个条目（不解压内容，只解出条目表）。
     */
    public static final class Entry {

        private final String name;
        private final boolean directory;
        private final int method;
        private final long compressedSize;
        private final long size;
        private final long localHeaderOffset;
        private final boolean encrypted;

        private Entry(String name, boolean directory, int method, long compressedSize, long size,
                      long localHeaderOffset, boolean encrypted) {
            this.name = name;
            this.directory = directory;
            this.method = method;
            this.compressedSize = compressedSize;
            this.size = size;
            this.localHeaderOffset = localHeaderOffset;
            this.encrypted = encrypted;
        }

        public String getName() {
            return name;
        }

        public boolean isDirectory() {
            return directory;
        }

        public long getSize() {
            return size;
        }
    }

    /**
     * 只读中央目录，列出全部条目名。
     */
    public static List<Entry> list(Path archive) throws IOException {
        if (!Files.isRegularFile(archive)) {
            throw new IOException("来源文件已不存在：" + archive);
        }
        Long fileSize = Files.size(archive);
        try (RandomAccessFile raf = new RandomAccessFile(archive.toFile(), "r")) {
            Directory dir = readDirectory(raf, fileSize);
            List<Entry> entries = new ArrayList<Entry>(dir.entries.size());
            for (RawEntry raw : dir.entries) {
                String name = decodeName(raw.nameBytes, raw.utf8Flag);
                if (name.isEmpty()) {
                    continue;
                }
                boolean directory = isDirectoryName(name);
                String normalized = name.replace('\\', '/');
                if (directory && !normalized.endsWith("/")) {
                    normalized = normalized + "/";
                }
                entries.add(new Entry(normalized, directory, raw.method, raw.compressedSize, raw.size,
                        raw.localHeaderOffset, raw.encrypted));
            }
            return entries;
        }
    }

    /**
     * 把整包解压到 targetDir（覆盖同名文件，目录条目只建目录）。条目名按逐条解码后的名字落盘。
     */
    public static void extract(Path archive, Path targetDir) throws IOException {
        Path root = targetDir.toAbsolutePath().normalize();
        Files.createDirectories(root);
        for (Entry entry : list(archive)) {
            Path target = root.resolve(entry.getName().replace('/', java.io.File.separatorChar)).normalize();
            if (!target.startsWith(root)) {
                throw new IOException("非法压缩包条目: " + entry.getName());
            }
            if (entry.isDirectory()) {
                Files.createDirectories(target);
                continue;
            }
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (InputStream in = open(archive, entry);
                 OutputStream out = new BufferedOutputStream(Files.newOutputStream(target))) {
                copy(in, out, -1);
            }
        }
    }

    /**
     * 按相对路径读单个条目的内容（不整体解压），读取上限 maxBytes 字节，超过即抛「文件过大」。
     *
     * @param relative 用 / 分隔的相对路径，和差异清单里的 path 一致
     */
    public static byte[] read(Path archive, String relative, long maxBytes) throws IOException {
        Entry target = find(archive, relative);
        if (target == null) {
            throw new IOException("压缩包里没有这个文件：" + relative);
        }
        if (target.isDirectory()) {
            throw new IOException("这是一个目录，不是文件：" + relative);
        }
        if (maxBytes > 0 && target.getSize() > maxBytes) {
            throw new IOException("文件过大");
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (InputStream in = open(archive, target)) {
            copy(in, out, maxBytes);
        }
        return out.toByteArray();
    }

    /**
     * 判断压缩包里有没有这个条目（用于判断某个路径能否作为文件被打开）。
     */
    public static boolean contains(Path archive, String relative) throws IOException {
        return find(archive, relative) != null;
    }

    private static Entry find(Path archive, String relative) throws IOException {
        if (relative == null) {
            return null;
        }
        String wanted = relative.trim().replace('\\', '/');
        while (wanted.startsWith("./")) {
            wanted = wanted.substring(2);
        }
        String withoutSlash = wanted.startsWith("/") ? wanted.substring(1) : wanted;
        Entry loose = null;
        for (Entry entry : list(archive)) {
            String name = entry.getName();
            if (name.equals(wanted) || name.equals(withoutSlash) || name.equals("/" + withoutSlash)) {
                if (!entry.isDirectory()) {
                    return entry;
                }
                loose = entry;
            } else if (loose == null && name.equalsIgnoreCase(withoutSlash) && !entry.isDirectory()) {
                // 兜底：大小写不一致（Windows 上手工改过名字的包）
                loose = entry;
            }
        }
        return loose != null && !loose.isDirectory() ? loose : null;
    }

    private static InputStream open(Path archive, Entry entry) throws IOException {
        if (entry.encrypted) {
            throw new IOException("压缩包里的文件被加密，无法读取：" + entry.getName());
        }
        final RandomAccessFile raf = new RandomAccessFile(archive.toFile(), "r");
        try {
            raf.seek(entry.localHeaderOffset);
            byte[] header = new byte[30];
            raf.readFully(header);
            if (le32(header, 0) != SIG_LOCAL) {
                throw new IOException("压缩包条目的本地头损坏：" + entry.getName());
            }
            int nameLen = le16(header, 26);
            int extraLen = le16(header, 28);
            long dataOffset = entry.localHeaderOffset + 30L + nameLen + extraLen;
            final long[] remaining = new long[]{entry.compressedSize};
            raf.seek(dataOffset);
            InputStream raw = new InputStream() {
                @Override
                public int read() throws IOException {
                    if (remaining[0] <= 0) {
                        return -1;
                    }
                    int b = raf.read();
                    if (b >= 0) {
                        remaining[0]--;
                    }
                    return b;
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (remaining[0] <= 0) {
                        return -1;
                    }
                    int want = (int) Math.min(len, remaining[0]);
                    int read = raf.read(b, off, want);
                    if (read > 0) {
                        remaining[0] -= read;
                    }
                    return read;
                }

                @Override
                public void close() throws IOException {
                    raf.close();
                }
            };
            if (entry.method == METHOD_STORED) {
                return raw;
            }
            if (entry.method == METHOD_DEFLATED) {
                return new InflaterInputStream(raw);
            }
            raw.close();
            throw new IOException("不支持该压缩包的压缩方式（method=" + entry.method + "）：" + entry.getName());
        } catch (IOException e) {
            raf.close();
            throw e;
        }
    }

    private static void copy(InputStream in, OutputStream out, long maxBytes) throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int len;
        while ((len = in.read(buffer)) != -1) {
            total += len;
            if (maxBytes > 0 && total > maxBytes) {
                throw new IOException("文件过大");
            }
            out.write(buffer, 0, len);
        }
        out.flush();
    }

    // ------------------------------------------------------------------ 中央目录解析

    private static final class RawEntry {
        private final byte[] nameBytes;
        private final boolean utf8Flag;
        private final int method;
        private final long compressedSize;
        private final long size;
        private final long localHeaderOffset;
        private final boolean encrypted;

        private RawEntry(byte[] nameBytes, boolean utf8Flag, int method, long compressedSize, long size,
                         long localHeaderOffset, boolean encrypted) {
            this.nameBytes = nameBytes;
            this.utf8Flag = utf8Flag;
            this.method = method;
            this.compressedSize = compressedSize;
            this.size = size;
            this.localHeaderOffset = localHeaderOffset;
            this.encrypted = encrypted;
        }
    }

    private static final class Directory {
        private final List<RawEntry> entries;

        private Directory(List<RawEntry> entries) {
            this.entries = entries;
        }
    }

    private static Directory readDirectory(RandomAccessFile raf, long fileSize) throws IOException {
        long eocdOffset = findEndOfCentralDirectory(raf, fileSize);
        byte[] eocd = read(raf, eocdOffset, 22);
        if (le32(eocd, 0) != SIG_EOCD) {
            throw new ZipException("不是有效的 zip 包（找不到中央目录结尾）");
        }
        long totalEntries = le16(eocd, 10);
        long cenSize = le32U(eocd, 12);
        long cenOffset = le32U(eocd, 16);

        if (totalEntries == 0xFFFFL || cenSize == 0xFFFFFFFFL || cenOffset == 0xFFFFFFFFL) {
            long locatorOffset = eocdOffset - 20;
            if (locatorOffset >= 0) {
                byte[] locator = read(raf, locatorOffset, 20);
                if (le32(locator, 0) == SIG_ZIP64_LOCATOR) {
                    long zip64EocdOffset = le64(locator, 8);
                    byte[] z64 = read(raf, zip64EocdOffset, 56);
                    if (le32(z64, 0) == SIG_ZIP64_EOCD) {
                        totalEntries = le64(z64, 32);
                        cenSize = le64(z64, 40);
                        cenOffset = le64(z64, 48);
                    }
                }
            }
        }
        if (cenOffset < 0 || cenSize < 0 || cenOffset + cenSize > fileSize) {
            throw new ZipException("zip 包中央目录位置异常（文件可能被截断）");
        }

        byte[] cen = read(raf, cenOffset, (int) Math.min(cenSize, Integer.MAX_VALUE - 8));
        List<RawEntry> entries = new ArrayList<RawEntry>();
        int off = 0;
        while (off + 46 <= cen.length) {
            if (le32(cen, off) != SIG_CEN) {
                break;
            }
            int flags = le16(cen, off + 8);
            int method = le16(cen, off + 10);
            long compressedSize = le32U(cen, off + 20);
            long size = le32U(cen, off + 24);
            int nameLen = le16(cen, off + 28);
            int extraLen = le16(cen, off + 30);
            int commentLen = le16(cen, off + 32);
            long localHeaderOffset = le32U(cen, off + 42);
            if (off + 46 + nameLen > cen.length) {
                break;
            }
            byte[] nameBytes = new byte[nameLen];
            System.arraycopy(cen, off + 46, nameBytes, 0, nameLen);

            // zip64 扩展字段：占位 0xFFFFFFFF 的真实值按顺序放在 id=1 的扩展里
            int extraStart = off + 46 + nameLen;
            int extraEnd = Math.min(cen.length, extraStart + extraLen);
            int p = extraStart;
            while (p + 4 <= extraEnd) {
                int id = le16(cen, p);
                int len = le16(cen, p + 2);
                int body = p + 4;
                if (body + len > extraEnd) {
                    break;
                }
                if (id == 0x0001) {
                    int q = body;
                    if (size == 0xFFFFFFFFL && q + 8 <= body + len) {
                        size = le64(cen, q);
                        q += 8;
                    }
                    if (compressedSize == 0xFFFFFFFFL && q + 8 <= body + len) {
                        compressedSize = le64(cen, q);
                        q += 8;
                    }
                    if (localHeaderOffset == 0xFFFFFFFFL && q + 8 <= body + len) {
                        localHeaderOffset = le64(cen, q);
                    }
                }
                p = body + len;
            }

            boolean encrypted = (flags & 0x0001) != 0;
            boolean utf8Flag = (flags & 0x0800) != 0;
            entries.add(new RawEntry(nameBytes, utf8Flag, method, compressedSize, size, localHeaderOffset, encrypted));
            off = extraStart + extraLen + commentLen;
            if (totalEntries > 0 && entries.size() >= totalEntries) {
                break;
            }
        }
        return new Directory(Collections.unmodifiableList(entries));
    }

    private static long findEndOfCentralDirectory(RandomAccessFile raf, long fileSize) throws IOException {
        int tailLen = (int) Math.min(fileSize, 22L + 65535L);
        if (tailLen < 22) {
            throw new ZipException("不是有效的 zip 包（文件太小）");
        }
        byte[] tail = read(raf, fileSize - tailLen, tailLen);
        for (int i = tailLen - 22; i >= 0; i--) {
            if (le32(tail, i) == SIG_EOCD) {
                int commentLen = le16(tail, i + 20);
                if (i + 22 + commentLen <= tailLen || i + 22 + commentLen == tailLen) {
                    return fileSize - tailLen + i;
                }
            }
        }
        throw new ZipException("不是有效的 zip 包（找不到中央目录结尾）");
    }

    // ------------------------------------------------------------------ 条目名解码

    /**
     * 条目名解码：UTF-8 严格 → GBK 严格 → UTF-8 宽松（替换非法字节）。任何情况下都不抛异常。
     *
     * @param utf8Flag 条目头里的 UTF-8 通用标志；只影响尝试顺序，不影响兜底
     */
    static String decodeName(byte[] bytes, boolean utf8Flag) {
        String utf8 = strictDecode(bytes, StandardCharsets.UTF_8);
        if (utf8 != null) {
            return utf8;
        }
        Charset legacy = GBK != null ? GBK : GB18030;
        if (legacy != null) {
            String gbk = strictDecode(bytes, legacy);
            if (gbk != null) {
                return gbk;
            }
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }

    private static String strictDecode(byte[] bytes, Charset charset) {
        try {
            CharsetDecoder decoder = charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static Charset charsetOrNull(String name) {
        try {
            return Charset.forName(name);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isDirectoryName(String name) {
        return name.endsWith("/") || name.endsWith("\\");
    }

    // ------------------------------------------------------------------ 字节读取

    private static byte[] read(RandomAccessFile raf, long offset, int length) throws IOException {
        if (offset < 0) {
            throw new EOFException("zip 包结构异常（偏移为负）");
        }
        byte[] buffer = new byte[length];
        raf.seek(offset);
        raf.readFully(buffer);
        return buffer;
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private static long le32U(byte[] b, int off) {
        return le32(b, off) & 0xFFFFFFFFL;
    }

    private static long le64(byte[] b, int off) {
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (b[off + i] & 0xFFL);
        }
        return value;
    }

    /**
     * 带长度上限的 inflate 流（读文件时用 Inflater 直接解，不依赖 JDK 的 zip 解码逻辑）。
     */
    private static final class InflaterInputStream extends InputStream {

        private final InputStream raw;
        private final Inflater inflater = new Inflater(true);
        private final byte[] input = new byte[65536];
        private final byte[] single = new byte[1];
        private boolean eof;
        private boolean closed;

        private InflaterInputStream(InputStream raw) {
            this.raw = raw;
        }

        @Override
        public int read() throws IOException {
            int n = read(single, 0, 1);
            return n < 0 ? -1 : (single[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (closed) {
                throw new IOException("流已关闭");
            }
            if (len == 0) {
                return 0;
            }
            try {
                while (true) {
                    int n = inflater.inflate(b, off, len);
                    if (n > 0) {
                        return n;
                    }
                    if (inflater.finished() || eof) {
                        return -1;
                    }
                    int read = raw.read(input, 0, input.length);
                    if (read < 0) {
                        eof = true;
                    } else {
                        inflater.setInput(input, 0, read);
                    }
                    if (eof && inflater.needsInput()) {
                        return -1;
                    }
                }
            } catch (DataFormatException e) {
                throw new ZipException("压缩包数据损坏: " + e.getMessage());
            }
        }

        @Override
        public void close() throws IOException {
            closed = true;
            inflater.end();
            raw.close();
        }
    }
}
