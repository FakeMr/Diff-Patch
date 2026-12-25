package net.transino.diffpatch.service.source;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.nio.file.Path;

/**
 * 解析后的来源信息。
 */
@Data
@AllArgsConstructor
public class ResolvedSource {

    /** 用户填写的原始路径 */
    private Path source;

    /** 实际用于比对的根目录（文件夹即自身，压缩包为解压目录） */
    private Path root;

    /** 来源类型：文件夹 / 压缩包 */
    private String typeName;
}
