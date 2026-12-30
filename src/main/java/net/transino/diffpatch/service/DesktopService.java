package net.transino.diffpatch.service;

import net.transino.diffpatch.config.DiffPatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 桌面相关的小工具：默认起始目录（桌面 / 下载 / 文档）和在资源管理器里打开结果目录。
 *
 * <p>路径选择框已经改成页面里的自绘弹框（见 {@code PathBrowseController}），
 * 不再用 JDK 自带的 Swing 系统对话框，所以这里只留目录相关的辅助方法。</p>
 */
@Service
public class DesktopService {

    private static final Logger log = LoggerFactory.getLogger(DesktopService.class);

    private final DiffPatchProperties properties;

    public DesktopService(DiffPatchProperties properties) {
        this.properties = properties;
    }

    /** 是否允许在页面里浏览本机目录（diff-patch.picker-enabled） */
    public boolean isPickerEnabled() {
        return properties.isPickerEnabled();
    }

    /** 路径选择框默认打开的目录：桌面（不存在就退回用户目录） */
    public Path defaultStartDirectory() {
        Path desktop = desktopDirectory();
        if (desktop != null) {
            return desktop;
        }
        return Paths.get(System.getProperty("user.home", ".")).toAbsolutePath().normalize();
    }

    /**
     * 桌面目录。Windows 上桌面可能被 OneDrive 接管（用户目录\OneDrive\Desktop），
     * 也可能被本地化成「桌面」，这里挨个探一遍。
     */
    public Path desktopDirectory() {
        String home = System.getProperty("user.home", ".");
        String[] candidates = {
                home + "\\Desktop",
                home + "\\OneDrive\\Desktop",
                home + "\\桌面",
                home + "\\OneDrive\\桌面"
        };
        for (String candidate : candidates) {
            Path path = Paths.get(candidate);
            if (Files.isDirectory(path)) {
                return path.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    /** 用户目录下的常见子目录（下载、文档），同样考虑 OneDrive 接管 */
    public Path userSubDirectory(String name) {
        String home = System.getProperty("user.home", ".");
        String[] candidates = {
                home + "\\" + name,
                home + "\\OneDrive\\" + name
        };
        for (String candidate : candidates) {
            Path path = Paths.get(candidate);
            if (Files.isDirectory(path)) {
                return path.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    /**
     * 在资源管理器中打开指定目录。
     */
    public void openDirectory(String path) {
        Path dir = Paths.get(path);
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("目录不存在: " + dir);
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(new File(path));
                return;
            }
        } catch (IOException e) {
            log.warn("Desktop.open 打开目录失败，尝试 explorer 命令: {}", e.getMessage());
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("win")) {
                new ProcessBuilder("explorer.exe", path).start();
            } else if (os.contains("mac")) {
                new ProcessBuilder("open", path).start();
            } else {
                new ProcessBuilder("xdg-open", path).start();
            }
        } catch (IOException e) {
            throw new IllegalStateException("打开目录失败: " + e.getMessage(), e);
        }
    }
}
