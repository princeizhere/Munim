package com.server.importing.rows;

import com.server.importing.ColumnMapping;
import com.server.importing.DocumentHeader;
import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import com.server.importing.RawTable;
import com.server.importing.RowInterpreter;
import com.server.importing.TargetField;
import com.server.util.BusinessZone;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What every Stage 4 interpreter does the same way: walk the mapped rows, leave out blank rows,
 * totals, charges, taxes and repeated headings ({@link RowFilters}), read each row's mapped cells
 * by field key and hand them to the target's {@link #read}, then let the target look at the whole
 * table ({@link #finish}: repeats, totals, the header). A fix ({@link #fix}) reads a row again from
 * its values with the owner's text over them. Nothing here touches the database or throws on a
 * row: a row that can't be read is UNREAD with its raw cells.
 */
abstract class TableRows implements RowInterpreter {


    /** "1. ", "1) ", "(1) ", "12. " in front of a name: a serial number, not part of it. */
    private static final Pattern SERIAL = Pattern.compile("^\\(?\\d{1,4}[.)]\\)?\\s+(?=\\S)");
    /** An HSN/SAC code at a name's end: "... HSN 3917", "(HSN: 39174000)", or a bare 6- or 8-digit code. */
    private static final Pattern HSN_LABELLED = Pattern.compile("(?i)\\s*[(\\[]?\\s*(?:hsn|sac)(?:\\s*/\\s*sac)?(?:\\s*code)?\\s*[:#.\\-]?\\s*\\d{4,8}\\s*[)\\]]?\\s*$");
    private static final Pattern HSN_BARE = Pattern.compile("\\s+\\d{6}(?:\\d{2})?$");
    /** More words than a name has: a sentence (an instruction printed on a photo, a note). */
    private static final int MAX_NAME_WORDS = 12;

    /** One table being read: what every row needs to know. */
    static final class Context {
        final ImportTarget target;
        final RawTable table;
        final ColumnMapping mapping;
        /** Field key → column, for the mapped, saved fields (IGNORED ones aren't read). */
        final Map<String, Integer> columns = new LinkedHashMap<>();
        /** The column read as the name (-1 when none is mapped). */
        final int nameColumn;
        /** The columns' headings, for repeated heading rows. */
        final List<String> headings = new ArrayList<>();
        /** A unit read from the qty column's heading ("Qty (Kg)"), or null. */
        final String unitHint;
        /** A vision read: the last column is the line's text as seen. */
        final boolean vision;
        final int textColumn;
        final LocalDate today = LocalDate.now(BusinessZone.ZONE);
        /** The rows left out as totals, charges and taxes, with their kind, for the totals check. */
        final List<Skipped> skipped = new ArrayList<>();
        /** Reading a row the owner fixed ({@link #fix}): typed values only, no table around it. */
        final boolean fixing;

        Context(RawTable table, ColumnMapping mapping) {
            this(table, mapping, false);
        }

        Context(RawTable table, ColumnMapping mapping, boolean fixing) {
            this.fixing = fixing;
            this.target = mapping.target();
            this.table = table;
            this.mapping = mapping;
            String hint = null;
            int text = -1;
            for (ColumnMapping.Column c : mapping.columns()) {
                while (headings.size() <= c.index()) headings.add("");
                headings.set(c.index(), c.heading() == null ? "" : c.heading());
                if (c.field() == null) {
                    if (mapping.source() == ColumnMapping.Source.VISION) text = c.index();
                    continue;
                }
                TargetField f = target.field(c.field()).orElse(null);
                if (f == null || f.role() == TargetField.Role.IGNORED) continue;
                columns.putIfAbsent(c.field(), c.index());
                if (c.field().equals("qty") && c.unitHint() != null) hint = RowValues.unit(c.unitHint());
            }
            String nameKey = target == ImportTarget.DUES ? "customer_name" : "name";
            this.nameColumn = columns.getOrDefault(nameKey, -1);
            this.unitHint = hint;
            this.vision = mapping.source() == ColumnMapping.Source.VISION;
            this.textColumn = text;
        }

        /** No heading row (vision, or a file without one): nothing to repeat. */
        List<String> headingsToMatch() {
            return mapping.headerRow() < 0 ? List.of() : headings;
        }
    }

    /** A row left out by {@link RowFilters}, with its cells. */
    record Skipped(int row, RowFilters.Kind kind, List<String> cells) {
    }

    /** One row's reading, built by {@link #read}. */
    static final class Read {
        final Map<String, Object> values = new LinkedHashMap<>();
        final List<String> notes = new ArrayList<>();
        boolean unread;
        boolean check;
        /** Left out on purpose (a group heading, an advance on Import Dues): SKIPPED_TOTAL. */
        boolean skip;

        void unread(String note) {
            unread = true;
            notes.add(note);
        }

        void check(String note) {
            check = true;
            notes.add(note);
        }

        void note(String note) {
            notes.add(note);
        }

        ImportRow.Status status() {
            return skip ? ImportRow.Status.SKIPPED_TOTAL : unread ? ImportRow.Status.UNREAD
                    : check ? ImportRow.Status.CHECK : ImportRow.Status.OK;
        }
    }

    // ------------------------------------------------------------------ the walk

    @Override
    public InterpretedRows rows(RawTable table, ColumnMapping mapping) {
        Context ctx = new Context(table, mapping);
        List<ImportRow> out = new ArrayList<>();
        int end = Math.min(mapping.endRow(), table.cells().size());
        // Each column's sum over the data rows since the last total, for a total with no label.
        Map<Integer, BigDecimal> sums = new HashMap<>();
        int rowsSummed = 0;
        for (int r = Math.max(0, mapping.firstRow()); r < end; r++) {
            List<String> cells = table.cells().get(r);
            if (RowFilters.blank(cells)) continue;
            List<String> raw = rawCells(cells);
            RowFilters.Kind kind = RowFilters.skip(raw, ctx.nameColumn, ctx.headingsToMatch());
            if (kind == null && unlabelledTotal(raw, ctx.nameColumn, sums, rowsSummed)) kind = RowFilters.Kind.TOTAL;
            if (kind == null) {
                rowsSummed++;
                for (int c = 0; c < raw.size(); c++) {
                    if (c == ctx.nameColumn) continue;
                    RowValues.Amount a = RowValues.amount(raw.get(c));
                    if (a != null) sums.merge(c, a.value(), BigDecimal::add);
                }
            } else if (kind == RowFilters.Kind.TOTAL) {
                sums.clear();
                rowsSummed = 0;
            }
            if (kind != null) {
                ctx.skipped.add(new Skipped(r, kind, raw));
                out.add(new ImportRow(r, table.page(), ImportRow.Status.SKIPPED_TOTAL, Map.of(), raw, List.of(kind.note()), null));
                continue;
            }
            Map<String, String> texts = new LinkedHashMap<>();
            ctx.columns.forEach((field, col) -> {
                String v = col < raw.size() ? RowValues.clean(raw.get(col)) : null;
                if (v != null) texts.put(field, v);
            });
            if (ctx.target == ImportTarget.PURCHASE_LINES && !ctx.vision) {
                // The cells no field reads, for a rate and discount a PDF ran together ("105.00 PC 50 %").
                StringBuilder rest = new StringBuilder();
                for (int c = 0; c < raw.size(); c++) {
                    final int at = c;
                    if (raw.get(c).isBlank() || mapping.columns().stream().anyMatch(k -> k.index() == at && k.field() != null)) continue;
                    rest.append(rest.isEmpty() ? "" : " ").append(raw.get(c).strip());
                }
                if (!rest.isEmpty()) texts.put(LineRows.REST, rest.toString());
            }
            Read read = new Read();
            // A photo's line as seen is its last cell (not shown as a column, owner 3 Nov 2026).
            int textAt = ctx.textColumn >= 0 ? ctx.textColumn : ctx.vision ? raw.size() - 1 : -1;
            String lineText = textAt >= 0 && textAt < raw.size() ? raw.get(textAt) : null;
            try {
                read(ctx, r, texts, lineText, read);
            } catch (RuntimeException e) {
                // A row never stops the file: one that trips anything here is shown for the owner to fix.
                read.unread("This row couldn't be read.");
            }
            if (ctx.vision && lineText != null && lineText.startsWith(RowValues.UNCLEAR_LINE)) {
                read.unread("The photo's line couldn't be read with confidence.");
            }
            out.add(new ImportRow(r, table.page(), read.status(), read.values, raw, read.notes, null));
        }
        return finish(ctx, out);
    }

    /**
     * A row of numbers only under a blank name, one of them its column's sum over the rows above (two
     * at least): a total with no label, as Tally prints the lines' sum above the taxes. A row of
     * numbers that isn't a sum is a line whose name is missing (UNREAD).
     */
    private static boolean unlabelledTotal(List<String> raw, int nameColumn, Map<Integer, BigDecimal> sums, int rowsSummed) {
        if (nameColumn < 0 || rowsSummed < 2) return false;
        if (nameColumn < raw.size() && RowValues.clean(raw.get(nameColumn)) != null) return false;
        if (!RowFilters.numbersOnly(raw)) return false;
        for (int c = 0; c < raw.size(); c++) {
            RowValues.Amount a = RowValues.amount(raw.get(c));
            BigDecimal sum = sums.get(c);
            if (a != null && sum != null && sum.signum() != 0 && a.value().subtract(sum).abs().compareTo(new BigDecimal("0.05")) <= 0) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ImportRow fix(ImportTarget target, ImportRow row, Map<String, String> typed) {
        Map<String, String> texts = new LinkedHashMap<>();
        row.values().forEach((k, v) -> {
            if (target.field(k).map(f -> f.role() != TargetField.Role.IGNORED).orElse(false) && v != null) {
                texts.put(k, asText(v));
            }
        });
        if (typed != null) {
            typed.forEach((k, v) -> {
                if (k == null || target.field(k).map(f -> f.role() == TargetField.Role.IGNORED).orElse(true)) return;
                String t = RowValues.clean(v);
                if (t == null) texts.remove(k);
                else texts.put(k, t);
            });
        }
        ColumnMapping fixed = fixMapping(target);
        Context ctx = new Context(RawTable.of("fix", List.of()), fixed, true);
        Read read = new Read();
        try {
            read(ctx, row.row(), texts, null, read);
        } catch (RuntimeException e) {
            read.unread("This row couldn't be read.");
        }
        ImportRow.Status status = read.status() == ImportRow.Status.SKIPPED_TOTAL ? ImportRow.Status.CHECK : read.status();
        return new ImportRow(row.row(), row.page(), status, read.values, row.raw(), read.notes, row.match());
    }

    /** A mapping with every field, for reading typed text in {@link #fix}. */
    private static ColumnMapping fixMapping(ImportTarget target) {
        List<ColumnMapping.Column> columns = new ArrayList<>();
        for (TargetField f : target.fields()) {
            columns.add(new ColumnMapping.Column(columns.size(), f.label(), f.key(), 1.0, "typed", null));
        }
        return new ColumnMapping(target, 0, -1, 0, 0, 0, columns, 1.0, ColumnMapping.Level.OK,
                ColumnMapping.Source.USER, null, List.of(), List.of());
    }

    /** A value as the text it would be read back from. */
    private static String asText(Object v) {
        if (v instanceof BigDecimal b) return b.toPlainString();
        if (v instanceof Boolean b) return b ? "yes" : "no";
        return v.toString();
    }

    /** The row's cells as in the file (never null, at most 64 cells of 500 characters: a preview row, not a dump). */
    private static List<String> rawCells(List<String> cells) {
        List<String> raw = new ArrayList<>(Math.min(cells.size(), 64));
        for (int i = 0; i < cells.size() && i < 64; i++) {
            String c = cells.get(i) == null ? "" : cells.get(i);
            raw.add(c.length() > 500 ? c.substring(0, 500) : c);
        }
        return raw;
    }

    /**
     * Reads one row's texts (field key → cleaned cell text, only those with text) into {@code read}.
     * {@code lineText} is a vision line's text as seen (else null).
     */
    abstract void read(Context ctx, int row, Map<String, String> texts, String lineText, Read read);

    /** The table as a whole: repeats, totals, the header. By default the rows as they are, no header. */
    InterpretedRows finish(Context ctx, List<ImportRow> rows) {
        return new InterpretedRows(rows, null, List.of());
    }

    // ------------------------------------------------------------------ shared readers

    /**
     * A name as kept: cleaned, a leading serial ("1.", "1)") taken off, at most {@code max}
     * characters. Null (UNREAD) when there's none; UNREAD when part of it couldn't be read ("Bas?ati":
     * a photo's, or a file's wrong encoding); CHECK when it has no letters or reads like a sentence.
     * <p>
     * An HSN code at its end is taken off only for goods (PRODUCTS, PURCHASE_LINES, SALE_LINES), never
     * a party's or a due's name ("Shop 123456", a PIN): one labelled "HSN"/"SAC" from any file, and a
     * bare 6- or 8-digit code (whitespace before, nothing after) only from a PDF's text ({@link
     * RawTable#x()} known), where a column can be glued to the name. A spreadsheet's or a CSV's own
     * name cell is never cut, nor a 4-digit size ("Fevicol SH 1000").
     */
    static String name(String text, int max, Context ctx, Read read) {
        boolean goods = ctx.target == ImportTarget.PRODUCTS || ctx.target == ImportTarget.PURCHASE_LINES
                || ctx.target == ImportTarget.SALE_LINES;
        String s = RowValues.clean(text);
        if (s != null) {
            s = SERIAL.matcher(s).replaceFirst("");
            if (goods) {
                String before = s;
                s = HSN_LABELLED.matcher(s).replaceFirst("");
                if (ctx.table.x() != null) s = HSN_BARE.matcher(s).replaceFirst("");
                if (!s.equals(before)) read.note("HSN code taken off the name.");
            }
            s = RowValues.clean(s);
        }
        if (s == null) {
            read.unread("No name.");
            return null;
        }
        if (s.indexOf('?') >= 0 || s.indexOf('\uFFFD') >= 0) {
            read.unread("Part of the name couldn't be read.");
        }
        if (!s.matches("(?s).*\\p{L}.*")) read.check("The name has no letters.");
        if (s.split("\\s+").length > MAX_NAME_WORDS) read.check("The name is long, like a sentence: check it's a name.");
        if (s.length() > max) {
            read.note("The name is longer than " + max + " characters, so it's shortened.");
            s = RowValues.fit(s, max);
        }
        return s;
    }

    /** Short text (a city, a category): cleaned and cut to {@code max}. */
    static String text(String text, int max) {
        return RowValues.fit(RowValues.clean(text), max);
    }

    /**
     * A money value: rupees to the paisa, or null when there's no text. UNREAD when it can't be
     * read or is above {@code max}.
     */
    static BigDecimal money(String text, String what, BigDecimal max, Read read) {
        if (text == null) return null;
        RowValues.Amount a = RowValues.amount(text);
        if (a == null) {
            read.unread("The " + what + " '" + RowValues.fit(text, 40) + "' couldn't be read.");
            return null;
        }
        if (a.value().abs().compareTo(max) > 0) {
            read.unread("The " + what + " " + a.value().toPlainString() + " is too large.");
            return null;
        }
        return RowValues.rupees(a.value());
    }

    /** "₹1,23,456.50" for a note. */
    static String rupees(BigDecimal v) {
        BigDecimal r = v.setScale(2, java.math.RoundingMode.HALF_UP);
        boolean negative = r.signum() < 0;
        String s = r.abs().toPlainString();
        int dot = s.indexOf('.');
        String whole = s.substring(0, dot), paise = s.substring(dot);
        StringBuilder g = new StringBuilder();
        int n = whole.length();
        for (int i = 0; i < n; i++) {
            g.append(whole.charAt(i));
            int left = n - 1 - i;
            if (left > 0 && (left == 3 || (left > 3 && (left - 3) % 2 == 0))) g.append(',');
        }
        return (negative ? "-₹" : "₹") + g + (paise.equals(".00") ? "" : paise);
    }

    /** Whether two amounts agree: within a rupee or 1% of {@code b}. */
    static boolean near(BigDecimal a, BigDecimal b) {
        BigDecimal off = a.subtract(b).abs();
        return off.compareTo(BigDecimal.ONE) <= 0 || off.compareTo(b.abs().movePointLeft(2)) <= 0;
    }

    /** {@link #rows} plus the mapping's titles and the table's: where a header and a total are looked for. */
    static List<String> titles(Context ctx) {
        List<String> t = new ArrayList<>(ctx.mapping.titles());
        for (String s : ctx.table.titles()) if (!t.contains(s)) t.add(s);
        return t;
    }

    /** The document header read from titles (and header columns); null parts unknown. */
    static DocumentHeader header(String party, String number, LocalDate date, BigDecimal total, BigDecimal lines) {
        if (party == null && number == null && date == null && total == null && lines == null) return null;
        return new DocumentHeader(party, number, date, total, lines);
    }
}
