package net.transino.diffpatch.domain;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 发布清单 / 发布结果里的一条文件记录。
 */
@Data
@NoArgsConstructor
public class PublishEntry {

    /** 相对路径，统一用 / 分隔，与补丁内部结构一致 */
    private String path;

    /** 清单里的类型：ADDED（新增）/ MODIFIED（修改）/ UPGRADED（版本变化）/ DELETED（删除） */
    private String type;

    /** 版本变化时的旧版本路径（其它类型为 null） */
    private String oldPath;

    /** 新版本文件大小（字节）；删除文件为 0 */
    private long newSize;

    /** 旧版本文件大小（字节）；新增文件为 -1 */
    private long oldSize;

    /** 部署结果备注（例如目标目录里原本就没有这个文件） */
    private String note;

    /** 部署后的处理结果：ADDED（新增）/ REPLACED（替换）/ DELETED（已删除）/ ABSENT（原本已不存在） */
    private String status;

    public PublishEntry(String path, String type, long newSize, long oldSize) {
        this.path = path;
        this.type = type;
        this.newSize = newSize;
        this.oldSize = oldSize;
    }
}
