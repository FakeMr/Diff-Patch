package net.transino.diffpatch.service;

import net.transino.diffpatch.domain.DiffSummary;

/**
 * 差异文件数超过「最大补丁文件数量」时抛出，携带统计信息供页面「差异详情」展示。
 */
public class PatchLimitExceededException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient DiffSummary summary;

    public PatchLimitExceededException(String message, DiffSummary summary) {
        super(message);
        this.summary = summary;
    }

    public DiffSummary getSummary() {
        return summary;
    }
}
