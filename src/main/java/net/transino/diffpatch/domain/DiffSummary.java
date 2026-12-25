package net.transino.diffpatch.domain;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 仅用于展示的差异统计，不包含具体文件清单。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DiffSummary {

    private long newFileCount;

    private long oldFileCount;

    private int addedCount;

    private int modifiedCount;

    private int deletedCount;

    private long unchangedCount;

    /** 需要写入补丁的文件数（新增 + 修改） */
    public int getPatchFileCount() {
        return addedCount + modifiedCount;
    }
}
