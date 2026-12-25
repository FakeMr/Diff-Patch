package net.transino.diffpatch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.ApplicationPidFileWriter;

@SpringBootApplication
public class DiffPatchApplication {

    public static void main(String[] args) {
        // 需要弹出系统文件选择框，必须关掉 Spring Boot 默认的无头模式
        System.setProperty("java.awt.headless", "false");
        SpringApplication app = new SpringApplication(DiffPatchApplication.class);
        // 启动时在应用目录生成 application.pid，便于脚本停机
        app.addListeners(new ApplicationPidFileWriter("application.pid"));
        app.run(args);
    }
}
