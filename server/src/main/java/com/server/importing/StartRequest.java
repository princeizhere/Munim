package com.server.importing;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The body of {@code POST /api/v1/imports/{uploadId}/start}: what the owner changed in the rows.
 * The import runs through ImportJobs (201 with the result, or 202 with the job).
 *
 * @param table        no longer used (the old column choices, {@link MappingChoice}); still taken
 * @param headerRow    no longer used; still taken
 * @param mapping      no longer used; still taken
 * @param excludedRows {@link ImportRow#row()}s the owner left out
 * @param fixedRows    unread rows the owner fixed
 * @param alsoDues     CUSTOMERS only: also add each balance as an opening due (DUES), owner 3 Nov 2026
 * @param duplicates   PRODUCTS only: what happens to a row already in Munim, UPDATE (the default:
 *                     its qty added to stock, its prices set) or SKIP (left as it is); owner 3 Nov 2026
 * @param rowActions   PRODUCTS only: a row's own UPDATE or SKIP ({@link ImportRow#row()} → action),
 *                     over {@code duplicates}
 * @param godown       PRODUCTS only: the godown picked in the review for all rows ("Godown for all
 *                     rows"), over the file's own godowns; null: a row's godown from the file, else
 *                     the firm's main godown. Owner, 3 Nov 2026
 * @param rowGodowns   PRODUCTS only: a row's own godown picked in the review ({@link ImportRow#row()}
 *                     → godown name), over {@code godown} and the file's. Owner, 3 Nov 2026
 * @param pickedGodowns PRODUCTS only: the rows whose godown the owner picked themselves (in
 *                     {@code rowGodowns} too, which also holds the rest as shown), so a Tally
 *                     master's own allocations are kept for every other row; null: an older app
 *                     that doesn't say
 * @param company      PRODUCTS only: the company picked in the review for all rows, over the file's;
 *                     a row the owner filled in keeps its own. Owner, 3 Nov 2026
 * @param category     PRODUCTS only: the category for all rows, as {@code company}
 * @param detailsOnly  PRODUCTS only: the Products page's import (owner, 8 Nov 2026): product details
 *                     and prices only. A row's qty and godown are never read or saved, a new product
 *                     starts at 0 stock and one already in Munim gets no stock added. Left out (false):
 *                     with stock, as the Inventory page imports
 */
public record StartRequest(Integer table, Integer headerRow, List<MappingChoice.Pick> mapping,
                           List<Integer> excludedRows, List<FixedRow> fixedRows, boolean alsoDues,
                           DuplicateAction duplicates, Map<Integer, DuplicateAction> rowActions, String godown,
                           Map<Integer, String> rowGodowns, String company, String category,
                           List<Integer> pickedGodowns, Boolean detailsOnly) {

    /** What a product row already in Munim does. */
    public enum DuplicateAction { UPDATE, SKIP }

    public StartRequest {
        mapping = mapping == null ? List.of() : List.copyOf(mapping);
        excludedRows = excludedRows == null ? List.of() : List.copyOf(excludedRows);
        fixedRows = fixedRows == null ? List.of() : List.copyOf(fixedRows);
        duplicates = duplicates == null ? DuplicateAction.UPDATE : duplicates;
        rowActions = rowActions == null ? Map.of() : new HashMap<>(rowActions);
        rowActions.values().removeIf(java.util.Objects::isNull);
        rowActions = Map.copyOf(rowActions);
        godown = godown == null || godown.isBlank() ? null : godown.trim();
        Map<Integer, String> picked = new HashMap<>();
        if (rowGodowns != null) {
            rowGodowns.forEach((row, name) -> {
                if (row != null && name != null && !name.isBlank()) picked.put(row, name.trim());
            });
        }
        rowGodowns = Map.copyOf(picked);
        company = company == null || company.isBlank() ? null : company.trim();
        category = category == null || category.isBlank() ? null : category.trim();
        pickedGodowns = pickedGodowns == null ? null
                : pickedGodowns.stream().filter(java.util.Objects::nonNull).distinct().toList();
        detailsOnly = Boolean.TRUE.equals(detailsOnly);
    }

    public StartRequest(Integer table, Integer headerRow, List<MappingChoice.Pick> mapping,
                        List<Integer> excludedRows, List<FixedRow> fixedRows, boolean alsoDues) {
        this(table, headerRow, mapping, excludedRows, fixedRows, alsoDues, null, null, null, null, null, null, null, null);
    }

    /** The Products page's import: details and prices only, never stock or godowns. */
    public boolean noStock() {
        return Boolean.TRUE.equals(detailsOnly);
    }

    /** What row {@code row}, already in Munim, does. */
    public DuplicateAction actionFor(int row) {
        return rowActions.getOrDefault(row, duplicates);
    }

    /** The godown row {@code row} goes into: its own pick, else the one for all rows; null = the file's. */
    public String godownFor(int row) {
        return rowGodowns.getOrDefault(row, godown);
    }

    /**
     * The owner picked row {@code row}'s godown (its own, or the one for all rows), not just left the
     * file's as shown; null: an older app that doesn't say. A godown for all rows is always a pick,
     * from an older app too (it sends one only when the owner chose it).
     */
    public Boolean godownPicked(int row) {
        if (godown != null) return true;
        if (pickedGodowns == null) return null;
        return pickedGodowns.contains(row);
    }
}
