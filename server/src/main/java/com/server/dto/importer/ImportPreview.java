package com.server.dto.importer;

import java.util.List;

/**
 * What a Tally or Busy file holds, read but not yet saved. {@code unsorted} are accounts the
 * file doesn't say are customers or suppliers (a Busy list with no group column): the page
 * they're imported on decides.
 *
 * @param source  "Tally XML", "Excel" or "CSV"
 * @param ignored records that aren't customers, suppliers, products or godowns (bank and
 *                expense ledgers, units, groups): counted, not imported
 */
public record ImportPreview(
        String source,
        String fileName,
        List<ImportParty> customers,
        List<ImportParty> suppliers,
        List<ImportParty> unsorted,
        List<ImportProduct> products,
        List<String> warehouses,
        List<ImportProblem> problems,
        int ignored) {
}
