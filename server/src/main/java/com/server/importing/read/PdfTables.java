package com.server.importing.read;

import com.server.importing.RawTable;
import com.server.service.PdfImportText;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A text PDF's pages as tables (plan §3, "How the PDF fix fits in"): each page's lines, split into
 * cells where {@link PdfImportText#columnLines} puts a tab, with each cell's x-position.
 * <ul>
 *   <li>The lines above the table (firm name, "Tax Invoice", the buyer, the invoice number) are its
 *       {@link RawTable#titles()}: the table starts at the first line as wide as the page's rows
 *       (one cell fewer at most) with two more such lines among the next five.</li>
 *   <li>A name that wraps onto the next line is joined back: a line of one cell, not a number,
 *       under an item row, starting at the name column and ending before the next column, closer
 *       to that row than rows are to each other.</li>
 *   <li>Rows under the heading row are lined up with its columns ({@link #align}): each cell goes
 *       under the heading it sits under, so a blank cell (a party with no mobile) stays a blank
 *       cell instead of moving the next ones left. A cell whose words sit under more than one
 *       heading is split first: a serial at its start ("1 Ganesh Traders"), and a mobile or an
 *       amount at its end ("… Traders 9876500000"), each put under its own heading. A row that
 *       can't be lined up without doubt is left as read.</li>
 * </ul>
 * Whether the text is usable at all (a scan, junk text) is decided before ({@link PdfKind}).
 */
final class PdfTables {

    /** A cell that is a number, an amount or a quantity: "3,150.00", "60 PC", "50 %", "₹ 1,250.00 Dr", "(450.00)". */
    private static final Pattern NUMBER = Pattern.compile(
            "(?i)^(?:₹|rs\\.?|inr)?\\s*[-(]?\\d[\\d,]*(?:\\.\\d+)?\\)?\\s*(?:%|[a-z]{1,6}\\.?)?\\s*(?:dr|cr)?\\.?$");
    /** A serial at a row's start: "1", "12.", "3)". */
    private static final Pattern SERIAL = Pattern.compile("^\\d{1,4}[.)]?$");
    /** A mobile: 10 digits from 6 to 9, maybe after +91 or 0. */
    private static final Pattern MOBILE = Pattern.compile("^(?:\\+?91[-]?|0)?[6-9]\\d{9}$");
    /** An amount: grouped or with paise ("1,500", "4500.00", "₹1,250.50"), never a bare whole number. */
    private static final Pattern AMOUNT = Pattern.compile("^(?:₹|rs\\.?)?-?(?:\\d{1,3}(?:,\\d{2,3})+(?:\\.\\d{1,2})?|\\d+\\.\\d{1,2})$",
            Pattern.CASE_INSENSITIVE);
    /** Words that go with an amount: "Dr", "Cr", "Rs.", "₹". */
    private static final Pattern AMOUNT_WORD = Pattern.compile("(?i)^(?:dr|cr|dr\\.|cr\\.|rs\\.?|₹|inr)$");
    /** Rows of the table looked at to find where it starts, and its heading row in. */
    private static final int LOOK_AHEAD = 5;
    private static final int HEADING_ROWS = 8;
    /** How far (in points) a cell may be moved to the next heading when two would share one. */
    private static final float MAX_SHIFT = 40;

    private PdfTables() {
    }

    /** One table per page with text; pages with none are left out. */
    static List<RawTable> tables(PdfImportText.Text text) {
        List<RawTable> tables = new ArrayList<>();
        for (PdfImportText.Page page : text.pages()) {
            List<PdfImportText.Line> lines = page.lines();
            if (lines.isEmpty()) continue;
            int wide = wide(lines);
            int start = tableStart(lines, wide);
            List<String> titles = new ArrayList<>();
            for (int i = 0; i < start; i++) titles.add(join(lines.get(i), "  "));
            List<Row> rows = new ArrayList<>();
            for (int i = start; i < lines.size(); i++) rows.add(new Row(lines.get(i)));
            rows = joinWrapped(rows, wide);
            align(rows);
            List<List<String>> cells = new ArrayList<>(rows.size());
            List<List<Float>> xs = new ArrayList<>(rows.size());
            for (Row r : rows) {
                List<String> texts = new ArrayList<>();
                List<Float> x = new ArrayList<>();
                for (Piece p : r.pieces) {
                    texts.add(p.text);
                    x.add(p.x);
                }
                while (!texts.isEmpty() && texts.get(texts.size() - 1).isEmpty()) {
                    texts.remove(texts.size() - 1);
                    x.remove(x.size() - 1);
                }
                cells.add(texts);
                xs.add(x);
            }
            tables.add(new RawTable("Page " + page.number(), page.number(), cells, xs, List.of(), titles));
        }
        return tables;
    }

    /** The widest a line of {@link #text} is laid out, in characters: a page's width is fitted into this. */
    static final int MAX_COLUMNS = 200;
    /** The fewest spaces between two cells of a line in {@link #text} (words of a cell are one apart). */
    static final int CELL_GAP = 3;

    /**
     * The document's text in reading order, a page per block, each line laid out as on the page
     * (22 Nov 2026): every cell starts at the character column of its x-position, so cells line up
     * under their headings and an empty cell stays a visible gap (read as cells a tab apart, a bill
     * row with no Batch looked shifted, and the documents AI put its Mfg date into Batch). A
     * column is the page's average character width, wider when the page would run past
     * {@link #MAX_COLUMNS}; the page's left margin is left out, cells are {@link #CELL_GAP} spaces
     * apart at least, and a line is still one line of the page.
     */
    static String text(PdfImportText.Text text, int max) {
        StringBuilder out = new StringBuilder();
        for (PdfImportText.Page page : text.pages()) {
            Grid grid = Grid.of(page.lines());
            for (PdfImportText.Line line : page.lines()) {
                if (out.length() >= max) return out.toString();
                out.append(grid == null ? join(line, " ".repeat(CELL_GAP)) : grid.lay(line)).append('\n');
            }
            out.append('\n');
        }
        return out.length() > max ? out.substring(0, max) : out.toString().stripTrailing();
    }

    /** A page's character columns: where its text starts and how wide a column is, in points. */
    private record Grid(float left, float width) {

        /** The page's grid; null when its cells give no width to go by. */
        static Grid of(List<PdfImportText.Line> lines) {
            float left = Float.MAX_VALUE, right = -Float.MAX_VALUE, points = 0;
            long chars = 0;
            for (PdfImportText.Line l : lines) {
                for (PdfImportText.Cell c : l.cells()) {
                    if (!Float.isFinite(c.x()) || !Float.isFinite(c.right())) continue;
                    left = Math.min(left, c.x());
                    right = Math.max(right, c.right());
                    float w = c.right() - c.x();
                    if (w > 0 && !c.text().isEmpty()) {
                        points += w;
                        chars += c.text().length();
                    }
                }
            }
            if (chars == 0 || !(points > 0) || !(right > left)) return null;
            float width = Math.max(points / chars, (right - left) / MAX_COLUMNS);
            return Float.isFinite(width) && width > 0 ? new Grid(left, width) : null;
        }

        /** The line with each cell at its column, {@link #CELL_GAP} spaces after the cell before at least. */
        String lay(PdfImportText.Line line) {
            StringBuilder s = new StringBuilder();
            for (PdfImportText.Cell c : line.cells()) {
                int at = Float.isFinite(c.x()) ? Math.round((c.x() - left) / width) : 0;
                at = Math.min(Math.max(at, 0), MAX_COLUMNS);
                if (!s.isEmpty()) at = Math.max(at, s.length() + CELL_GAP);
                s.append(" ".repeat(Math.max(0, at - s.length()))).append(c.text());
            }
            return s.toString();
        }
    }

    static String join(PdfImportText.Line line, String gap) {
        StringBuilder s = new StringBuilder();
        for (PdfImportText.Cell c : line.cells()) {
            if (!s.isEmpty()) s.append(gap);
            s.append(c.text());
        }
        return s.toString();
    }

    /**
     * How many cells a row of the page's table has at least: the commonest count of a line with
     * two or more, less one, and at least 2. 0 when no line has two cells.
     */
    static int wide(List<PdfImportText.Line> lines) {
        int[] freq = new int[64];
        for (PdfImportText.Line l : lines) if (l.cells().size() >= 2) freq[Math.min(l.cells().size(), 63)]++;
        int common = 0;
        for (int k = 2; k < freq.length; k++) if (freq[k] > 0 && freq[k] >= freq[common]) common = k;
        return common == 0 ? 0 : Math.max(2, common - 1);
    }

    /**
     * Where the table starts: the first line with at least {@code wide} cells ({@link #wide})
     * followed, within LOOK_AHEAD lines, by two more as wide. 0 when there is none: the whole page
     * is the table.
     */
    static int tableStart(List<PdfImportText.Line> lines, int wide) {
        if (wide == 0) return 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).cells().size() < wide) continue;
            int more = 0;
            for (int j = i + 1; j < Math.min(lines.size(), i + 1 + LOOK_AHEAD); j++) {
                if (lines.get(j).cells().size() >= wide) more++;
            }
            if (more >= 2) return i;
        }
        return 0;
    }

    // ------------------------------------------------------------------ rows

    /** A cell being made: its text, edges and words. */
    private static final class Piece {
        String text;
        float x;
        float right;
        final List<PdfImportText.Word> words;

        Piece(String text, float x, float right, List<PdfImportText.Word> words) {
            this.text = text;
            this.x = x;
            this.right = right;
            this.words = new ArrayList<>(words);
        }

        /** The words from {@code from} to {@code to} (exclusive) as a piece of their own. */
        Piece part(int from, int to) {
            List<PdfImportText.Word> w = words.subList(from, to);
            StringBuilder t = new StringBuilder();
            for (PdfImportText.Word word : w) t.append(t.isEmpty() ? "" : " ").append(word.text());
            return new Piece(t.toString(), w.get(0).x(), w.get(w.size() - 1).right(), w);
        }
    }

    /** A line being made a table row. */
    private static final class Row {
        List<Piece> pieces = new ArrayList<>();
        final float y;

        Row(PdfImportText.Line line) {
            for (PdfImportText.Cell c : line.cells()) {
                List<PdfImportText.Word> words = c.words() == null || c.words().isEmpty()
                        ? List.of(new PdfImportText.Word(c.text(), c.x(), c.right())) : c.words();
                pieces.add(new Piece(c.text(), c.x(), c.right(), words));
            }
            y = line.y();
        }

        int size() {
            return pieces.size();
        }

        String text(int i) {
            return pieces.get(i).text;
        }

        /** A row of an item or a party: at least {@code wide} cells (and 2), one of them a number. */
        boolean item(int wide) {
            if (pieces.size() < Math.max(2, wide)) return false;
            for (Piece p : pieces) if (number(p.text)) return true;
            return false;
        }

        /** The cell with the most letters: the name, on a row of an item or a party. */
        int nameCell() {
            int best = -1, most = 0;
            for (int i = 0; i < pieces.size(); i++) {
                int letters = letters(pieces.get(i).text);
                if (letters > most) {
                    most = letters;
                    best = i;
                }
            }
            return best;
        }
    }

    /**
     * Rows with each wrapped name joined back onto its row (see the class comment). The name
     * column, the next column and the rows' spacing are taken from item rows only: rows with a
     * number and at least {@code wide} cells (never a total or a tax line).
     */
    private static List<Row> joinWrapped(List<Row> rows, int wide) {
        if (wide == 0) return rows;
        List<Float> nameX = new ArrayList<>();
        List<Float> nextX = new ArrayList<>();
        List<Float> pitch = new ArrayList<>();
        Row previous = null;
        for (Row r : rows) {
            if (r.item(wide)) {
                int n = r.nameCell();
                if (n >= 0) {
                    nameX.add(r.pieces.get(n).x);
                    if (n + 1 < r.size()) nextX.add(r.pieces.get(n + 1).x);
                }
                if (previous != null && previous.item(wide)) pitch.add(r.y - previous.y);
            }
            previous = r;
        }
        if (nameX.size() < 2 || pitch.isEmpty()) return rows;
        float column = median(nameX);
        float end = nextX.isEmpty() ? Float.MAX_VALUE : median(nextX);
        float step = median(pitch);
        if (!(step > 0)) return rows;

        List<Row> out = new ArrayList<>(rows.size());
        Row last = null;
        for (Row r : rows) {
            if (last != null && last.item(wide) && r.size() == 1 && !number(r.text(0)) && letters(r.text(0)) >= 2) {
                Piece wrap = r.pieces.get(0);
                float gap = r.y - last.y;
                int n = last.nameCell();
                if (n >= 0 && wrap.x >= column - 6 && wrap.x <= column + 40 && wrap.right <= end + 2 && gap > 0 && gap < 0.85f * step) {
                    Piece name = last.pieces.get(n);
                    name.text = name.text + " " + wrap.text;
                    name.right = Math.max(name.right, wrap.right);
                    name.words.addAll(wrap.words);
                    continue;
                }
            }
            out.add(r);
            last = r;
        }
        return out;
    }

    // ------------------------------------------------------------------ lining up with the headings

    /**
     * Lines the rows under the heading row up with its columns (see the class comment). The
     * heading row is the widest of the first rows whose cells are mostly words, with three cells
     * or more; without one, nothing is moved.
     */
    private static void align(List<Row> rows) {
        int heading = -1;
        for (int i = 0; i < Math.min(rows.size(), HEADING_ROWS); i++) {
            Row r = rows.get(i);
            if (r.size() < 3) continue;
            int words = 0;
            for (Piece p : r.pieces) if (!number(p.text) && letters(p.text) > 0) words++;
            if (words * 10 >= r.size() * 6 && (heading < 0 || r.size() > rows.get(heading).size())) heading = i;
        }
        if (heading < 0) return;
        List<Piece> columns = rows.get(heading).pieces;
        for (int i = heading + 1; i < rows.size(); i++) {
            Row r = rows.get(i);
            List<Piece> lined = lineUp(split(r.pieces, columns), columns);
            if (r.size() == 1) {
                // A line read as one cell: by what its words are, when that splits it further than where they sit.
                List<Piece> typed = byType(r.pieces.get(0), columns);
                if (typed != null && (lined == null || filled(typed) > filled(lined))) lined = typed;
            }
            if (lined != null) r.pieces = lined;
        }
    }

    private static int filled(List<Piece> row) {
        int n = 0;
        for (Piece p : row) if (!p.text.isEmpty()) n++;
        return n;
    }

    /** Headings that name a serial, a mobile, an amount (English, Hinglish, Hindi). */
    private static final Pattern SERIAL_HEADING = Pattern.compile("(?i)^(?:s\\.?\\s*no\\.?|sl\\.?(?:\\s*no\\.?)?|sr\\.?(?:\\s*no\\.?)?|#|no\\.?|क्र.*|क्रम.*)$");
    private static final Pattern MOBILE_HEADING = Pattern.compile("(?i).*(?:mob|phone|contact|cell|whats\\s*app|मोबाइल|फोन|फ़ोन).*");
    private static final Pattern AMOUNT_HEADING = Pattern.compile(
            "(?i).*(?:amount|amt|balance|bal\\b|due|total|outstanding|closing|baki|bakaya|rs\\.?$|₹|बकाया|रकम|राशि|बाकी).*");

    /**
     * A line read as one cell (its words a space apart, not under their headings): a serial at its
     * start goes under a serial heading ("S.No", "Sl", "क्र.सं."), a mobile at its end under a
     * mobile heading, an amount under an amount heading ("Amount", "Balance", "बकाया"), and the
     * words between under the first heading after the serial's. Null when a heading for one of
     * them is missing or they wouldn't stay in order: the line is then left as read (Stage 4 reads it).
     */
    private static List<Piece> byType(Piece p, List<Piece> columns) {
        int n = columns.size();
        int from = 0, to = p.words.size();
        Piece serial = null;
        if (to >= 2 && SERIAL.matcher(p.words.get(0).text()).matches() && SERIAL_HEADING.matcher(columns.get(0).text.strip()).matches()) {
            serial = p.part(0, 1);
            from = 1;
        }
        List<Piece> values = new ArrayList<>();
        List<Integer> valueColumns = new ArrayList<>();
        int limit = n; // values go right to left, each left of the last
        while (to - from >= 2) {
            int cut = valueStart(p.words, from, to);
            if (cut < 0) break;
            Piece value = p.part(cut, to);
            String last = value.words.get(value.words.size() - 1).text();
            boolean mobile = MOBILE.matcher(last).matches() || value.words.size() > 1 && MOBILE.matcher(value.words.get(0).text()).matches();
            Pattern heading = mobile ? MOBILE_HEADING : AMOUNT_HEADING;
            int c = -1;
            for (int k = limit - 1; k >= 0; k--) if (heading.matcher(columns.get(k).text).matches()) { c = k; break; }
            if (c < 0) break;
            values.add(0, value);
            valueColumns.add(0, c);
            limit = c;
            to = cut;
        }
        if (serial == null && values.isEmpty()) return null;
        int nameColumn = serial == null ? 0 : 1;
        if (nameColumn >= limit) return null;
        Piece[] out = new Piece[n];
        if (serial != null) out[0] = serial;
        out[nameColumn] = p.part(from, to);
        for (int i = 0; i < values.size(); i++) out[valueColumns.get(i)] = values.get(i);
        List<Piece> row = new ArrayList<>(n);
        for (int c = 0; c < n; c++) row.add(out[c] != null ? out[c] : new Piece("", columns.get(c).x, columns.get(c).x, List.of()));
        return row;
    }

    /**
     * The row's cells with a serial at the start of its first cell, and a mobile or amount at the
     * end of any cell, made cells of their own when they sit under another heading than the rest.
     */
    private static List<Piece> split(List<Piece> pieces, List<Piece> columns) {
        List<Piece> out = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            Piece p = pieces.get(i);
            List<Piece> tail = new ArrayList<>();
            int from = 0, to = p.words.size();
            if (i == 0 && to >= 2 && SERIAL.matcher(p.words.get(0).text()).matches()) {
                Piece serial = p.part(0, 1), rest = p.part(1, to);
                if (column(serial, columns) != column(rest, columns)) {
                    out.add(serial);
                    from = 1;
                }
            }
            while (to - from >= 2) {
                int cut = valueStart(p.words, from, to);
                if (cut < 0) break;
                Piece value = p.part(cut, to), rest = p.part(from, cut);
                if (column(value, columns) == column(rest, columns)) break;
                tail.add(0, value);
                to = cut;
            }
            out.add(from == 0 && to == p.words.size() ? p : p.part(from, to));
            out.addAll(tail);
        }
        return out;
    }

    /**
     * Where a mobile or an amount (with its "Dr", "Cr", "Rs." words) ends the words from
     * {@code from} to {@code to}, leaving at least one word before it; -1 when none does.
     */
    private static int valueStart(List<PdfImportText.Word> words, int from, int to) {
        int end = to;
        while (end - 1 > from && AMOUNT_WORD.matcher(words.get(end - 1).text()).matches()) end--;
        if (end - 1 <= from) return -1;
        String last = words.get(end - 1).text();
        boolean mobile = end == to && MOBILE.matcher(last).matches();
        boolean amount = AMOUNT.matcher(last).matches();
        if (!mobile && !amount) return -1;
        int start = end - 1;
        if (start - 1 > from && AMOUNT_WORD.matcher(words.get(start - 1).text()).matches()) start--;
        return start;
    }

    /**
     * Each cell under its heading's column, blanks where a column has none, or null when that
     * can't be done without doubt: a cell under the same heading as another (after moving the one
     * with the weaker claim to the free column next to it, within MAX_SHIFT points), or more cells
     * than headings.
     */
    private static List<Piece> lineUp(List<Piece> pieces, List<Piece> columns) {
        int n = columns.size();
        if (pieces.isEmpty() || pieces.size() > n) return null;
        int[] at = new int[pieces.size()];
        for (int i = 0; i < pieces.size(); i++) at[i] = column(pieces.get(i), columns);
        for (int i = 1; i < pieces.size(); i++) {
            if (at[i] > at[i - 1]) continue;
            if (at[i] < at[i - 1]) return null;
            // Two cells under one heading: the one with less of it moves to the next column on its side.
            float before = overlap(pieces.get(i - 1), columns.get(at[i])), after = overlap(pieces.get(i), columns.get(at[i]));
            boolean moved = false;
            if (after <= before && at[i] + 1 < n && (i + 1 >= pieces.size() || at[i + 1] > at[i] + 1)
                    && gap(pieces.get(i), columns.get(at[i] + 1)) <= MAX_SHIFT) {
                at[i]++;
                moved = true;
            } else if (after > before && at[i - 1] - 1 >= 0 && (i - 2 < 0 || at[i - 2] < at[i - 1] - 1)
                    && gap(pieces.get(i - 1), columns.get(at[i - 1] - 1)) <= MAX_SHIFT) {
                at[i - 1]--;
                moved = true;
            }
            if (!moved) return null;
        }
        Piece[] out = new Piece[n];
        for (int i = 0; i < pieces.size(); i++) out[at[i]] = pieces.get(i);
        List<Piece> row = new ArrayList<>(n);
        for (int c = 0; c < n; c++) row.add(out[c] != null ? out[c] : new Piece("", columns.get(c).x, columns.get(c).x, List.of()));
        return row;
    }

    /** The heading a cell sits under: the one it overlaps most, else the nearest. */
    private static int column(Piece p, List<Piece> columns) {
        int best = 0;
        float most = 0, nearest = Float.MAX_VALUE;
        boolean overlapping = false;
        for (int c = 0; c < columns.size(); c++) {
            float o = overlap(p, columns.get(c));
            if (o > most) {
                most = o;
                best = c;
                overlapping = true;
            } else if (!overlapping) {
                float g = gap(p, columns.get(c));
                if (g < nearest) {
                    nearest = g;
                    best = c;
                }
            }
        }
        return best;
    }

    private static float overlap(Piece p, Piece column) {
        return Math.max(0, Math.min(p.right, column.right) - Math.max(p.x, column.x));
    }

    /** The space between a cell and a heading; 0 when they overlap. */
    private static float gap(Piece p, Piece column) {
        return Math.max(0, Math.max(column.x - p.right, p.x - column.right));
    }

    static boolean number(String cell) {
        return cell.length() <= 40 && NUMBER.matcher(cell.strip()).matches();
    }

    private static int letters(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (Character.isLetter(s.charAt(i))) n++;
        return n;
    }

    private static float median(List<Float> values) {
        float[] a = new float[values.size()];
        for (int i = 0; i < a.length; i++) a[i] = values.get(i);
        Arrays.sort(a);
        return a[a.length / 2];
    }
}
