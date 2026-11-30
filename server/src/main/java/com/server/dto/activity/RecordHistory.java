package com.server.dto.activity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Who did what to one product, customer, supplier or staff member, shown on the record itself:
 * "Added by Lakshya · 12 Oct 2026 · from a Tally XML import", "Last changed by Imran · 26 Oct 2026",
 * and every change.
 */
@Data
@AllArgsConstructor
@Builder
public class RecordHistory {
    /** Null when nobody is on record as adding it (added before the log began, or imported before 27 Oct 2026). */
    private String addedByName;
    /** When it was added: from the log, or the record's own date when the log has no entry. */
    private String addedAt;
    /** For a record an import added, where it came from ("a Tally XML import"); otherwise null. */
    private String addedFrom;
    /** Who changed it last, and when (null if never changed). */
    private String changedByName;
    private String changedAt;
    /** Everything done to it, oldest first. */
    private List<ActivityResponse> history;
}
