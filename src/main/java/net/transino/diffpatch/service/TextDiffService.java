package net.transino.diffpatch.service;

import net.transino.diffpatch.config.SettingsService;
import net.transino.diffpatch.domain.ChangeType;
import net.transino.diffpatch.domain.FileChange;
import net.transino.diffpatch.domain.PatchResult;
import net.transino.diffpatch.domain.PatchRequest;
import net.transino.diffpatch.domain.TaskInfo;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单个文本文件的差异预览：点「详情」时才调用，实时从原始来源读取新旧两份内容算逐行差异。
 * 比对阶段不做这件事，也不需要保留解压目录。
 */
@Service
public class TextDiffService {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** 超过这个大小就不在页面里比了，直接提示 */
    private static final long MAX_PREVIEW_BYTES = 2L * 1024 * 1024;

    /** 超过这个行数就不在页面里比了 */
    private static final int MAX_PREVIEW_LINES = 30000;

    /** LCS 表最多允许多少个单元格，超过就按整块替换展示 */
    private static final long MAX_LCS_CELLS = 4000000L;

    private final SettingsService settingsService;

    private final SourceFileReader reader;

    public TextDiffService(SettingsService settingsService, SourceFileReader reader) {
        this.settingsService = settingsService;
        this.reader = reader;
    }

    public Map<String, Object> diff(TaskInfo task, String relative) throws IOException {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("path", relative);

        PatchResult result = task.getResult();
        if (result == null) {
            throw new IllegalArgumentException("任务还没有完成，暂时不能查看差异");
        }
        FileChange change = findChange(result, relative);
        if (change == null) {
            throw new IllegalArgumentException("该文件不在本次差异列表里：" + relative);
        }
        ChangeType type = change.getType();
        // 「已排除」的文件内容照样能看，按它被排除前的类型处理
        ChangeType effective = type == ChangeType.EXCLUDED
                ? (change.getExcludedFrom() == null ? ChangeType.DELETED : change.getExcludedFrom())
                : type;
        PatchRequest request = task.getRequest();
        if (request == null) {
            throw new IllegalArgumentException("任务缺少来源信息，无法读取原文件");
        }
        if (effective == ChangeType.ADDED) {
            return addedPreview(relative, request);
        }
        if (effective != ChangeType.MODIFIED) {
            throw new IllegalArgumentException("只有「新增」「修改」的文本文件支持查看内容");
        }

        byte[] oldBytes = reader.read(request.getOldPath(), relative);
        byte[] newBytes = reader.read(request.getNewPath(), relative);

        if (!isText(relative, oldBytes, newBytes)) {
            data.put("viewable", false);
            data.put("message", "这个文件不是文本（或体积太大），无法做左右对照");
            return data;
        }
        if (oldBytes.length > MAX_PREVIEW_BYTES || newBytes.length > MAX_PREVIEW_BYTES) {
            data.put("viewable", false);
            data.put("message", "文件超过 2 MB，为免页面卡顿不做可视化对照，可直接打开原文件对比");
            return data;
        }

        String[] oldLines = splitLines(decode(oldBytes));
        String[] newLines = splitLines(decode(newBytes));
        if (oldLines.length > MAX_PREVIEW_LINES || newLines.length > MAX_PREVIEW_LINES) {
            data.put("viewable", false);
            data.put("message", "行数超过 " + MAX_PREVIEW_LINES + " 行，为免页面卡顿不做可视化对照");
            return data;
        }

        DiffOutcome outcome = diffLines(oldLines, newLines);

        data.put("viewable", true);
        data.put("mode", "modified");
        data.put("oldPath", change.getOldPath() == null ? relative : change.getOldPath());
        data.put("oldSize", oldBytes.length);
        data.put("newSize", newBytes.length);
        data.put("oldLineCount", oldLines.length);
        data.put("newLineCount", newLines.length);
        data.put("language", extensionOf(relative));
        data.put("rows", outcome.rows);
        data.put("stats", outcome.stats);
        data.put("coarse", outcome.coarse);
        return data;
    }

    /**
     * 新增文件的预览：旧版本没有这个文件，只把新版本内容整篇列出来（单栏，全部标成「新增」）。
     */
    private Map<String, Object> addedPreview(String relative, PatchRequest request) throws IOException {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("path", relative);
        data.put("mode", "added");

        byte[] newBytes = reader.read(request.getNewPath(), relative);
        if (!isText(relative, newBytes)) {
            data.put("viewable", false);
            data.put("message", "这个文件不是文本（或体积太大），只能看差异信息，无法预览内容");
            return data;
        }
        if (newBytes.length > MAX_PREVIEW_BYTES) {
            data.put("viewable", false);
            data.put("message", "文件超过 2 MB，为免页面卡顿不做可视化预览，可直接打开原文件查看");
            return data;
        }
        String[] newLines = splitLines(decode(newBytes));
        if (newLines.length > MAX_PREVIEW_LINES) {
            data.put("viewable", false);
            data.put("message", "行数超过 " + MAX_PREVIEW_LINES + " 行，为免页面卡顿不做可视化预览");
            return data;
        }

        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < newLines.length; i++) {
            rows.add(new Row("add", null, i + 1, null, newLines[i]).toMap());
        }
        Map<String, Object> stats = new LinkedHashMap<String, Object>();
        stats.put("added", newLines.length);
        stats.put("removed", 0);
        stats.put("modified", 0);

