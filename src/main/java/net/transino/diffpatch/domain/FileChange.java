package net.transino.diffpatch.domain;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 一条文件差异记录。
 */
@Data
@NoArgsConstructor
public class FileChange {

    /** 相对路径，统一使用 / 分隔，与被比较来源内部目录结构一致（版本升级时为「新版本」的路径） */
    private String path;

    private ChangeType type;

    /** 新版本文件大小（字节）；删除的文件为 0 */
    private long newSize;

    /** 旧版本文件大小（字节）；新增的文件为 -1 */
    private long oldSize;

    /** 版本变化时的旧版本路径（例如 WEB-INF/lib/xxx-1.8.13.jar），其它类型为 null */
    private String oldPath;

    /** 版本变化时旧 jar 的版本号（例如 1.3.7），其它类型为 null */
    private String oldVersion;

    /** 版本变化时新 jar 的版本号（例如 1.3.6），其它类型为 null */
    private String newVersion;

    /** 版本变化的方向：upgrade（升级）/ downgrade（降级）/ change（版本号相同或无法比较），其它类型为 null */
    private String versionDirection;

    /** 「已排除」的文件在被排除前的类型（ADDED / MODIFIED / DELETED），其它类型为 null */
    private ChangeType excludedFrom;

    /** 「已排除」的原因：config（命中设置里的排除后缀）/ manual（页面上手动排除），其它类型为 null */
    private String excludeReason;

    /** 新版本文件内容的 SHA-256（十六进制小写），删除的文件为 null */
    private String newHash;

    /** 旧版本文件内容的 SHA-256（十六进制小写），新增的文件为 null */
    private String oldHash;

    public FileChange(String path, ChangeType type, long newSize, long oldSize) {
        this.path = path;
        this.type = type;
        this.newSize = newSize;
        this.oldSize = oldSize;
    }
}
