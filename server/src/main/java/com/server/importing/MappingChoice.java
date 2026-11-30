package com.server.importing;

import java.util.List;

/**
 * The old column choices: the body of {@code POST /api/v1/imports/{uploadId}/preview}, and part of
 * {@link StartRequest}. No longer used since every file is read by the AI into a fixed table (9 Nov
 * 2026); still taken, and ignored, so an older client's request isn't refused.
 *
 * @param table     the table to use (index in {@link RawDocument#tables()}); null = as before
 * @param headerRow the heading row; -1 = none; null = as before
 * @param mapping   one entry per column the owner set; a column not listed keeps its mapping
 */
public record MappingChoice(Integer table, Integer headerRow, List<Pick> mapping) {

    public MappingChoice {
        mapping = mapping == null ? List.of() : List.copyOf(mapping);
    }

    /**
     * One column's choice.
     *
     * @param index the column (0-based)
     * @param field a {@link TargetField#key()} of the target, or null to ignore the column
     */
    public record Pick(int index, String field) {}
}
