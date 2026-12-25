package net.transino.diffpatch.domain;

/**
 * 差异类型。
 */
public enum ChangeType {

    /** 新版本新增的文件 */
    ADDED("新增"),
    /** 两版内容不同的文件 */
    MODIFIED("修改"),
    /** 新版本已删除的文件（只做提示，不进入补丁） */
    DELETED("删除");

    private final String label;

    ChangeType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
