package com.server.importing.read;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text files as grids: CSV, TSV and TXT (any separator of {@code , ; tab |}, or columns lined up
 * with spaces), and web-page tables (an "Excel" export that is really HTML). Read within the same
 * limits as a spreadsheet: {@value #MAX_ROWS} rows, {@value Grids#MAX_COLUMNS} columns,
 * {@value #MAX_CELL} characters a cell, {@value #MAX_CELLS} cells and {@value #MAX_TEXT} characters.
 */
final class TextTables {

    static final int MAX_ROWS = 50_000;
    static final int MAX_CELL = 2_000;
    static final int MAX_CELLS = 1_000_000;
    static final int MAX_TEXT = 10_000_000;
    /** Lines looked at to tell the separator. */
    private static final int SAMPLE_LINES = 50;
    /** Columns lined up with spaces: two spaces or more between them. */
    private static final Pattern SPACED = Pattern.compile("\\S {2,}\\S");
    private static final Pattern SPACES = Pattern.compile(" {2,}");

    private TextTables() {
    }

    /** The grid, and what to tell the owner about it. */
    record Read(List<List<String>> rows, List<String> notes, String encoding) {}

    // ------------------------------------------------------------------ text

    /**
     * The text of a file: UTF-8 or UTF-16 by its byte-order mark; UTF-16 without one by its zero
     * bytes; else UTF-8 when it reads as UTF-8, or mostly does (a few broken bytes in a UTF-8 file
     * shouldn't turn every Hindi word into junk); else Windows-1252, as Excel on Windows saves CSV.
     */
    static String decode(byte[] b) {
        return decoded(b)[0];
    }

    /** {text, encoding name}. */
    static String[] decoded(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return new String[]{lenientUtf8(b, 3), "UTF-8"};
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new String[]{new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE), "UTF-16LE"};
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new String[]{new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE), "UTF-16BE"};
        }
        int evenZeros = 0, oddZeros = 0, n = Math.min(b.length, 4096);
        for (int i = 0; i < n; i++) if (b[i] == 0) { if (i % 2 == 0) evenZeros++; else oddZeros++; }
        if (n >= 4 && oddZeros > n / 4 && evenZeros < n / 16) return new String[]{new String(b, StandardCharsets.UTF_16LE), "UTF-16LE"};
        if (n >= 4 && evenZeros > n / 4 && oddZeros < n / 16) return new String[]{new String(b, StandardCharsets.UTF_16BE), "UTF-16BE"};
        try {
            String s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
            return new String[]{s, "UTF-8"};
        } catch (CharacterCodingException e) {
            if (mostlyUtf8(b)) return new String[]{lenientUtf8(b, 0), "UTF-8"};
            return new String[]{new String(b, Charset.forName("windows-1252")), "windows-1252"};
        }
    }

    private static String lenientUtf8(byte[] b, int offset) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE).decode(ByteBuffer.wrap(b, offset, b.length - offset)).toString();
        } catch (CharacterCodingException e) {
            return new String(b, offset, b.length - offset, StandardCharsets.ISO_8859_1);
        }
    }

    /**
     * Whether the bytes above 127 mostly form UTF-8 sequences: at least four whole sequences for
     * each stray byte. A Windows-1252 file ("Café", "₹" as 0x80) has its bytes alone, never in sequences.
     */
    static boolean mostlyUtf8(byte[] b) {
        int good = 0, bad = 0;
        for (int i = 0; i < b.length; ) {
            int c = b[i] & 0xFF;
            if (c < 0x80) { i++; continue; }
            int len = c >= 0xF0 && c <= 0xF4 ? 4 : c >= 0xE0 ? 3 : c >= 0xC2 && c <= 0xDF ? 2 : 0;
            boolean ok = len > 0 && i + len <= b.length;
            for (int k = 1; ok && k < len; k++) ok = (b[i + k] & 0xC0) == 0x80;
            if (ok) { good++; i += len; } else { bad++; i++; }
        }
        return good > 0 && good >= 4 * bad;
    }

    // ------------------------------------------------------------------ CSV, TSV, TXT

    /**
     * A CSV, TSV or TXT file's rows: split by the separator most lines agree on, or, when no
     * separator splits them, by columns lined up with two spaces or more (a printed report saved as text).
     */
    static Read delimited(byte[] bytes) {
        String[] decoded = decoded(bytes);
        String text = decoded[0];
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        List<String> notes = new ArrayList<>();
        char sep = separator(text);
        if (sep == 0 && spacedColumns(text)) return new Read(spaced(text, notes), notes, decoded[1]);
        return new Read(parse(text, sep == 0 ? ',' : sep, notes), notes, decoded[1]);
    }

    /**
     * The separator: of {@code , ; tab |}, the one that splits the most of the first lines into the
     * same number of cells (outside quotes), then the one giving more cells. 0 when none splits
     * at least two lines alike.
     */
    static char separator(String text) {
        char[] candidates = {'\t', ',', ';', '|'};
        List<int[]> counts = new ArrayList<>();
        for (int k = 0; k < candidates.length; k++) counts.add(new int[SAMPLE_LINES]);
        int lines = 0;
        boolean quoted = false;
        boolean any = false;
        int[] now = new int[candidates.length];
        for (int i = 0; i < text.length() && lines < SAMPLE_LINES; i++) {
            char ch = text.charAt(i);
            if (ch == '"') quoted = !quoted;
            else if (!quoted && (ch == '\n' || ch == '\r')) {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                if (any) {
                    for (int k = 0; k < candidates.length; k++) counts.get(k)[lines] = now[k];
                    lines++;
                }
                now = new int[candidates.length];
                any = false;
            } else if (!quoted) {
                if (!Character.isWhitespace(ch)) any = true;
                for (int k = 0; k < candidates.length; k++) if (ch == candidates[k]) { now[k]++; any = true; }
            }
        }
        if (any && lines < SAMPLE_LINES) {
            for (int k = 0; k < candidates.length; k++) counts.get(k)[lines] = now[k];
            lines++;
        }
        char best = 0;
        int bestAgree = 1, bestCells = 0;
        for (int k = 0; k < candidates.length; k++) {
            Map<Integer, Integer> freq = new HashMap<>();
            for (int l = 0; l < lines; l++) if (counts.get(k)[l] > 0) freq.merge(counts.get(k)[l], 1, Integer::sum);
            for (Map.Entry<Integer, Integer> e : freq.entrySet()) {
                int agree = e.getValue(), cells = e.getKey();
                if (agree > bestAgree || agree == bestAgree && cells > bestCells && agree > 1
                        || lines == 1 && agree == 1 && cells > bestCells) {
                    best = candidates[k];
                    bestAgree = agree;
                    bestCells = cells;
                }
            }
        }
        return best;
    }

    /** Whether at least half the non-blank lines (of the first ones) have columns lined up by two spaces or more. */
    static boolean spacedColumns(String text) {
        int lines = 0, spaced = 0;
        for (String line : text.split("\\r?\\n|\\r", SAMPLE_LINES + 1)) {
            if (line.isBlank()) continue;
            lines++;
            if (SPACED.matcher(line.strip()).find()) spaced++;
            if (lines >= SAMPLE_LINES) break;
        }
        return lines >= 2 && spaced * 2 >= lines;
    }

    /** Lines whose columns are lined up with two spaces or more. */
    private static List<List<String>> spaced(String text, List<String> notes) {
        List<List<String>> rows = new ArrayList<>();
        long cells = 0, chars = 0;
        for (String line : text.split("\\r?\\n|\\r")) {
            List<String> row = new ArrayList<>();
            String strip = line.strip();
            if (!strip.isEmpty()) {
                for (String cell : SPACES.split(strip)) {
                    if (row.size() >= Grids.MAX_COLUMNS) break;
                    row.add(cell.length() > MAX_CELL ? cell.substring(0, MAX_CELL) : cell);
                }
            }
            cells += row.size();
            for (String c : row) chars += c.length();
            if (cells > MAX_CELLS || chars > MAX_TEXT) {
                notes.add(tooMuch(rows.size()));
                break;
            }
            rows.add(row);
            if (rows.size() >= MAX_ROWS) {
                notes.add("Only the first " + MAX_ROWS + " rows are read.");
                break;
            }
        }
        return rows;
    }

    /**
     * RFC 4180 rows: a cell in quotes may hold the separator, quotes doubled, and line breaks; a
     * quote inside an unquoted cell is just a character.
     */
    static List<List<String>> parse(String text, char sep, List<String> notes) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        boolean started = false; // the cell has had a character (spaces before a quote don't count)
        long cells = 0, chars = 0;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < n && text.charAt(i + 1) == '"') {
                        if (cell.length() < MAX_CELL) cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else if (cell.length() < MAX_CELL) {
                    cell.append(ch);
                }
            } else if (ch == '"' && !started) {
                quoted = true;
                started = true;
                cell.setLength(0);
            } else if (ch == sep) {
                if (row.size() < Grids.MAX_COLUMNS) row.add(cell.toString());
                cell.setLength(0);
                started = false;
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') i++;
                if (row.size() < Grids.MAX_COLUMNS) row.add(cell.toString());
                cell.setLength(0);
                started = false;
                if (row.size() == 1 && row.get(0).isEmpty()) row.clear();
                cells += row.size();
                for (String c : row) chars += c.length();
                if (cells > MAX_CELLS || chars > MAX_TEXT) {
                    notes.add(tooMuch(rows.size()));
                    return rows;
                }
                rows.add(row);
                row = new ArrayList<>();
                if (rows.size() >= MAX_ROWS) {
                    if (i + 1 < n) notes.add("Only the first " + MAX_ROWS + " rows are read.");
                    return rows;
                }
            } else {
                if (ch != ' ' && ch != '\t') started = true;
                if (cell.length() < MAX_CELL) cell.append(ch);
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            if (row.size() < Grids.MAX_COLUMNS) row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    private static String tooMuch(int rowsRead) {
        return "Only the first " + rowsRead + " rows are read: the file holds more than one import can take ("
                + MAX_CELLS + " cells, or " + MAX_TEXT / 1_000_000 + " million characters).";
    }

    // ------------------------------------------------------------------ web-page tables

    private static final Pattern TAG = Pattern.compile("<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*)>");
    private static final Pattern SPAN = Pattern.compile("(?i)\\b(colspan|rowspan)\\s*=\\s*[\"']?(\\d{1,4})");
    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});");
    private static final Map<String, String> ENTITIES = Map.of("amp", "&", "lt", "<", "gt", ">", "quot", "\"",
            "apos", "'", "nbsp", " ", "rupee", "₹");

    /** One web-page table: its rows, and its cells spanning more than one (to fill in, as merged cells). */
    record Html(List<List<String>> rows, List<int[]> merged) {}

    /**
     * The tables of a web page (an "Excel" export that is really HTML): each {@code <table>}'s
     * {@code <tr>} rows of {@code <td>}/{@code <th>} cells, tags inside a cell left out, entities
     * read, {@code colspan}/{@code rowspan} kept as merged ranges. A table inside a cell is read as
     * its own table. Scripts and styles are left out. Within the limits above, counted over all tables.
     */
    static List<Html> html(String page, List<String> notes) {
        String text = withoutComments(withoutScripts(page));
        List<Html> tables = new ArrayList<>();
        List<Builder> open = new ArrayList<>();
        int[] spanLeft = {Grids.FILL_BUDGET};
        Matcher m = TAG.matcher(text);
        int at = 0;
        long cells = 0;
        while (m.find()) {
            Builder b = open.isEmpty() ? null : open.get(open.size() - 1);
            if (b != null && b.cell != null) b.cell.append(text, at, m.start());
            at = m.end();
            String tag = m.group(2).toLowerCase(Locale.ROOT);
            boolean end = !m.group(1).isEmpty();
            switch (tag) {
                case "table" -> {
                    if (!end) open.add(new Builder(spanLeft));
                    else if (b != null) {
                        b.endRow();
                        open.remove(open.size() - 1);
                        if (!b.rows.isEmpty()) tables.add(new Html(b.rows, b.merged));
                    }
                }
                case "tr" -> {
                    if (b != null) {
                        b.endRow();
                        if (!end) b.row = new ArrayList<>();
                    }
                }
                case "td", "th" -> {
                    if (b == null) break;
                    b.endCell();
                    if (!end) {
                        if (b.row == null) b.row = new ArrayList<>();
                        b.cell = new StringBuilder();
                        Matcher span = SPAN.matcher(m.group(3));
                        b.colspan = 1;
                        b.rowspan = 1;
                        while (span.find()) {
                            int v = Math.max(1, Math.min(Integer.parseInt(span.group(2)), 1000));
                            if (span.group(1).equalsIgnoreCase("colspan")) b.colspan = v; else b.rowspan = v;
                        }
                        if (++cells > MAX_CELLS) {
                            notes.add(tooMuch(b.rows.size()));
                            return tables;
                        }
                    }
                }
                case "br", "p", "div", "li" -> {
                    if (b != null && b.cell != null) b.cell.append(' ');
                }
                default -> { /* formatting: only the text counts */ }
            }
        }
        for (int i = open.size() - 1; i >= 0; i--) {
            Builder b = open.get(i);
            b.endRow();
            if (!b.rows.isEmpty()) tables.add(new Html(b.rows, b.merged));
        }
        if (spanLeft[0] < 0) notes.add("Some merged cells are too large to read; only their first row has the value.");
        return tables;
    }

    /**
     * Scripts and styles left out, in one pass: each {@code <script>}/{@code <style>} up to its
     * closing tag becomes a space; one never closed stays as written.
     */
    static String withoutScripts(String page) {
        StringBuilder out = new StringBuilder(page.length());
        int n = page.length(), at = 0;
        // Where no closing tag of that name is left (searched once; past it none can be found).
        int noScriptClose = n + 1, noStyleClose = n + 1;
        int i = page.indexOf('<');
        while (i >= 0) {
            String name = page.regionMatches(true, i + 1, "script", 0, 6) ? "script"
                    : page.regionMatches(true, i + 1, "style", 0, 5) ? "style" : null;
            int after = name == null ? -1 : i + 1 + name.length();
            boolean word = name != null && (after >= n || !Character.isLetterOrDigit(page.charAt(after)) && page.charAt(after) != '_');
            int close = -1;
            if (word && after < (name.equals("script") ? noScriptClose : noStyleClose)) {
                close = closing(page, name, after);
                if (close < 0) {
                    if (name.equals("script")) noScriptClose = after; else noStyleClose = after;
                }
            }
            if (close < 0) {
                i = page.indexOf('<', i + 1);
                continue;
            }
            out.append(page, at, i).append(' ');
            at = close;
            i = page.indexOf('<', at);
        }
        return out.append(page, at, n).toString();
    }

    /** Just past the first {@code </name >} from {@code from}, or -1 when there's none. */
    private static int closing(String page, String name, int from) {
        int n = page.length();
        for (int j = page.indexOf("</", from); j >= 0; j = page.indexOf("</", j + 2)) {
            if (!page.regionMatches(true, j + 2, name, 0, name.length())) continue;
            int k = j + 2 + name.length();
            while (k < n && Character.isWhitespace(page.charAt(k))) k++;
            if (k < n && page.charAt(k) == '>') return k + 1;
        }
        return -1;
    }

    /** {@code <!-- -->} comments left out, in one pass; one never closed stays as written. */
    static String withoutComments(String page) {
        StringBuilder out = new StringBuilder(page.length());
        int at = 0;
        for (int i = page.indexOf("<!--"); i >= 0; i = page.indexOf("<!--", at)) {
            int end = page.indexOf("-->", i + 4);
            if (end < 0) break;
            out.append(page, at, i).append(' ');
            at = end + 3;
        }
        return out.append(page, at, page.length()).toString();
    }

    /** A table being read. */
    private static final class Builder {
        final List<List<String>> rows = new ArrayList<>();
        final List<int[]> merged = new ArrayList<>();
        /** Per column, the first row past a rowspan above that takes it (0: none); one int a column, however tall the span. */
        final int[] takenTo = new int[Grids.MAX_COLUMNS];
        /** Cells below a rowspan its value may still go into, shared by one page's tables; below 0 once some were left out. */
        final int[] spanLeft;
        List<String> row;
        StringBuilder cell;
        int colspan = 1, rowspan = 1;

        Builder(int[] spanLeft) {
            this.spanLeft = spanLeft;
        }

        void endCell() {
            if (cell == null || row == null) return;
            int r = rows.size();
            int c = row.size();
            while (c < Grids.MAX_COLUMNS && takenTo[c] > r) {
                row.add("");
                c++;
            }
            String text = entities(cell.toString()).replaceAll("\\s+", " ").strip();
            if (text.length() > MAX_CELL) text = text.substring(0, MAX_CELL);
            if (c < Grids.MAX_COLUMNS) row.add(text);
            for (int k = 1; k < colspan && row.size() < Grids.MAX_COLUMNS; k++) row.add("");
            if (colspan > 1 || rowspan > 1) {
                int lastRow = Math.min(r + rowspan - 1, MAX_ROWS - 1), lastCol = Math.min(c + colspan - 1, Grids.MAX_COLUMNS - 1);
                // The rows below keep its columns taken whatever the budget, so their cells never shift left.
                for (int cc = c; cc <= lastCol; cc++) takenTo[cc] = Math.max(takenTo[cc], lastRow + 1);
                // Counted before anything is filled: past the page's budget, its value is in its own row only.
                long cover = (long) (lastRow - r) * Math.max(0, lastCol - c + 1);
                if (cover > spanLeft[0]) {
                    lastRow = r;
                    spanLeft[0] = -1;
                } else {
                    spanLeft[0] -= (int) cover;
                }
                merged.add(new int[]{r, lastRow, c, lastCol});
            }
            cell = null;
        }

        void endRow() {
            endCell();
            if (row != null && rows.size() < MAX_ROWS) rows.add(row);
            row = null;
        }
    }

    /** {@code &amp;}, {@code &#8377;} and the like read as their characters; unknown ones kept as written. */
    static String entities(String s) {
        if (s.indexOf('&') < 0) return s;
        Matcher m = ENTITY.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String e = m.group(1);
            String r;
            if (e.startsWith("#x") || e.startsWith("#X")) r = codePoint(Integer.parseInt(e.substring(2), 16));
            else if (e.startsWith("#")) r = codePoint(Integer.parseInt(e.substring(1)));
            else r = ENTITIES.get(e.toLowerCase(Locale.ROOT));
            m.appendReplacement(out, Matcher.quoteReplacement(r == null ? m.group() : r));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String codePoint(int cp) {
        return Character.isValidCodePoint(cp) && cp >= 0x20 ? new String(Character.toChars(cp)) : " ";
    }
}
