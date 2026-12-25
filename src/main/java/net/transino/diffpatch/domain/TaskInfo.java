package net.transino.diffpatch.domain;

import lombok.Data;

/**
 * 异步任务状态。
 */
@Data
public class TaskInfo {

    public enum State {
        PENDING, RUNNING, SUCCESS, FAILED
    }

    private String id;

    private State state = State.PENDING;

    /** 当前阶段：SCAN / COMPARE / COPY / ZIP / DONE */
    private String phase = "PENDING";

    private String message = "排队中";

    private long current;

    private long total;

    private String createdAt;

    private String finishedAt;

    private PatchResult result;

    /** 差异统计，仅在超过最大补丁文件数量时返回，供页面「差异详情」展示 */
    private DiffSummary summary;

    private String error;
}
