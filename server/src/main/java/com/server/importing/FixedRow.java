package com.server.importing;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An unread row the owner fixed inline in the preview: the row, and the fields they typed, by
 * {@link TargetField#key()}, as text. The server reads them again with the field's test
 * ({@link RowInterpreter#fix}); it never trusts them as typed values.
 *
 * @param row    {@link ImportRow#row()}
 * @param values field key → text typed
 */
public record FixedRow(int row, Map<String, String> values) {

    public FixedRow {
        Map<String, String> typed = new LinkedHashMap<>();
        if (values != null) values.forEach((k, v) -> { if (k != null && v != null) typed.put(k, v); });
        values = Map.copyOf(typed);
    }
}
