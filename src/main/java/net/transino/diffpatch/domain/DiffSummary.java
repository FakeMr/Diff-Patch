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

    /** 修改文件数（已包含 jar 版本升级） */
    private int modifiedCount;

    private int deletedCount;

    private long unchangedCount;

    /** 版本升级的 jar 对数（属于修改，单独统计便于展示） */
    private int upgradedCount;

    /** 需要写入补丁的文件数（新增 + 修改，其中修改包含版本升级） */
    public int getPatchFileCount() {
        return addedCount + modifiedCount;
    }
}
