package net.transino.diffpatch;

import net.transino.diffpatch.config.StartupReporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

import java.awt.Desktop;
import java.net.URI;

/**
 * 本地开发用启动类：在 IDEA 里直接运行本类即可。
 *
 * <p>它做的事和 {@link DiffPatchApplication} 完全一样（同一个 Spring 容器、同样的配置），
 * 只是多了一步：容器启动好之后自动用默认浏览器打开工具页面，
 * 省得每次都要自己去地址栏敲 http://localhost:8080。</p>
 *
 * <p>不想自动开浏览器时，给运行参数加 {@code --diff-patch.open-browser=false}
 * （或在 VM options 里加 {@code -Ddiff-patch.open-browser=false}）。</p>
 *
 * <p>注意：这不是生产入口，打包出来的 jar 仍然以 {@link DiffPatchApplication} 作为 Main-Class，
 * 所以本类可以随意改、随意删，不影响 {@code java -jar} 的启动方式。</p>
 */
public class DevLauncher {

    private static final Logger log = LoggerFactory.getLogger(DevLauncher.class);

    public static void main(String[] args) {
        // 页面上的「选择目录」要弹系统对话框，必须关掉无头模式，否则抛 HeadlessException
        System.setProperty("java.awt.headless", "false");

        ConfigurableApplicationContext context = SpringApplication.run(DiffPatchApplication.class, args);

        // 启动横幅由 StartupReporter 统一打印（jar 启动时也一样），这里只负责开浏览器
        String url = StartupReporter.accessUrl(context);
        Environment env = context.getEnvironment();
        if (env.getProperty("diff-patch.open-browser", Boolean.class, Boolean.TRUE)) {
            openBrowser(url);
        } else {
            log.info("已配置 diff-patch.open-browser=false，不自动打开浏览器");
        }
    }

    /**
     * 优先用 {@link Desktop}，失败时按操作系统退回到系统命令，最后只打印地址让人手动打开。
     * 打不开浏览器不算致命错误，服务照常运行。
     */
    private static void openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(new URI(url));
                log.info("已用默认浏览器打开：{}", url);
                return;
            }
            log.warn("当前环境不支持 Desktop.browse，改用系统命令打开");
        } catch (Exception e) {
            log.warn("Desktop.browse 打开浏览器失败：{}", e.getMessage());
        }

        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("win")) {
                Runtime.getRuntime().exec(new String[]{"rundll32", "url.dll,FileProtocolHandler", url});
            } else if (os.contains("mac")) {
                Runtime.getRuntime().exec(new String[]{"open", url});
            } else {
                Runtime.getRuntime().exec(new String[]{"xdg-open", url});
            }
            log.info("已通过系统命令打开：{}", url);
        } catch (Exception e) {
            log.warn("自动打开浏览器失败，请手动访问：{}", url);
        }
    }
}
