package net.transino.diffpatch.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class TextDiffServiceTest {

    private final TextDiffService service = new TextDiffService(null, null);

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rowsOf(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("rows");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> statsOf(Map<String, Object> data) {
        return (Map<String, Object>) data.get("stats");
    }

    @Test
    void shouldPairModifiedLineAndMarkChangedRange() {
        Map<String, Object> data = service.diffText("a.txt", "a\nb\nc\n", "a\nbbb\nc\n");
        List<Map<String, Object>> rows = rowsOf(data);

        assertEquals(3, rows.size());
        assertEquals("same", rows.get(0).get("type"));
        assertEquals("mod", rows.get(1).get("type"));
        assertEquals(2, rows.get(1).get("oldNo"));
        assertEquals(2, rows.get(1).get("newNo"));
        int[] oldHunk = (int[]) rows.get(1).get("oldHunk");
        int[] newHunk = (int[]) rows.get(1).get("newHunk");
        assertEquals(1, oldHunk[0]);
        assertEquals(1, oldHunk[1]);
        assertEquals(1, newHunk[0]);
        assertEquals(3, newHunk[1]);
        assertEquals("same", rows.get(2).get("type"));

        Map<String, Object> stats = statsOf(data);
        assertEquals(0, stats.get("added"));
        assertEquals(0, stats.get("removed"));
        assertEquals(1, stats.get("modified"));
    }

    @Test
    void shouldMarkCompletelyDifferentLine() {
        Map<String, Object> data = service.diffText("a.txt", "foo\n", "bar\n");
        List<Map<String, Object>> rows = rowsOf(data);
        assertEquals(1, rows.size());
        assertEquals("mod", rows.get(0).get("type"));
        int[] oldHunk = (int[]) rows.get(0).get("oldHunk");
        int[] newHunk = (int[]) rows.get(0).get("newHunk");
        assertEquals(0, oldHunk[0]);
        assertEquals(3, oldHunk[1]);
        assertEquals(0, newHunk[0]);
        assertEquals(3, newHunk[1]);
    }

    @Test
    void shouldHandleAddedLineWithPlaceholder() {
        Map<String, Object> data = service.diffText("a.txt", "a\nc\n", "a\nb\nc\n");
        List<Map<String, Object>> rows = rowsOf(data);
        assertEquals(3, rows.size());
        assertEquals("same", rows.get(0).get("type"));
        assertEquals("add", rows.get(1).get("type"));
        assertNull(rows.get(1).get("oldText"));
        assertEquals(2, rows.get(1).get("newNo"));
        assertEquals("same", rows.get(2).get("type"));
        assertEquals(1, statsOf(data).get("added"));
    }

    @Test
    void shouldKeepDelAndAddWhenCountsDiffer() {
        Map<String, Object> data = service.diffText("a.txt", "a\nb\nc\n", "a\nd\n");
        List<Map<String, Object>> rows = rowsOf(data);
        int deleted = 0;
        int added = 0;
        for (Map<String, Object> row : rows) {
            if ("del".equals(row.get("type"))) {
                deleted++;
            }
            if ("add".equals(row.get("type"))) {
                added++;
            }
        }
        assertEquals(2, deleted);
        assertEquals(1, added);
        assertEquals(2, statsOf(data).get("removed"));
        assertEquals(1, statsOf(data).get("added"));
        assertEquals(0, statsOf(data).get("modified"));
    }

    @Test
    void shouldIgnoreTrailingNewlineInLineCount() {
        Map<String, Object> withNewline = service.diffText("a.txt", "x\n", "x\n");
        Map<String, Object> withoutNewline = service.diffText("a.txt", "x", "x");
        assertEquals(1, withNewline.get("oldLineCount"));
        assertEquals(1, withoutNewline.get("oldLineCount"));
        assertNotNull(rowsOf(withNewline));
    }
}
