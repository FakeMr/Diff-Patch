package net.transino.diffpatch.web;

import net.transino.diffpatch.service.DesktopService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 页面里的「浏览本机目录」接口：给前端自绘的路径选择弹框提供数据，
 * 一次返回当前目录、上级目录、快捷位置、磁盘根、子目录和（文件模式下的）文件。
 *
 * <p>之所以不用 Swing 的系统选择框：那个框是 JDK 自带的老式界面，和页面风格差太远；
 * 改成网页弹框后风格统一，还能默认打开桌面、按后缀过滤、双击进目录。</p>
 */
@RestController
@RequestMapping("/api/path")
public class PathBrowseController {

    private static final Logger log = LoggerFactory.getLogger(PathBrowseController.class);

    /** 单个目录一次最多列这么多条，避免在大目录上卡住 */
    private static final int MAX_ENTRIES = 1000;

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final DesktopService desktopService;

    public PathBrowseController(DesktopService desktopService) {
        this.desktopService = desktopService;
    }

    /**
     * @param path 想打开的路径：目录就用它；文件就打开它所在目录并把它标成已选；空则默认桌面
     * @param mode dir = 选文件夹（只列目录）；file = 选文件（目录 + 匹配后缀的文件）
     * @param ext  文件模式下的后缀过滤，逗号分隔，例如 war,zip,jar；为空表示不限
     */
    @GetMapping("/browse")
    public ApiResponse<Map<String, Object>> browse(@RequestParam(required = false) String path,
                                                   @RequestParam(required = false, defaultValue = "dir") String mode,
                                                   @RequestParam(required = false) String ext) {
        if (!desktopService.isPickerEnabled()) {
            return ApiResponse.fail("已关闭本机目录浏览（diff-patch.picker-enabled=false），请直接填写路径");
        }
        boolean fileMode = "file".equalsIgnoreCase(mode);
        String[] extensions = splitExtensions(ext);
        try {
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            Path dir = resolveStart(path);
            if (dir == null) {
                return ApiResponse.fail("找不到可浏览的目录，请直接填写路径");
            }
            data.put("path", dir.toAbsolutePath().toString());
            Path parent = dir.getParent();
            data.put("parent", parent == null ? null : parent.toAbsolutePath().toString());
            data.put("shortcuts", shortcuts());
            data.put("roots", roots());
            Map<String, Object> listing = list(dir, fileMode, extensions);
            data.putAll(listing);
            data.put("fileMode", fileMode);
            data.put("extensions", extensions);
            data.put("picked", pickedFile(path, dir));
            return ApiResponse.ok(data);
        } catch (IOException e) {
            log.warn("浏览目录失败: {}", e.getMessage());
            return ApiResponse.fail("无法读取目录: " + e.getMessage());
        }
    }

