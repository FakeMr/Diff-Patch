package net.transino.diffpatch.domain;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 补丁发布的校验结果 + 发布结果。
 *
 * <p>校验阶段填充 {@code patchable} / {@code deletedEntries} 和三类不一致清单；
 * 发布成功后再填充 {@code added} / {@code replaced} / {@code deleted} / {@code absent}。</p>
 */
@Data
public class PublishReport {

    /** 校验是否通过；不通过时不会发布 */
    private boolean ok;

    /** 目标目录已经和补丁内容一致：无需重复发布 */
    private boolean upToDate;

    /** 总体提示信息 */
    private String message;

    private String patchPath;

    private String targetPath;

    /** 清单头部的统计说明（新增 N 个、修改 N 个……） */
    private String manifestSummary;

    /** 清单里要写入补丁的条目：新增 / 修改 / 版本变化 */
    private List<PublishEntry> patchable = new ArrayList<PublishEntry>();

    /** 清单里标注要删除的条目 */
    private List<PublishEntry> deletedEntries = new ArrayList<PublishEntry>();

    /** 不一致：清单里有、补丁包里找不到的文件 */
    private List<String> missingInPackage = new ArrayList<String>();

    /** 不一致：补丁包里有、清单里没列的文件 */
    private List<String> extraInPackage = new ArrayList<String>();

    /** 不一致：清单记录的大小与补丁包实际大小对不上 */
    private List<String> sizeMismatch = new ArrayList<String>();

    /** 不一致：清单里的路径不合法（绝对路径、带 .. 想跳出目标目录） */
    private List<String> invalidPaths = new ArrayList<String>();

    /** 发布结果：目标目录里原本没有、本次新增的文件 */
    private List<PublishEntry> added = new ArrayList<PublishEntry>();

    /** 发布结果：目标目录里原本已有、被覆盖替换的文件 */
    private List<PublishEntry> replaced = new ArrayList<PublishEntry>();

    /** 发布结果：已从目标目录删除的文件 */
    private List<PublishEntry> deleted = new ArrayList<PublishEntry>();

    /** 发布结果：清单要求删除，但目标目录里原本就没有的文件 */
    private List<PublishEntry> absent = new ArrayList<PublishEntry>();

    public int getAddedCount() {
        return added.size();
    }

    public int getReplacedCount() {
        return replaced.size();
    }

    public int getDeletedCount() {
        return deleted.size();
    }

    public int getAbsentCount() {
        return absent.size();
    }
}
