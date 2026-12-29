package net.transino.diffpatch.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 补丁工具的可调参数，均可通过 application.yml 覆盖。
 */
@Data
@Component
@ConfigurationProperties(prefix = "diff-patch")
public class DiffPatchProperties {

    /** 比对时忽略的路径（Ant 风格通配），例如 /**\/*.iml、WEB-INF/lib/*-sources.jar */
    private List<String> excludes = new ArrayList<String>();

    /** 是否允许由服务端弹出系统文件选择框（无界面的服务器上应关闭，改为手动填路径） */
    private boolean pickerEnabled = true;

    /** 是否在补丁目录内生成 patch-manifest.txt 清单 */
    private boolean manifestEnabled = true;

    /**
     * 来源选择方式：
     * local = 本机系统对话框（直接读真实路径，默认）；
     * browser = 浏览器选择文件夹 / war 包并上传到服务端。
     */
    private String pickerMode = "local";

    /** 服务器对比模式下的上传存放目录，留空 = jar 包所在目录下的 uploads */
    private String uploadDir = "";

    /** 单个补丁最多保留的明细条数（防止极端情况把页面撑爆），超出后仅统计不展示 */
    private int maxDetailSize = 5000;

    /** 页面「设置」持久化文件路径，留空则为 ~/diff-patch/settings.json */
    private String settingsFile = "";

    /** 最大补丁文件数量：只认 application.yml（页面上不再提供修改入口），超过就不生成补丁 */
    private int defaultMaxPatchFiles = 20;

    /**
     * 比对文本文件时是否忽略行分隔符差异（CRLF / LF / CR 视为相同）。
     * 默认开启：同一份代码在不同系统上重新打包，行尾常常被改成另一种，开启后这种文件不会进补丁。
     */
    private boolean ignoreLineEndings = true;

    /** 视为文本的文件后缀（小写，不含点），留空表示用内置默认列表（html/css/js/xml/properties 等）。只认 application.yml。 */
    private List<String> textExtensions = new ArrayList<String>();

    /**
     * 是否忽略 .class 的「编译噪音」：调试信息、{@code @lombok.Generated}、常量池顺序这类
     * 不影响运行的区别不算修改，只有字节码 / 常量内容 / RUNTIME 注解 / 参数名变了才算修改。
     * 默认关闭，比较保守：class 一律逐字节比。
     */
    private boolean ignoreClassCompileNoise = false;

    /**
     * 在「忽略 class 编译噪音」之上再加一层：把字符串拼接写法的差异也当噪音。
     * 例如 {@code append("日") + append("无数据")} 与 {@code append("日无数据")} 拼出来的文案一样，
     * 只是 javac 折叠相邻常量的方式不同。默认开启（这类差异几乎都是重新编译造成的）。
     */
    private boolean ignoreConcatCompileNoise = true;

    /**
     * 「排除配置文件后缀」在设置弹框里可勾选的候选项（小写、不含点）。只认 application.yml，
     * 想增减候选就在 yml 里改 {@code diff-patch.config-extensions}。
     */
    private List<String> configExtensions = new ArrayList<String>();

    /**
     * 「排除配置文件后缀」的默认勾选值：默认空，表示谁都不排除。
     * 页面保存过之后以保存值为准（写在 settings.json 的 excludedExtensions 里）。
     */
    private List<String> excludeConfigExtensions = new ArrayList<String>();
}
