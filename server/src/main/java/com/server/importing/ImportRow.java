package com.server.importing;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One row as Stage 4 ({@link RowInterpreter}) read it, for the preview and then the saver.
 * <p>
 * {@code values} holds only fields that were read, by {@link TargetField#key()}, typed by the
 * field's {@link TargetField.Test}: {@code String} for TEXT, NAME, MOBILE (10 digits), GSTIN
 * (upper case), PIN, UNIT (upper case), HSN, BARCODE and DR_CR ("DR" or "CR"); {@code BigDecimal}
 * for MONEY (rupees, 2 places; a balance ≥ 0 in the usual direction, an advance read as 0 with a
 * note), QTY and PERCENT; {@code LocalDate} for DATE; {@code Boolean} for FLAG. IGNORED fields are
 * never in it. In JSON a date is "yyyy-MM-dd" and a BigDecimal a number.
 *
 * @param row    the row's index in its table's cells (or the line's index in a vision read), so the
 *               preview and a fix can point at it
 * @param page   the PDF page or photo it came from (1-based); 0 when not a page
 * @param status what happens to it
 * @param values the fields read (see above)
 * @param raw    the row's cells as in the file (or a vision line's text), for an unread row's inline fix
 * @param notes  short notes on what was changed or doubted: "cost = amount ÷ qty", "6 × 105 ≠ 640"
 * @param match  the Munim record it matched (a product for lines; a customer for dues; the record
 *               already there for a DUPLICATE), or null
 */
public record ImportRow(int row, int page, Status status, Map<String, Object> values, List<String> raw,
                        List<String> notes, Match match) {

    public ImportRow {
        values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        raw = raw == null ? List.of() : List.copyOf(raw);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    /** This row with another status and match (as the orchestrator marks duplicates). */
    public ImportRow with(Status status, Match match) {
        return new ImportRow(row, page, status, values, raw, notes, match);
    }

    /** What happens to a row. */
    public enum Status {
        /** Read; imported. */
        OK,
        /** Read, but a check failed (qty × rate ≠ amount; a low-confidence column): shown, imported unless excluded. */
        CHECK,
        /** A required field missing or unreadable: shown with its raw cells, never guessed, never imported unless fixed. */
        UNREAD,
        /** A total, round-off, freight, tax or repeated heading row: left out. */
        SKIPPED_TOTAL,
        /** Already in Munim (same name, or a customer's mobile): left out, as today. */
        DUPLICATE
    }

    /**
     * A Munim record a row matched.
     *
     * @param id    the record's id (in the signed-in firm only)
     * @param name  its name, as Munim has it
     * @param score 0..1 (1 for an exact key match)
     */
    public record Match(long id, String name, double score) {}
}
