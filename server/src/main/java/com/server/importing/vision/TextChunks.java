package com.server.importing.vision;

import com.server.importing.RawDocument;
import com.server.importing.RawTable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A text file (text PDF, Excel, CSV) as plain text for the AI (owner, 8 Nov 2026: every file is read
 * by the AI into one fixed review table): the titles and header lines first, then each table row as
 * one line of cells joined with " | ", cut into chunks of rows with the header lines repeated in each.
 * Also the two checks on what the AI gave back: the item rows each chunk has, and whether a number is
 * in the chunk's text at all.
 */
public final class TextChunks {

    /** A text PDF's own words are sent whole when they are at most this long and fit one call. */
    static final int PDF_TEXT_MAX = 30_000;
    /** Header lines repeated in each chunk at most. */
    static final int HEAD_MAX = 25;

    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");
    /** A number written the European way: dots between thousands, a comma before the paise ("1.250,00", "300,00"). */
    private static final Pattern EUROPEAN = Pattern.compile("(?<![\\d.,])(?:\\d{1,3}(?:\\.\\d{3})+(?:,\\d{1,2})?|\\d+,\\d{1,2})(?![\\d.,])");
    private static final Pattern LETTERS = Pattern.compile("\\p{L}{3,}");
    private static final Pattern TOTAL = Pattern.compile(
            "(?i)\\b(sub\\s*-?\\s*total|grand\\s*total|total|net\\s*amount|amount\\s+in\\s+words|round(ed)?\\s*off|carried|b/f|c/f)\\b");

    private TextChunks() {
    }

    /**
     * One call's text, and the item rows its source has ({@link #dataRow}), for the row-count note.
     *
     * @param index    0-based, in the file's order
     * @param firstRow the 1-based number of its first row among the file's rows
     * @param head     the header lines at the start of {@code text}, its row lines after them; null
     *                 when the text is a PDF's own words (not cut into row lines)
     */
    public record Chunk(int index, String text, int dataRows, int firstRow, int lastRow, String head) {

        public Chunk(int index, String text, int dataRows, int firstRow, int lastRow) {
            this(index, text, dataRows, firstRow, lastRow, null);
        }

        /** Its row lines (after the header lines); empty for a PDF's own words. */
        List<String> rowLines() {
            if (head == null || text.length() <= head.length()) return List.of();
            List<String> out = new ArrayList<>();
            for (String l : text.substring(head.length()).split("\n")) if (!l.isBlank()) out.add(l);
            return out;
        }

        /**
         * The chunk as two, each with the header lines and half its rows (to ask again for the rows a
         * short answer left out, 12 Nov 2026); empty when it has fewer than 2 row lines.
         */
        List<Chunk> halves() {
            List<String> lines = rowLines();
            if (lines.size() < 2) return List.of();
            int mid = lines.size() / 2;
            List<Chunk> out = new ArrayList<>(2);
            for (List<String> part : List.of(lines.subList(0, mid), lines.subList(mid, lines.size()))) {
                StringBuilder s = new StringBuilder(head);
                int n = 0;
                for (String l : part) {
                    if (!s.isEmpty()) s.append('\n');
                    s.append(l);
                    if (dataRow(java.util.Arrays.asList(l.split(" \\| ", -1)))) n++;
                }
                out.add(new Chunk(index, s.toString(), n, firstRow, lastRow, head));
            }
            return out;
        }
    }

