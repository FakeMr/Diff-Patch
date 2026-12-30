package net.transino.diffpatch.domain;

import lombok.Data;

/**
 * 比对时被判成「运行时等价」而忽略掉的文件（不算修改、不进补丁）。
 *
 * <p>这类文件字节确实不同，但差别只在运行行为以外的地方，所以工具不会把它们放进补丁；
 * 为了让人能核对「为什么这个文件没出现在差异树里」，这里把路径和新旧大小一起记下来，
 * 清单和页面上都能逐条列出来。</p>
 */
@Data
public class IgnoredFile {

    /** 忽略原因：只差行分隔符 */
    public static final String LINE_ENDING = "line-ending";

    /** 忽略原因：.class 只差编译信息（调试信息 / @Generated / 常量池顺序 / 合成方法序号） */
    public static final String CLASS_NOISE = "class-noise";

    /** 相对路径，统一用 / 分隔 */
    private String path;

    /** 旧版本大小，字节 */
    private long oldSize;

    /** 新版本大小，字节 */
    private long newSize;

    /** 忽略原因，取值见 {@link #LINE_ENDING} / {@link #CLASS_NOISE} */
    private String reason;

    public IgnoredFile() {
    }

    public IgnoredFile(String path, long oldSize, long newSize, String reason) {
        this.path = path;
        this.oldSize = oldSize;
        this.newSize = newSize;
        this.reason = reason;
    }

    /** 忽略原因的中文说明，直接给清单和页面用 */
    public String getReasonText() {
        if (CLASS_NOISE.equals(reason)) {
            return "class 只差编译信息，字节码 / 注解 / 方法签名都一致";
        }
        if (LINE_ENDING.equals(reason)) {
            return "只差行分隔符（CRLF / LF），文本内容一致";
        }
        return "运行时等价";
    }

    /** 是否只差行分隔符 */
    public boolean isLineEnding() {
        return LINE_ENDING.equals(reason);
    }

    /** 是否是 class 编译信息差异 */
    public boolean isClassNoise() {
        return CLASS_NOISE.equals(reason);
    }
}