    /** 起始目录：空 → 桌面；给了目录 → 它；给了文件 → 所在目录；路径不存在 → 逐级往上找，最后退回桌面 */
    private Path resolveStart(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return desktopService.defaultStartDirectory();
        }
        Path given;
        try {
            given = Paths.get(raw.trim());
        } catch (Exception e) {
            return desktopService.defaultStartDirectory();
        }
        try {
            if (Files.isDirectory(given)) {
                return given.toAbsolutePath().normalize();
            }
            if (Files.isRegularFile(given)) {
                Path parent = given.toAbsolutePath().normalize().getParent();
                return parent == null ? desktopService.defaultStartDirectory() : parent;
            }
            Path probe = given.toAbsolutePath().normalize();
            while (probe != null && !Files.isDirectory(probe)) {
                probe = probe.getParent();
            }
            return probe == null ? desktopService.defaultStartDirectory() : probe;
        } catch (Exception e) {
            return desktopService.defaultStartDirectory();
        }
    }

    /** 已经是完整文件路径时，前端用它把那条文件置为已选 */
    private String pickedFile(String raw, Path dir) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            Path given = Paths.get(raw.trim()).toAbsolutePath().normalize();
            if (Files.isRegularFile(given) && given.getParent() != null
                    && given.getParent().equals(dir.toAbsolutePath().normalize())) {
                return given.toString();
            }
        } catch (Exception e) {
            // 忽略：不是合法路径就当作没选中
        }
        return null;
    }

    private Map<String, Object> list(Path dir, boolean fileMode, String[] extensions) throws IOException {
        List<Map<String, Object>> dirs = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> files = new ArrayList<Map<String, Object>>();
        boolean truncated = false;
        int count = 0;
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> entries = new ArrayList<Path>();
            stream.forEach(entries::add);
            entries.sort(Comparator.comparing((Path item) -> item.getFileName() == null
                    ? "" : item.getFileName().toString(), String.CASE_INSENSITIVE_ORDER));
            for (Path entry : entries) {
                if (count >= MAX_ENTRIES) {
                    truncated = true;
                    break;
                }
                try {
                    if (Files.isHidden(entry)) {
                        continue;
                    }
                } catch (IOException ignored) {
                    // 取不到隐藏属性就照常列出来
                }
                String name = entry.getFileName() == null ? "" : entry.getFileName().toString();
                if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) || Files.isDirectory(entry)) {
                    dirs.add(entryOf(name, entry, true));
                    count++;
                    continue;
                }
                if (!fileMode) {
                    continue;
                }
                if (extensions.length > 0 && !matchExtension(name, extensions)) {
                    continue;
                }
                Map<String, Object> item = entryOf(name, entry, false);
                item.put("size", Files.size(entry));
                try {
                    FileTime time = Files.getLastModifiedTime(entry);
                    item.put("modified", TIME_FORMAT.format(Instant.ofEpochMilli(time.toMillis())));
                } catch (Exception ignored) {
                    item.put("modified", "");
                }
                files.add(item);
                count++;
            }
        }
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("dirs", dirs);
        data.put("files", files);
        data.put("truncated", truncated);
        return data;
    }

    private Map<String, Object> entryOf(String name, Path entry, boolean directory) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("name", name);
        item.put("path", entry.toAbsolutePath().toString());
        item.put("directory", directory);
        return item;
    }

    private boolean matchExtension(String name, String[] extensions) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : extensions) {
            if (lower.endsWith("." + ext)) {
                return true;
            }
        }
        return false;
    }

    private String[] splitExtensions(String ext) {
        if (ext == null || ext.trim().isEmpty()) {
            return new String[0];
        }
        List<String> result = new ArrayList<String>();
        for (String item : ext.trim().split("[,\\s]+")) {
            String clean = item.trim().toLowerCase(Locale.ROOT);
            if (clean.startsWith(".")) {
                clean = clean.substring(1);
            }
            if (!clean.isEmpty()) {
                result.add(clean);
            }
        }
        return result.toArray(new String[0]);
    }

    /** 左侧快捷位置：桌面、下载、文档、用户目录、工具所在目录 */
    private List<Map<String, Object>> shortcuts() {
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        addShortcut(items, "桌面", desktopService.desktopDirectory());
        addShortcut(items, "下载", desktopService.userSubDirectory("Downloads"));
        addShortcut(items, "文档", desktopService.userSubDirectory("Documents"));
        addShortcut(items, "用户目录", Paths.get(System.getProperty("user.home", ".")));
        addShortcut(items, "工具所在目录", Paths.get(System.getProperty("user.dir", ".")));
        return items;
    }

    private void addShortcut(List<Map<String, Object>> items, String label, Path path) {
        if (path == null || !Files.isDirectory(path)) {
            return;
        }
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("label", label);
        item.put("path", path.toAbsolutePath().normalize().toString());
        items.add(item);
    }

    /** 磁盘根：Windows 下是 C:\、D:\ …，其它系统就一个 / */
    private List<Map<String, Object>> roots() {
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        File[] roots = File.listRoots();
        if (roots == null) {
            return items;
        }
        for (File root : roots) {
            if (root == null || !root.exists()) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            String label = root.getPath();
            item.put("label", label.endsWith("\\") && label.length() == 3 ? label.substring(0, 2) : label);
            item.put("path", root.getAbsolutePath());
            items.add(item);
        }
        return items;
    }
}
