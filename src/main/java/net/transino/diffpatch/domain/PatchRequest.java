package net.transino.diffpatch.domain;

import lombok.Data;

import javax.validation.constraints.NotBlank;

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
}
