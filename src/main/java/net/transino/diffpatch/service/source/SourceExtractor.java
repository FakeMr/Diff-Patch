package net.transino.diffpatch.service.source;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 来源解析器：把「文件夹 / war 包 / 其它归档包」统一解析成一个可遍历的目录。
 * 后续要支持新格式（例如 tar、7z、jar-in-jar），只需实现本接口并注册到 SourceResolver。
 */
public interface SourceExtractor {

    /** 该解析器能否处理这个来源 */
    boolean supports(Path source);

    /** 解析来源，把内容落到 workDir 下，返回用于比对的根目录 */
    Path extract(Path source, Path workDir) throws IOException;

    /** 来源类型名称，用于页面展示 */
    String typeName();
}