    /**
     * The file's chunks of at most {@code perCall} rows, at most {@code maxRows} rows in all after
     * the heading lines (12 Nov 2026: the heading counted as one of the 5,000, so a 5,000-row CSV's
     * last row was never sent).
     */
    public static List<Chunk> chunks(RawDocument doc, int perCall, int maxRows) {
        perCall = Math.max(10, perCall);
        Set<String> titles = new LinkedHashSet<>();
        for (RawTable t : doc.tables()) {
            for (String title : t.titles()) if (title != null && !title.isBlank()) titles.add(title.trim());
        }
        List<List<String>> rows = rows(doc);
        int headings = headings(rows);
        if (rows.size() - headings > maxRows) rows = rows.subList(0, headings + maxRows);
        // A PDF's table also takes the lines around the items (a phone, a GSTIN): an item row there
        // has two numbers at least (its qty and an amount or rate).
        int need = doc.format() == RawDocument.Format.PDF ? 2 : 1;
        int dataRows = 0;
        for (List<String> r : rows) if (dataRow(r, need)) dataRows++;

        // A short text PDF: its own words, in reading order, so the seller, the "Bill to" party, the
        // bill's number, date and totals around the table are all there.
        if (doc.format() == RawDocument.Format.PDF && !doc.text().isBlank() && doc.text().length() <= PDF_TEXT_MAX
                && rows.size() <= perCall) {
            return List.of(new Chunk(0, doc.text().strip(), dataRows, 1, rows.size()));
        }

        // The header lines: the titles, then the rows before the first item row (the headings).
        List<String> head = new ArrayList<>(titles);
        int first = headings;
        for (List<String> r : rows.subList(0, first)) head.add(line(r));
        if (head.size() > HEAD_MAX) head = head.subList(0, HEAD_MAX);
        String headText = String.join("\n", head);

        List<Chunk> out = new ArrayList<>();
        if (first >= rows.size()) {
            out.add(new Chunk(0, headText, 0, 1, rows.size()));
            return out;
        }
        for (int from = first, i = 0; from < rows.size(); from += perCall, i++) {
            int to = Math.min(rows.size(), from + perCall);
            StringBuilder s = new StringBuilder(headText);
            int n = 0;
            for (List<String> r : rows.subList(from, to)) {
                if (!s.isEmpty()) s.append('\n');
                s.append(line(r));
                if (dataRow(r)) n++;
            }
            out.add(new Chunk(i, s.toString(), n, from + 1, to, headText));
        }
        return out;
    }

    /** The file's rows that have a value, every table's in order. */
    private static List<List<String>> rows(RawDocument doc) {
        List<List<String>> rows = new ArrayList<>();
        for (RawTable t : doc.tables()) {
            for (List<String> r : t.cells()) if (r.stream().anyMatch(c -> c != null && !c.isBlank())) rows.add(r);
        }
        return rows;
    }

    /**
     * The heading lines before the first item row (5 at most): up to and including a heading row
     * ("Name | Company | Unit | MRP"), else every line before the first with a number. A product with
     * no number in it right under the headings ("Agarbatti | ITC | Pooja | DOZ") is an item, never a
     * heading: taken as one it went out with the headings in every chunk and was read once a chunk
     * (owner, 15 Nov 2026: 339 rows from a 318-row list).
     */
    private static int headings(List<List<String>> rows) {
        for (int i = 0; i < rows.size() && i < 5; i++) {
            if (headingRow(rows.get(i))) return i + 1;
        }
        int first = 0;
        while (first < rows.size() && first < 5 && !dataRow(rows.get(first))) first++;
        return first;
    }

    /** Words a heading row names its item column with. */
    private static final java.util.regex.Pattern ITEM_HEADING = java.util.regex.Pattern.compile(
            "(?i)^(s\\.? ?no\\.?|sr\\.? ?no\\.?|name|item|items|item name|product|product name|products|particulars|description|"
                    + "name of item|item description|stock item|party|party name|customer|customer name|supplier|supplier name|ledger|ledger name)$");

    /** A heading row: one of its cells names the item column, and none holds a number. */
    static boolean headingRow(List<String> row) {
        boolean names = false;
        for (String c : row) {
            if (c == null || c.isBlank()) continue;
            String t = c.trim().replaceAll("\\s+", " ");
            if (t.matches(".*\\d.*")) return false;
            if (ITEM_HEADING.matcher(t).matches()) names = true;
        }
        return names;
    }

    /** Whether the file has more than {@code maxRows} rows after its heading lines (the rest aren't read). */
    public static boolean overMax(RawDocument doc, int maxRows) {
        List<List<String>> rows = rows(doc);
        return rows.size() - headings(rows) > maxRows;
    }

    /**
     * A row's cells joined with " | ". A blank cell before the row's last value stays as an empty
     * cell, so each value stands under its heading ("Bansal Traders | Sundry Creditors |  | 1200.00":
     * the amount is under Credit, not Debit); blank cells at the end are left out.
     */
    static String line(List<String> row) {
        int last = row.size() - 1;
        while (last >= 0 && (row.get(last) == null || row.get(last).isBlank())) last--;
        StringBuilder s = new StringBuilder();
        for (int i = 0; i <= last; i++) {
            String c = row.get(i);
            if (i > 0) s.append(" | ");
            if (c != null && !c.isBlank()) s.append(c.trim().replaceAll("\\s+", " "));
        }
        return s.toString();
    }

