package net.transino.diffpatch.domain;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 一条文件差异记录。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FileChange {

    /** 相对路径，统一使用 / 分隔，与被比较来源内部目录结构一致 */
    private String path;

    private ChangeType type;

    /** 新版本文件大小（字节）；删除的文件为 0 */
    private long newSize;

    /** 旧版本文件大小（字节）；新增的文件为 -1 */
    private long oldSize;
}
