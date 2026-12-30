package net.transino.diffpatch.domain;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 补丁生成结果。
 */
@Data
public class PatchResult {

    /** 新版本来源类型说明，例如 文件夹 / war 包 */
    private String newSourceType;

    private String oldSourceType;

    /** 新版本实际比对根目录（war 包会解压到临时目录） */
    private String newRoot;

    private String oldRoot;

    /** 补丁目录绝对路径 */
    private String patchDir;

    /** 补丁压缩包绝对路径 */
    private String zipFile;

    /** 清单文件绝对路径，可能为空 */
    private String manifestFile;

    /** 新版本文件总数 */
    private long newFileCount;

    /** 旧版本文件总数 */
    private long oldFileCount;

    private int addedCount;

    /** 修改文件数（已包含版本升级） */
    private int modifiedCount;

    private int deletedCount;

    /** 其中 jar 包版本变化的对数 */
    private int upgradedCount;

    /** 版本变化里真正升版本的数量 */
    private int jarUpgradeCount;

    /** 版本变化里降版本的数量 */
    private int jarDowngradeCount;

    /** 命中设置里「排除配置文件后缀」、因此没放进补丁的文件数（只在清单里提示） */
    private int excludedCount;

    /** 用户在页面上手动排除的文件数（含按目录排除的整批文件） */
    private int manualExcludedCount;

    /** 本次会写进补丁的文件数（新增 + 修改，已扣掉手动排除的） */
    private int patchFileCount;

    /** 本次超过「最大补丁文件数量」上限 */
    private boolean limitExceeded;

    /** 只做了差异比对、没有生成补丁目录和压缩包 */
    private boolean preview;

    private long unchangedCount;

    /** 内容只在行分隔符（CRLF / LF / CR）上不同、因此被忽略（不算修改）的文件数 */
    private long lineEndingIgnoredCount;

    /** .class 只差编译噪音（调试信息 / @Generated / 常量池顺序）而被忽略的文件数 */
    private long classNoiseIgnoredCount;

    /**
     * 被判成「运行时等价」而忽略掉的文件明细（class 编译信息差异 + 只差行分隔符）：
     * 不在差异树里，但要能逐条核对是哪些文件没进补丁，清单和页面上都列出来。
     */
    private List<IgnoredFile> ignoredFiles = new ArrayList<IgnoredFile>();

    /** 写入补丁的字节数 */
    private long copiedBytes;

    /** 压缩包大小，字节 */
    private long zipBytes;

    /** 耗时，毫秒 */
    private long durationMs;

    private List<FileChange> changes = new ArrayList<FileChange>();

    /** 明细是否被截断 */
    private boolean detailTruncated;

    /** 明细里省掉（没返回）的「删除」条目数量；新增 / 修改永远优先保留 */
    private int detailDeletedOmitted;
}