        data.put("viewable", true);
        data.put("newSize", newBytes.length);
        data.put("oldSize", 0);
        data.put("oldLineCount", 0);
        data.put("newLineCount", newLines.length);
        data.put("language", extensionOf(relative));
        data.put("rows", rows);
        data.put("stats", stats);
        data.put("coarse", Boolean.FALSE);
        return data;
    }

    private FileChange findChange(PatchResult result, String relative) {
        if (result.getChanges() == null) {
            return null;
        }
        for (FileChange change : result.getChanges()) {
            if (relative.equals(change.getPath())) {
                return change;
            }
        }
        return null;
    }

    /** 判断是否为可预览的文本：后缀命中「视为文本」→ 是；命中二进制后缀 → 否；其余按前 4KB 有没有 NUL 字节判断 */
    private boolean isText(String relative, byte[]... contents) {
        String extension = extensionOf(relative);
        if (!extension.isEmpty()) {
            List<String> texts = settingsService.getTextExtensions();
            if (texts != null && texts.contains(extension)) {
                return true;
            }
            if (PatchGenerator.BINARY_EXTENSIONS.contains(extension)) {
                return false;
            }
        }
        for (byte[] bytes : contents) {
            if (bytes == null) {
                continue;
            }
            if (bytes.length > 4L * 1024 * 1024) {
                return false;
            }
            if (hasNulByte(bytes)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasNulByte(byte[] bytes) {
        int limit = Math.min(bytes.length, 4096);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private String extensionOf(String relative) {
        String name = relative;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1).toLowerCase() : "";
    }

    private String decode(byte[] bytes) {
        String text = new String(bytes, UTF8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return text;
    }

    /** 统一换成 \n 再按行切；末尾的换行不算多出一行 */
    private String[] splitLines(String text) {
        if (text.isEmpty()) {
            return new String[0];
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        if (normalized.endsWith("\n")) {
            return Arrays.copyOf(lines, lines.length - 1);
        }
        return lines;
    }

    // ---------------- 逐行差异（公共前后缀裁剪 + 中间区域 LCS）

    private static final class Row {

        private String type;

        private Integer oldNo;

        private Integer newNo;

        private String oldText;

        private String newText;

        private int[] oldHunk;

        private int[] newHunk;

        private Row(String type, Integer oldNo, Integer newNo, String oldText, String newText) {
            this.type = type;
            this.oldNo = oldNo;
            this.newNo = newNo;
            this.oldText = oldText;
            this.newText = newText;
        }

        private Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("type", type);
            map.put("oldNo", oldNo);
            map.put("newNo", newNo);
            map.put("oldText", oldText);
            map.put("newText", newText);
            if (oldHunk != null) {
                map.put("oldHunk", new int[]{oldHunk[0], oldHunk[1]});
            }
            if (newHunk != null) {
                map.put("newHunk", new int[]{newHunk[0], newHunk[1]});
            }
            return map;
        }
    }

    private static final class DiffOutcome {

        private final List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();

        private final Map<String, Object> stats = new LinkedHashMap<String, Object>();

        private boolean coarse;
    }

    private DiffOutcome diffLines(String[] a, String[] b) {
        int n = a.length;
        int m = b.length;
        int prefix = 0;
        while (prefix < n && prefix < m && a[prefix].equals(b[prefix])) {
            prefix++;
        }
        int suffix = 0;
        while (suffix < n - prefix && suffix < m - prefix && a[n - 1 - suffix].equals(b[m - 1 - suffix])) {
            suffix++;
        }

        DiffOutcome outcome = new DiffOutcome();
        for (int i = 0; i < prefix; i++) {
            outcome.rows.add(new Row("same", i + 1, i + 1, a[i], a[i]).toMap());
        }

        int midOld = n - prefix - suffix;
        int midNew = m - prefix - suffix;
        List<Row> middle = new ArrayList<Row>();
        if (midOld > 0 || midNew > 0) {
            if (midOld > 0 && midNew > 0 && (long) (midOld + 1) * (midNew + 1) <= MAX_LCS_CELLS) {
                middle = lcsRows(a, b, prefix, midOld, midNew);
            } else {
                outcome.coarse = midOld > 0 && midNew > 0;
                for (int i = 0; i < midOld; i++) {
                    int index = prefix + i;
                    middle.add(new Row("del", index + 1, null, a[index], null));
                }
                for (int j = 0; j < midNew; j++) {
                    int index = prefix + j;
                    middle.add(new Row("add", null, index + 1, null, b[index]));
                }
            }
        }

        int added = 0;
        int removed = 0;
        int modified = 0;
        List<Row> paired = pairModified(middle);
        for (Row row : paired) {
            if ("add".equals(row.type)) {
                added++;
            } else if ("del".equals(row.type)) {
                removed++;
            } else if ("mod".equals(row.type)) {
                modified++;
            }
            outcome.rows.add(row.toMap());
        }

        for (int i = 0; i < suffix; i++) {
            int oldIndex = n - suffix + i;
            int newIndex = m - suffix + i;
            outcome.rows.add(new Row("same", oldIndex + 1, newIndex + 1, a[oldIndex], b[newIndex]).toMap());
        }

        outcome.stats.put("added", added);
        outcome.stats.put("removed", removed);
        outcome.stats.put("modified", modified);
        return outcome;
    }

    /** 中间区域用 LCS（从尾部向前算表，回溯时从头向后走） */
    private List<Row> lcsRows(String[] a, String[] b, int offset, int midOld, int midNew) {
        int[][] dp = new int[midOld + 1][midNew + 1];
        for (int i = midOld - 1; i >= 0; i--) {
            for (int j = midNew - 1; j >= 0; j--) {
                if (a[offset + i].equals(b[offset + j])) {
                    dp[i][j] = dp[i + 1][j + 1] + 1;
                } else {
                    dp[i][j] = Math.max(dp[i + 1][j], dp[i][j + 1]);
                }
            }
        }

        List<Row> rows = new ArrayList<Row>();
        int i = 0;
        int j = 0;
        while (i < midOld && j < midNew) {
            if (a[offset + i].equals(b[offset + j])) {
                rows.add(new Row("same", offset + i + 1, offset + j + 1, a[offset + i], b[offset + j]));
                i++;
                j++;
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                rows.add(new Row("del", offset + i + 1, null, a[offset + i], null));
                i++;
            } else {
                rows.add(new Row("add", null, offset + j + 1, null, b[offset + j]));
                j++;
            }
        }
        while (i < midOld) {
            rows.add(new Row("del", offset + i + 1, null, a[offset + i], null));
            i++;
        }
        while (j < midNew) {
            rows.add(new Row("add", null, offset + j + 1, null, b[offset + j]));
            j++;
        }
        return rows;
    }

    /**
     * 把「删一块 + 紧接着增一块」并且数量相同的情况合并成「修改行」，
     * 这样左右两边能对齐，行内还能标出具体改了哪几个字符。
     */
    private List<Row> pairModified(List<Row> rows) {
        List<Row> result = new ArrayList<Row>();
        int index = 0;
        while (index < rows.size()) {
            Row row = rows.get(index);
            if (!"del".equals(row.type)) {
                result.add(row);
                index++;
                continue;
            }
            int delEnd = index;
            while (delEnd < rows.size() && "del".equals(rows.get(delEnd).type)) {
                delEnd++;
            }
            int addEnd = delEnd;
            while (addEnd < rows.size() && "add".equals(rows.get(addEnd).type)) {
                addEnd++;
            }
            int delCount = delEnd - index;
            int addCount = addEnd - delEnd;
            if (addCount > 0 && delCount == addCount) {
                for (int k = 0; k < delCount; k++) {
                    Row del = rows.get(index + k);
                    Row add = rows.get(delEnd + k);
                    Row mod = new Row("mod", del.oldNo, add.newNo, del.oldText, add.newText);
                    int[] oldHunk = changedRange(del.oldText, add.newText, true);
                    int[] newHunk = changedRange(del.oldText, add.newText, false);
                    mod.oldHunk = oldHunk;
                    mod.newHunk = newHunk;
                    result.add(mod);
                }
                index = addEnd;
            } else {
                result.addAll(rows.subList(index, addEnd));
                index = addEnd;
            }
        }
        return result;
    }

    /** 行内变动区间：先裁公共前缀，再裁公共后缀，返回 [start, end) */
    private int[] changedRange(String oldText, String newText, boolean forOld) {
        String self = forOld ? oldText : newText;
        String other = forOld ? newText : oldText;
        if (self == null) {
            return null;
        }
        if (other == null) {
            return new int[]{0, self.length()};
        }
        int maxPrefix = Math.min(self.length(), other.length());
        int prefix = 0;
        while (prefix < maxPrefix && self.charAt(prefix) == other.charAt(prefix)) {
            prefix++;
        }
        int suffix = 0;
        while (suffix < maxPrefix - prefix
                && self.charAt(self.length() - 1 - suffix) == other.charAt(other.length() - 1 - suffix)) {
            suffix++;
        }
        int start = prefix;
        int end = self.length() - suffix;
        return new int[]{start, Math.max(start, end)};
    }

    /** 供测试使用：直接按两份文本算出结果 */
    public Map<String, Object> diffText(String relative, String oldText, String newText) {
        String[] oldLines = splitLines(oldText.replace("\r\n", "\n").replace('\r', '\n'));
        String[] newLines = splitLines(newText.replace("\r\n", "\n").replace('\r', '\n'));
        DiffOutcome outcome = diffLines(oldLines, newLines);
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("path", relative);
        data.put("viewable", true);
        data.put("oldLineCount", oldLines.length);
        data.put("newLineCount", newLines.length);
        data.put("rows", outcome.rows);
        data.put("stats", outcome.stats);
        data.put("coarse", outcome.coarse);
        return Collections.unmodifiableMap(data);
    }
}
