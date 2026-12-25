package net.transino.diffpatch;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.server.LocalServerPort;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 启动上下文并验证接口与页面可用，保证打包后的应用能正常起来。
 * 地址按 server.servlet.context-path 拼接，这样以后改 context-path 测试也不会失效。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DiffPatchApplicationTests {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Value("${server.servlet.context-path:/}")
    private String contextPath;

    @Test
    void contextLoads() {
        assertThat(port).isGreaterThan(0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void pingEndpointReturnsUp() {
        Map<String, Object> body = restTemplate.getForObject(url("/api/ping"), Map.class);
        assertThat(body).isNotNull();
        assertThat(body.get("status")).isEqualTo("UP");
    }

    @Test
    void pageIsServedAtContextPath() {
        String html = restTemplate.getForObject(url("/"), String.class);
        assertThat(html).contains("补丁生成工具").contains("Diff Patch");
    }

    private String url(String path) {
        String base = contextPath == null ? "" : contextPath.trim();
        if (base.isEmpty() || "/".equals(base)) {
            base = "/";
        } else {
            if (!base.startsWith("/")) {
                base = "/" + base;
            }
            if (!base.endsWith("/")) {
                base = base + "/";
            }
        }
        String suffix = path != null && path.startsWith("/") ? path.substring(1) : path;
        return "http://localhost:" + port + base + (suffix == null ? "" : suffix);
    }
}
