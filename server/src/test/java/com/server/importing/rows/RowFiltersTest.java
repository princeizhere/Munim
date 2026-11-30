package com.server.importing.rows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The one row filter every reader uses (plan §4 Stage 4): each kind of row left out, and the products that look like one. */
class RowFiltersTest {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', value = {
            "Total|TOTAL", "TOTAL :|TOTAL", "Sub Total|TOTAL", "Sub-Total|TOTAL", "SUBTOTAL|TOTAL", "Grand Total|TOTAL",
            "Net Total|TOTAL", "Total Amount|TOTAL", "Net Amount|TOTAL", "Total (Rs.)|TOTAL", "Bill Total|TOTAL",
            "कुल|TOTAL", "योग|TOTAL", "कुल योग|TOTAL", "कुल जोड़|TOTAL", "टोटल|TOTAL",
            "Round Off|ROUND_OFF", "ROUND OFF (-)|ROUND_OFF", "Rounded Off|ROUND_OFF", "Less : Round Off|ROUND_OFF", "R/Off|ROUND_OFF",
            "Freight|CHARGE", "Freight Charges|CHARGE", "Cartage|CHARGE", "Carting Charges|CHARGE", "Hamali|CHARGE",
            "Hammali Chg|CHARGE", "Packing|CHARGE", "Packing & Forwarding|CHARGE", "Loading|CHARGE", "Loading & Unloading|CHARGE",
            "Transport|CHARGE", "भाड़ा|CHARGE",
            "CGST|TAX", "CGST @ 9%|TAX", "Output CGST 9%|TAX", "SGST @9 %|TAX", "IGST 18%|TAX", "Add: IGST|TAX", "GST|TAX",
            "Tax|TAX", "Taxes|TAX", "Cess|TAX",
            "Less Discount|DISCOUNT", "Less : Discount|DISCOUNT", "Discount|DISCOUNT", "Cash Discount 2%|DISCOUNT",
            "c/f|CARRIED", "C/F|CARRIED", "b/f|CARRIED", "B / F|CARRIED", "Balance c/f|CARRIED", "Carried Forward|CARRIED",
            "Brought Forward|CARRIED"})
    void eachKindOfRowIsKnown(String cell, RowFilters.Kind kind) {
        assertThat(RowFilters.kindOf(cell)).as(cell).isEqualTo(kind);
        assertThat(RowFilters.skip(List.of("", cell, "", "1,234.00"), 1, List.of())).as(cell).isEqualTo(kind);
    }

    /** The whole cell must be the word: these are products and parties, never left out. */
    @ParameterizedTest
    @ValueSource(strings = {"PACKING TAPE 2 INCH", "Total Care Toothpaste 100g", "Tax Free Rice", "Discount Pack Surf",
            "Freight Liner Toy", "PLASTO SWR NANHI TRAP 110X75MM", "Parle-G ₹10 (48 pc)", "Total Enterprises",
            "Gupta Transport Co", "Loading Ramp 6ft", "CGST Consultants", "कुल्फी मलाई", "Round Table 4 Seater"})
    void productsThatLookLikeOneAreKept(String name) {
        assertThat(RowFilters.kindOf(name)).as(name).isNull();
        assertThat(RowFilters.skip(List.of(name, "10", "45.00"), 0, List.of())).as(name).isNull();
    }

    @Test
    void aTotalOutsideTheNameColumnCountsOnlyWhenTheNameIsBlank() {
        // "" | "" | "Total" | "6,300.00": the total row of an invoice whose label sits under Rate.
        assertThat(RowFilters.skip(List.of("", "", "Total", "6,300.00"), 0, List.of())).isEqualTo(RowFilters.Kind.TOTAL);
        assertThat(RowFilters.skip(List.of("", "120", "", "CGST 9%", "567.00"), 0, List.of())).isEqualTo(RowFilters.Kind.TAX);
        // With a name, a word elsewhere is that item's (a unit, a group): the row is kept.
        assertThat(RowFilters.skip(List.of("Sugar", "Total", "40"), 0, List.of())).isNull();
    }

    @Test
    void blankRows() {
        assertThat(RowFilters.blank(List.of("", " ", " "))).isTrue();
        assertThat(RowFilters.blank(List.of("---", "", "...."))).isTrue();
        assertThat(RowFilters.blank(List.of())).isTrue();
        assertThat(RowFilters.blank(null)).isTrue();
        assertThat(RowFilters.blank(List.of("", "0"))).isFalse();
        assertThat(RowFilters.skip(List.of("", ""), 0, List.of("Name", "Qty"))).as("blank is not a skipped row").isNull();
    }

    @Test
    void theHeadingRowRepeatedOnANewPage() {
        List<String> headings = List.of("S.No", "Item Name", "Qty", "Rate", "Amount");
        assertThat(RowFilters.skip(List.of("S.No", "Item Name", "Qty", "Rate", "Amount"), 1, headings)).isEqualTo(RowFilters.Kind.HEADING);
        assertThat(RowFilters.skip(List.of("S. No.", "ITEM NAME", "QTY", "", ""), 1, headings)).isEqualTo(RowFilters.Kind.HEADING);
        // A two-row heading ("Opening" over "Qty") repeated as its lower row.
        assertThat(RowFilters.skip(List.of("", "Item", "Qty", "Value"), 1, List.of("", "Item", "Opening Qty", "Opening Value")))
                .isEqualTo(RowFilters.Kind.HEADING);
        // Only the name cell, and it is the name heading.
        assertThat(RowFilters.skip(Arrays.asList("", "Item Name", "", "", ""), 1, headings)).isEqualTo(RowFilters.Kind.HEADING);
        // Data rows are never headings.
        assertThat(RowFilters.skip(List.of("1", "Qty Meter", "5", "40.00", "200.00"), 1, headings)).isNull();
        assertThat(RowFilters.skip(List.of("1", "Sugar", "Qty", "40.00", "200.00"), 1, headings)).isNull();
        // No heading row (a vision read, or a file with none): nothing to repeat.
        assertThat(RowFilters.skip(List.of("Item Name", "Qty"), 0, List.of())).isNull();
    }

    @Test
    void wordsIgnoresNumbersAndMarks() {
        assertThat(RowFilters.words("CGST @ 9% :")).isEqualTo("cgst");
        assertThat(RowFilters.words("Round Off (-)0.67")).isEqualTo("round off");
        assertThat(RowFilters.words("Rs. 1,234/-")).isNull();
        assertThat(RowFilters.words("C / F")).isEqualTo("c/f");
        assertThat(RowFilters.words("x".repeat(200))).as("too long to be a label").isNull();
    }
}
