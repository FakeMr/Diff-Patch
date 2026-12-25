package net.transino.diffpatch.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 启动完成后在控制台打印一段固定横幅，方便一眼确认服务是否真的起来了。
 *
 * <p>写成 Spring 监听器而不是塞进 main 方法，是因为这样「IDEA 里跑 DiffPatchApplication /
 * DevLauncher」和「java -jar diff-patch.jar」都会打印，行为完全一致，不用两处维护。</p>
 *
 * <p>用 logback（log.info）而不是 System.out 输出：JDK 18+ 下 System.out 用的是系统本机编码
 * （中文 Windows 是 GBK），而 IDEA 控制台按 UTF-8 解码，直接 println 中文会乱码；
 * 走日志则和项目其它日志同一个编码通道，IDEA 和命令行都不会花。</p>
 */
@Component
public class StartupReporter {

    private static final Logger log = LoggerFactory.getLogger(StartupReporter.class);

    private static final String LINE = "============================================================";

    private final ExpiryGuard expiryGuard;

    public StartupReporter(ExpiryGuard expiryGuard) {
        this.expiryGuard = expiryGuard;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void printBanner(ApplicationReadyEvent event) {
        String url = accessUrl(event.getApplicationContext());
        String nl = System.lineSeparator();
        StringBuilder banner = new StringBuilder();
        banner.append(nl)
                .append(LINE).append(nl)
                .append(" Diff Patch 启动完成").append(nl)
                .append(" 访问地址：").append(url).append(nl)
                .append(" Diff Patch 由郏高阳开发，源码开放，免费用于非商业用途；商业使用需获得作者授权（详见 LICENSE）。生成的补丁包请先在测试环境验证，作者不承担任何责任。严禁将本工具用于任何违法行为。").append(nl);
        if (expiryGuard.isExpired()) {
            banner.append(" 【版本已过期】").append(expiryGuard.getExpiredMessage()).append(nl);
        } else if (!expiryGuard.getExpireDateText().isEmpty()) {
            banner.append(" 本版本有效期至 ").append(expiryGuard.getExpireDateText()).append("（含当天有效）").append(nl);
        }
        banner.append(LINE);
        log.info(banner.toString());
        if (expiryGuard.isExpired()) {
            log.warn("启动检查：{}（有效期至 {}）", ExpiryGuard.EXPIRED_TEXT, expiryGuard.getExpireDateText());
        }
    }

    /**
     * 用实际启动的端口和 context-path 拼出访问地址（改了 server.port / context-path 也能对上）。
     */
    public static String accessUrl(ApplicationContext context) {
        int port = 8080;
        if (context instanceof WebServerApplicationContext) {
            port = ((WebServerApplicationContext) context).getWebServer().getPort();
        }
        String contextPath = context.getEnvironment().getProperty("server.servlet.context-path", "/");
        if (contextPath == null || contextPath.trim().isEmpty()) {
            contextPath = "/";
        }
        if (!contextPath.startsWith("/")) {
            contextPath = "/" + contextPath;
        }
        if (!contextPath.endsWith("/")) {
            contextPath = contextPath + "/";
        }
        return "http://localhost:" + port + contextPath;
    }
}
