package com.server.importing.rows;

import com.server.service.ImportValues;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The mapping's lenient reading (ImportValues: scores columns) and the rows' strict one (RowValues:
 * what is saved) read an amount alike: Indian grouping, ₹/Rs, brackets, lakh/L/k/thousand/crore,
 * Devanagari digits and Dr/Cr in English or Hindi give the same value and the same side, and the
 * mapping sees each as money. "cr" alone is always credit, never crore.
 */
class NumberReadingCrossCheckTest {

    @ParameterizedTest(name = "{0} → {1} {2}")
    @CsvSource(delimiter = '|', nullValues = "-", value = {
            "1,25,000.50|125000.50|-",
            "125,000|125000|-",
            "₹ 1,234|1234|-",
            "Rs. 1,234/-|1234|-",
            "(1,234.00)|-1234|-",
            "-1,23,456.50|-123456.50|-",
            "1.5 lakh|150000|-",
            "2 lakhs|200000|-",
            "1.2 lac|120000|-",
            "1.5 L|150000|-",
            "5k|5000|-",
            "2 thousand|2000|-",
            "2 crore|20000000|-",
            "१२,५००|12500|-",
            "१.५ lakh|150000|-",
            "१२००Dr|1200|true",
            "12,500 Dr|12500|true",
            "850 Cr|850|false",
            "Dr 400|400|true",
            "12,500 नामे|12500|true",
            "850 जमा|850|false",
            "१,२५० नामे|1250|true",
    })
    void bothReadAnAmountAlike(String cell, BigDecimal value, Boolean debit) {
        ImportValues.Amount lenient = ImportValues.amount(cell);
        RowValues.Amount strict = RowValues.amount(cell);
        assertThat(lenient).as("ImportValues reads %s", cell).isNotNull();
        assertThat(strict).as("RowValues reads %s", cell).isNotNull();
        assertThat(lenient.value()).as("ImportValues %s", cell).isEqualByComparingTo(value);
        assertThat(strict.value()).as("RowValues %s", cell).isEqualByComparingTo(value);
        assertThat(lenient.debit()).as("ImportValues side of %s", cell).isEqualTo(debit);
        assertThat(strict.debit()).as("RowValues side of %s", cell).isEqualTo(debit);
    }

    @ParameterizedTest(name = "{0} is money")
    @CsvSource(delimiter = '|', value = {
            "1,25,000.50", "₹ 1,234", "1.5 lakh", "5k", "2 thousand", "2 crore", "१२,५००", "१.५ lakh",
            "12,500 Dr", "850 Cr", "12,500 नामे", "850 जमा",
    })
    void theMappingSeesThemAsMoney(String cell) {
        assertThat(ImportValues.isMoney(cell)).isTrue();
        assertThat(RowValues.amount(cell)).isNotNull();
    }
}
