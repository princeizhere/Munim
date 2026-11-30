package com.server.dto.columns;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * One column of a list page, as the firm set it (owner, 16 Nov 2026).
 *
 * @param key      a built-in column's own key (like {@code company}), or the firm's own column's
 *                 ({@code c1}, {@code c2}…). A new column of the firm's own is sent without one and gets it on save.
 * @param name     the name shown; empty on a built-in column keeps its own name
 * @param kind     the firm's own columns only: {@code text}, {@code number}, {@code date}, {@code yesno}
 *                 or {@code choice}; empty on a built-in column
 * @param choices  a {@code choice} column's choices
 * @param hidden   kept, but not shown in the table
 * @param builtIn  a built-in column's own name, as the website shows it, for the activity log only
 *
 * <p>Every bill or file read fills all of a page's own columns it has a value for (owner, 22 Nov 2026), so
 * the old "Take from each bill" switch is gone; a {@code fromBill} still in saved JSON is ignored.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ColumnDef(String key, String name, String kind, List<String> choices, Boolean hidden, String builtIn) {

    public boolean mine() {
        return kind != null && !kind.isBlank();
    }

    public boolean isHidden() {
        return Boolean.TRUE.equals(hidden);
    }

    /** The name shown: its own, else a built-in column's own name, else its key. */
    public String shown() {
        if (name != null && !name.isBlank()) return name;
        if (builtIn != null && !builtIn.isBlank()) return builtIn;
        return key;
    }
}
