package com.server.importing.read;

import com.server.importing.RawTable;

import java.util.ArrayList;
import java.util.List;

/**
 * A grid of cells, as read from a spreadsheet, CSV or web-page table, made into a {@link RawTable}:
 * <ul>
 *   <li>each cell trimmed (no-break and zero-width spaces too), line breaks inside it read as one
 *       space, and a leading {@code '} that only kept Excel from reading it as a number or formula
 *       ({@code '=SUM(…)}, {@code '00123}) left out: imported text is stored as text;</li>
 *   <li>columns with nothing of their own in any row left out (a spacer column under a merged title
 *       too; merged ranges move with the columns), each row's trailing empty cells and the
 *       trailing empty rows dropped. Rows keep their place (a blank row in the middle stays), so a
 *       row's index is still its row in the file;</li>
 *   <li>then a merged range's value copied into every cell it covers (within FILL_BUDGET per file).</li>
 * </ul>
 */
final class Grids {

    /** Cells filled in from merged ranges, at most, across one file. */
    static final int FILL_BUDGET = 200_000;
    /** The most columns kept of a row, as SpreadsheetRows keeps. */
    static final int MAX_COLUMNS = 60;

    private Grids() {
    }

    /** What filling merged ranges may still copy, shared by one file's tables. */
    static final class Budget {
        int left = FILL_BUDGET;
        boolean ranOut;
    }

    /**
     * The table, or null when nothing is left in it.
     *
     * @param merged {firstRow, lastRow, firstCol, lastCol} per range, 0-based and inclusive; may be empty
     */
    static RawTable table(String name, List<List<String>> rows, List<int[]> merged, Budget budget) {
        List<List<String>> grid = new ArrayList<>(rows.size());
        int width = 0;
        for (List<String> row : rows) {
            List<String> cells = new ArrayList<>(Math.min(row.size(), MAX_COLUMNS));
            for (int c = 0; c < Math.min(row.size(), MAX_COLUMNS); c++) cells.add(clean(row.get(c)));
            while (!cells.isEmpty() && cells.get(cells.size() - 1).isEmpty()) cells.remove(cells.size() - 1);
            width = Math.max(width, cells.size());
            grid.add(cells);
        }
        while (!grid.isEmpty() && grid.get(grid.size() - 1).isEmpty()) grid.remove(grid.size() - 1);
        if (grid.isEmpty()) return null;

        // Columns with nothing of their own in any row (a spacer under a merged title too) are left
        // out before merged ranges are filled in; the others keep their order.
        boolean[] used = new boolean[width];
        for (List<String> row : grid) {
            for (int c = 0; c < row.size(); c++) used[c] |= !row.get(c).isEmpty();
        }
        int[] to = new int[width];
        int kept = 0;
        for (int c = 0; c < width; c++) to[c] = used[c] ? kept++ : -1;
        if (kept < width) {
            for (int r = 0; r < grid.size(); r++) {
                List<String> row = grid.get(r);
                List<String> out = new ArrayList<>(row.size());
                for (int c = 0; c < row.size(); c++) if (to[c] >= 0) out.add(row.get(c));
                grid.set(r, out);
            }
        }
        List<RawTable.CellRange> ranges = new ArrayList<>();
        for (int[] m : merged) {
            int r1 = Math.max(0, m[0]), r2 = Math.min(m[1], grid.size() - 1);
            int c1 = -1, c2 = -1;
            for (int c = Math.max(0, m[2]); c <= m[3] && c < width; c++) {
                if (to[c] < 0) continue;
                if (c1 < 0) c1 = to[c];
                c2 = to[c];
            }
            if (c1 < 0 || r1 > r2 || r1 == r2 && c1 == c2) continue;
            ranges.add(new RawTable.CellRange(r1, r2, c1, c2));
            fill(grid, r1, r2, c1, c2, budget);
        }
        return new RawTable(name, 0, grid, null, ranges, List.of());
    }

    /** Copies the range's top-left value into its empty cells. */
    private static void fill(List<List<String>> grid, int r1, int r2, int c1, int c2, Budget budget) {
        List<String> top = grid.get(r1);
        String value = c1 < top.size() ? top.get(c1) : "";
        if (value.isEmpty()) return;
        for (int r = r1; r <= r2; r++) {
            List<String> row = grid.get(r);
            for (int c = c1; c <= c2; c++) {
                if (r == r1 && c == c1) continue;
                if (budget.left <= 0) {
                    budget.ranOut = true;
                    return;
                }
                while (row.size() <= c) row.add("");
                if (row.get(c).isEmpty()) {
                    row.set(c, value);
                    budget.left--;
                }
            }
        }
    }

    /**
     * A cell as kept: trimmed of spaces of every kind, a line break inside read as a space, and a
     * leading {@code '} before {@code = + - @} or a digit left out (Excel's "keep as text" mark,
     * and how exports, Munim's own too, keep a formula from running).
     */
    static String clean(String cell) {
        if (cell == null || cell.isEmpty()) return "";
        String s = cell;
        if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) s = s.replaceAll("\\s*[\\r\\n]+\\s*", " ");
        s = strip(s);
        if (s.length() > 1 && s.charAt(0) == '\'') {
            char next = s.charAt(1);
            if (next == '=' || next == '+' || next == '-' || next == '@' || next >= '0' && next <= '9') s = strip(s.substring(1));
        }
        return s;
    }

    /** Trimmed of whitespace, no-break spaces and zero-width characters at both ends. */
    static String strip(String s) {
        int start = 0, end = s.length();
        while (start < end && blank(s.charAt(start))) start++;
        while (end > start && blank(s.charAt(end - 1))) end--;
        return start == 0 && end == s.length() ? s : s.substring(start, end);
    }

    private static boolean blank(char c) {
        return Character.isWhitespace(c) || c == ' ' || c == ' ' || c == ' ' || c == '​'
                || c == '‌' || c == '‍' || c == '﻿';
    }
}
