package net.transino.diffpatch.service;

import net.transino.diffpatch.config.DiffPatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 桌面交互：在服务端弹出真正的系统文件 / 文件夹选择框，以及在资源管理器里打开结果目录。
 * 因为工具就跑在发布人员的 Windows 机器上，这样比浏览器上传整包更轻、更快。
 */
@Service
public class DesktopService {

    private static final Logger log = LoggerFactory.getLogger(DesktopService.class);

    /** 同一时刻只允许一个选择框，避免弹出一堆 */
    private final Object pickerLock = new Object();

    private final DiffPatchProperties properties;

    public DesktopService(DiffPatchProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void initLookAndFeel() {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception e) {
            log.debug("设置系统外观失败，使用默认外观", e);
        }
    }

    public boolean isPickerAvailable() {
        return properties.isPickerEnabled() && !GraphicsEnvironment.isHeadless();
    }

    /**
     * 弹出文件夹选择框。
     *
     * @return 选中的绝对路径；用户取消返回 null
     */
    public String pickDirectory(String title) {
        return pick(title, true, null);
    }

    /**
     * 弹出文件选择框。
     *
     * @param extension 限定扩展名，例如 war、zip，为空表示不限
     * @return 选中的绝对路径；用户取消返回 null
     */
    public String pickFile(String title, String extension) {
        return pick(title, false, extension);
    }

    private String pick(String title, boolean directory, String extension) {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalStateException("当前运行在没有图形界面的环境，无法弹出选择框，请直接填写路径");
        }
        if (!properties.isPickerEnabled()) {
            throw new IllegalStateException("已关闭系统选择框（diff-patch.picker-enabled=false），请直接填写路径");
        }
        synchronized (pickerLock) {
            final String[] selected = new String[1];
            try {
                SwingUtilities.invokeAndWait(() -> {
                    JFileChooser chooser = new JFileChooser();
                    chooser.setDialogTitle(title == null || title.trim().isEmpty() ? "请选择" : title);
                    if (directory) {
                        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                        chooser.setAcceptAllFileFilterUsed(false);
                    } else {
                        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
                        chooser.setAcceptAllFileFilterUsed(true);
                        if (extension != null && !extension.trim().isEmpty()) {
                            // 支持一次给多个后缀（逗号或空格分隔），例如 war,zip,jar
                            String[] extensions = extension.trim().split("[,\\s]+");
                            StringBuilder label = new StringBuilder();
                            for (String item : extensions) {
                                if (item.trim().isEmpty()) {
                                    continue;
                                }
                                if (label.length() > 0) {
                                    label.append(", ");
                                }
                                label.append('*').append('.').append(item.trim());
                            }
                            chooser.setFileFilter(new FileNameExtensionFilter(
                                    "支持的文件 (" + label + ")", extensions));
                        }
                    }
                    int option = chooser.showDialog(null, "选择");
                    if (option == JFileChooser.APPROVE_OPTION && chooser.getSelectedFile() != null) {
                        selected[0] = chooser.getSelectedFile().getAbsolutePath();
                    }
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待选择文件被中断", e);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                throw new IllegalStateException("弹出选择框失败: " + cause.getMessage(), cause);
            }
            return selected[0];
        }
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
