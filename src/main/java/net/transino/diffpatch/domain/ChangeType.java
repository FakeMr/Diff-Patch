package net.transino.diffpatch.domain;

/**
 * 差异类型。
 */
public enum ChangeType {

    /** 新版本新增的文件 */
    ADDED("新增"),
    /** 两版内容不同的文件 */
    MODIFIED("修改"),
    /** jar 包版本变化：同一目录下同一 artifact 的旧 jar 被新版本 jar 取代，属于修改，不算新增/删除（可能是升级，也可能是降级） */
    UPGRADED("版本变化"),
    /** 新版本已删除的文件（只做提示，不进入补丁） */
    DELETED("删除"),
    /** 命中设置里「排除配置文件后缀」的文件：只在清单里提示，不进入补丁（通常要按环境手工合并） */
    EXCLUDED("已排除");

    private final String label;

    ChangeType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** 是否需要写入补丁（新增、修改、版本变化都要写；删除、已排除不写） */
    public boolean isPatchable() {
        return this == ADDED || this == MODIFIED || this == UPGRADED;
    }
}