    /** An item row: a name-like cell (3 letters in a row) and a number cell, and not a total. */
    static boolean dataRow(List<String> row) {
        return dataRow(row, 1);
    }

    /** As {@link #dataRow(List)}, with at least {@code numbers} number cells. */
    static boolean dataRow(List<String> row, int numbers) {
        boolean name = false;
        int number = 0;
        for (String c : row) {
            if (c == null || c.isBlank()) continue;
            if (TOTAL.matcher(c).find()) return false;
            if (number(c) != null) number++;
            else if (LETTERS.matcher(c).find()) name = true;
        }
        return name && number >= numbers;
    }

    /** A cell that is a number ("₹ 1,250.00", "105/-", "12"); null otherwise. */
    static BigDecimal number(String cell) {
        String s = cell.replace("₹", "").replaceAll("(?i)^rs\\.?", "").replace("/-", "").replace(",", "").trim();
        if (s.isEmpty() || s.length() > 30) return null;
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Every number written in {@code text}, plain ("1,222.00" as 1222, "60.40" as 60.4). */
    public static Set<String> numbers(String text) {
        Set<String> out = new HashSet<>();
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            String n = plain(m.group().replace(",", ""));
            if (n != null) out.add(n);
        }
        // "1.250,00" is 1250 too (a semicolon CSV from Europe), as the prompt tells the model to read it.
        Matcher e = EUROPEAN.matcher(text);
        while (e.find()) {
            String n = plain(e.group().replace(".", "").replace(",", "."));
            if (n != null) out.add(n);
        }
        return out;
    }

