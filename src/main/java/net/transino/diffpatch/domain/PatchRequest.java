package net.transino.diffpatch.domain;

import lombok.Data;

import javax.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;

/**
 * 生成补丁的请求参数。
 */
@Data
public class PatchRequest {

    /** 新版本来源：文件夹路径，或 war / zip / jar 包路径 */
    @NotBlank(message = "请填写新版本地址")
    private String newPath;

    /** 旧版本来源：文件夹路径，或 war / zip / jar 包路径 */
    @NotBlank(message = "请填写旧版本地址")
    private String oldPath;

    /** 补丁输出目录，留空则默认与新版本来源同目录 */
    private String outputDir;

    /** 补丁名称前缀，留空则为 patch */
    private String patchName;

    /**
     * 是否真的写出补丁文件。false 表示只做「文件差异」：比对完把结果返回页面，不建补丁目录、不压 zip。
     */
    private boolean writePatch = true;

    /**
     * 页面上手动排除的路径：可以是单个文件（相对路径），也可以是目录（以 / 结尾，或写成目录名）。
     * 命中的差异不写进补丁，但比对、统计、差异树里照样能看到。
     */
    private List<String> excludedPaths;

    /** 手动排除后又被「恢复」回来的单个文件（优先级高于目录排除） */
    private List<String> includedPaths;

    public List<String> getExcludedPaths() {
        return excludedPaths == null ? new ArrayList<String>() : excludedPaths;
    }

    public List<String> getIncludedPaths() {
        return includedPaths == null ? new ArrayList<String>() : includedPaths;
    }
}
