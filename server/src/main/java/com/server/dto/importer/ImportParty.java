package com.server.dto.importer;

import java.math.BigDecimal;

/**
 * A customer or supplier read from a Tally or Busy file.
 *
 * @param openingDue what they owe (a customer) or are owed (a supplier) on the day of the
 *                   export; 0 when nothing (an advance isn't carried over: Munim has none)
 * @param from       where in the file it came from ("Ledger 'Ram Traders'", "Row 12"), for messages
 */
public record ImportParty(
        String name,
        String phone,
        String city,
        String gstin,
        String notes,
        BigDecimal openingDue,
        String from) {
}
