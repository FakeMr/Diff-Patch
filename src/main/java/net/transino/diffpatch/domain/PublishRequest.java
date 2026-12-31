package net.transino.diffpatch.domain;

import lombok.Data;

import javax.validation.constraints.NotBlank;

/**
 * 补丁发布请求：选择本工具生成的补丁文件（zip / war / jar 包）和要发布到的程序路径（旧版本部署目录）。
 */
@Data
public class PublishRequest {

    /** 补丁 zip / war / jar 包路径 */
    @NotBlank(message = "请选择补丁文件")
    private String patchPath;

    /** 目标部署目录（程序路径），补丁按原结构覆盖到这里 */
    @NotBlank(message = "请选择程序路径（要发布到的部署目录）")
    private String targetPath;
}
