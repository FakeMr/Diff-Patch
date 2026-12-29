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

    /** jar 版本变化的对数（属于修改，单独统计便于展示） */
    private int upgradedCount;

    /** 已排除（命中设置里勾选的排除后缀，不进补丁）的文件数 */
    private int excludedCount;

    /** 版本变化里真正升版本的数量 */
    private int jarUpgradeCount;

    /** 版本变化里降版本的数量 */
    private int jarDowngradeCount;

    /** 需要写入补丁的文件数（新增 + 修改，其中修改包含版本升级） */
    public int getPatchFileCount() {
        return addedCount + modifiedCount;
    }
}