    /** A number as plain text with no trailing zeros; null when it isn't one. */
    static String plain(String s) {
        if (s == null) return null;
        try {
            BigDecimal d = new BigDecimal(s.trim().replace(",", ""));
            d = d.abs().stripTrailingZeros();
            return d.scale() < 0 ? d.setScale(0, RoundingMode.UNNECESSARY).toPlainString() : d.toPlainString();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /**
     * The values of a read row that aren't in its chunk's text, each as a note ("Rs. 105 isn't in
     * the file: check it"). {@code costKey}'s value may also be worked out as an amount in the file ÷
     * the row's {@code qty} (a bill with only a quantity and a line total).
     */
    public static List<String> missing(Map<String, String> values, List<String> keys, String costKey, Set<String> inFile) {
        List<String> notes = new ArrayList<>();
        for (String key : keys) {
            String v = values.get(key);
            if (v == null || v.isBlank()) continue;
            String n = plain(v);
            if (n == null || inFile.contains(n)) continue;
            if (key.equals(costKey) && worked(n, values.get("qty"), inFile)) continue;
            if (key.equals(costKey) && discounted(n, values.get("mrp"), inFile)) continue;
            boolean money = !key.equals("qty");
            notes.add((money ? "Rs. " : "") + v + " isn't in the file: check it");
        }
        return notes;
    }

    /** The note on a read row whose name isn't in its chunk's text (a misread: "11OMM" for "110MM", 14 Nov 2026). */
    public static final String NAME_NOT_IN_FILE = "This name isn't in the file as written: check it";

    private static final Pattern ENTITY = Pattern.compile("&(?:[a-zA-Z]{2,8}|#\\d{1,7}|#[xX][0-9a-fA-F]{1,6});");
    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

    /** {@code text}'s words of letters and digits, lowercase: case, spaces, punctuation and "&amp;"-style entities gone. */
    static List<String> words(String text) {
        String s = ENTITY.matcher(text == null ? "" : text).replaceAll(" ").toLowerCase(java.util.Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String w : NOT_WORD.split(s)) if (!w.isEmpty()) out.add(w);
        return out;
    }

    /** {@code text} as one run of its words ("Parle-G  (48 pc)" is "parleg48pc"), to look a name up in. */
    static String squashed(String text) {
        return String.join("", words(text));
    }

    /** Whether {@code text} has letters of another script than Latin (Hindi: the AI gives such names in English letters). */
    static boolean otherScript(String text) {
        return text.codePoints().anyMatch(c -> Character.isLetter(c)
                && Character.UnicodeScript.of(c) != Character.UnicodeScript.LATIN);
    }

    /**
     * The rows (by their place in {@code names}, a chunk's read rows in order) whose names aren't in
     * the chunk's {@code text} as written:
     * <ul>
     *   <li>a word of the name (2 letters or digits at least) that isn't anywhere in the text with
     *       its case, spaces and punctuation gone ("11omm" for "110MM"). A name joined from two cells
     *       or lines, or with a pack size or price kept or left out, still has all its words there;</li>
     *   <li>a name given to more rows than the lines that have it: another line's name, that line's
     *       own name left out. The rows kept are those nearest each line by their order among the
     *       rows placed for sure (a name on one line, one row), the others are marked.</li>
     * </ul>
     * None when the text has Hindi (or any other script than Latin): the AI writes those names in
     * English letters, as asked.
     */
    public static Set<Integer> misnamed(List<String> names, String text) {
        Set<Integer> out = new java.util.TreeSet<>();
        if (text == null || otherScript(text)) return out;
        String all = squashed(text);
        Map<String, List<Integer>> byName = new java.util.LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            if (name == null || name.isBlank()) continue;
            List<String> w = words(name).stream().filter(x -> x.length() >= 2).toList();
            if (w.isEmpty()) continue;
            if (!w.stream().allMatch(all::contains)) {
                out.add(i);
                continue;
            }
            byName.computeIfAbsent(squashed(name), k -> new ArrayList<>()).add(i);
        }
        List<String> lines = new ArrayList<>();
        for (String l : text.split("\n")) if (!l.isBlank()) lines.add(squashed(l));
        Map<String, List<Integer>> at = new java.util.HashMap<>();
        int[] anchor = new int[names.size()];
        java.util.Arrays.fill(anchor, -1);
        for (Map.Entry<String, List<Integer>> e : byName.entrySet()) {
            List<Integer> on = new ArrayList<>();
            for (int l = 0; l < lines.size(); l++) if (lines.get(l).contains(e.getKey())) on.add(l);
            at.put(e.getKey(), on);
            if (on.size() == 1 && e.getValue().size() == 1) anchor[e.getValue().get(0)] = on.get(0);
        }
        for (Map.Entry<String, List<Integer>> e : byName.entrySet()) {
            List<Integer> on = at.get(e.getKey());
            List<Integer> rows = new ArrayList<>(e.getValue());
            // On no single line: joined from two lines or cells, so not counted.
            if (on.isEmpty() || rows.size() <= on.size()) continue;
            for (int line : on) {
                Integer best = null;
                for (Integer r : rows) {
                    if (best == null || Math.abs(expectedLine(r, anchor) - line) < Math.abs(expectedLine(best, anchor) - line)) best = r;
                }
                rows.remove(best);
            }
            out.addAll(rows);
        }
        return out;
    }

    /** The line a row would be on: by the nearest row before it placed for sure, else the one after, else its own place. */
    private static int expectedLine(int row, int[] anchor) {
        for (int p = row - 1; p >= 0; p--) if (anchor[p] >= 0) return anchor[p] + (row - p);
        for (int q = row + 1; q < anchor.length; q++) if (anchor[q] >= 0) return anchor[q] - (q - row);
        return row;
    }

    /**
     * Whether {@code cost} is the MRP less a discount % in the file, to the paisa (a bill with MRP
     * and Disc % but no Rate column: about 40 false CHECKs a read before, 9 Nov 2026).
     */
    private static boolean discounted(String cost, String mrp, Set<String> inFile) {
        BigDecimal m;
        BigDecimal c;
        try {
            m = new BigDecimal(mrp);
            c = new BigDecimal(cost);
        } catch (RuntimeException e) {
            return false;
        }
        if (m.signum() <= 0) return false;
        BigDecimal hundred = BigDecimal.valueOf(100);
        for (String d : inFile) {
            BigDecimal pct = new BigDecimal(d);
            if (pct.signum() <= 0 || pct.compareTo(hundred) >= 0) continue;
            BigDecimal net = m.multiply(hundred.subtract(pct)).divide(hundred, 2, RoundingMode.HALF_UP);
            if (net.subtract(c).abs().compareTo(new BigDecimal("0.01")) <= 0) return true;
        }
        return false;
    }

    /** A buyer label on a bill, then the name after it (on its line, or the next line when none). */
    private static final Pattern BUYER_LABEL = Pattern.compile(
            "(?iu)(?:buyer\\s*\\(bill(?:ed)?\\s*to\\)|bill(?:ed)?\\s*to|sold\\s*to|ship(?:ped)?\\s*to|buyer|consignee|party(?:\\s*name)?|customer(?:\\s*name)?|पार्टी(?:\\s*का\\s*नाम)?|खरीदार|m/s\\.?)(?:[ ]*\\([^)]{0,20}\\))?[ ]*[:\\-–.]?[ ]*");

    /**
     * The names printed after a buyer label in a bill's text ("Bill To: XYZ Stores", "Party" then
     * the name on the next line, "पार्टी: ..."). "M/s" counts only after the first line: a seller's
     * own name can start with it there.
     */
    static List<String> buyerNames(String text) {
        List<String> names = new ArrayList<>();
        if (text == null) return names;
        String[] lines = text.split("\\R");
        int first = -1;
        for (int i = 0; i < lines.length && i < 40; i++) {
            String line = lines[i];
            if (line.isBlank()) continue;
            if (first < 0) first = i;
            Matcher m = BUYER_LABEL.matcher(line);
            while (m.find()) {
                if (m.group().trim().toLowerCase(java.util.Locale.ROOT).startsWith("m/s") && i == first) continue;
                if (m.start() > 0 && Character.isLetter(line.charAt(m.start() - 1))) continue; // "Thirdparty"
                // The name on the label's line is up to the next cell (" | ", or a PDF's tab): a cell after it is
                // another column, such as the seller's name on the right or the invoice number.
                String name = cut(line.substring(m.end()).split("[|\\t]", 2)[0]);
                if (letters(name) >= 3) {
                    if (names.size() < 8) names.add(name);
                    continue;
                }
                // Else the first cell of the next two lines (Tally's "Buyer (Bill to)" has the
                // invoice number beside it and the buyer two lines down, under "Delivery Note").
                for (int j = i + 1, seen = 0; j < lines.length && seen < 2; j++) {
                    if (lines[j].isBlank()) continue;
                    seen++;
                    String next = cut(BUYER_LABEL.matcher(lines[j].split("[|\\t]", 2)[0]).replaceFirst(""));
                    if (letters(next) >= 3 && names.size() < 8) names.add(next);
                }
            }
        }
        return names;
    }

    /** Whether {@code party} is one of {@code buyers}: the same words, or one starting with the other. */
    static boolean isBuyer(String party, List<String> buyers) {
        String p = firm(party);
        if (p.length() < 4) return false;
        for (String b : buyers) {
            String n = firm(b);
            if (n.length() < 4) continue;
            if (p.equals(n) || p.startsWith(n + " ") || n.startsWith(p + " ")) return true;
        }
        return false;
    }

    /** A name to the next column (" | ", a run of spaces, a tab) or a GSTIN / phone / address word. */
    private static String cut(String s) {
        String t = s.split("\\s\\|\\s|\\t|\\s{3,}|(?i)\\b(?:gstin|gst no|ph|phone|mob|mobile|address|addr|state|date|invoice|bill no)\\b", 2)[0];
        return t.replaceAll("[,;:.\\-\\s]+$", "").trim();
    }

    private static int letters(String s) {
        return (int) s.codePoints().filter(Character::isLetter).count();
    }

    /** A firm's name to compare: lower case, "M/s" and punctuation off, spaces single. */
    private static String firm(String s) {
        if (s == null) return "";
        return s.toLowerCase(java.util.Locale.ROOT).replaceAll("^\\s*m/s\\.?\\s*", "")
                .replaceAll("[^\\p{L}\\p{M}\\p{N}]+", " ").trim();
    }

    /** Whether {@code cost} is some number in the file ÷ {@code qty}, to the paisa. */
    private static boolean worked(String cost, String qty, Set<String> inFile) {
        BigDecimal q;
        BigDecimal c;
        try {
            q = new BigDecimal(qty);
            c = new BigDecimal(cost).setScale(2, RoundingMode.HALF_UP);
        } catch (RuntimeException e) {
            return false;
        }
        if (q.signum() <= 0) return false;
        for (String a : inFile) {
            BigDecimal amount = new BigDecimal(a);
            if (amount.divide(q, 2, RoundingMode.HALF_UP).compareTo(c) == 0) return true;
        }
        return false;
    }

    /** The note when the AI gave back fewer rows than the file's item rows. */
    public static String rowCountNote(int inFile, int read) {
        return "The file has " + inFile + " item rows; " + read + " were read: check the last rows.";
    }
}
