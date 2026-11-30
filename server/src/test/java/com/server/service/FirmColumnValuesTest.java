package com.server.service;

import com.server.dto.columns.ColumnDef;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A value read from a bill or a file, as the firm's own column keeps it ({@link FirmColumnsService#normalize}).
 * Found reading real bills with the real AI (22 Nov 2026): "Aug-2027" on a bill's Exp column, and Tally's
 * "30-Sep-26", came back empty; "12.5%" in a Disc % column was dropped; "हाँ" wasn't a Yes.
 */
class FirmColumnValuesTest {

    private static ColumnDef col(String kind) {
        return new ColumnDef("c1", "Col", kind, "choice".equals(kind) ? List.of("A", "B") : null, false, null);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // As before.
            "2027-08-31|2027-08-31", "31/12/2026|2026-12-31", "31.12.2026|2026-12-31", "08/27|2027-08-31",
            "Exp 8-2027|2027-08-31", "31 Aug 2027|2027-08-31",
            // A month's name and the year, as packets print it: the month's last day.
            "Aug-2027|2027-08-31", "Aug 2027|2027-08-31", "AUG/27|2027-08-31", "August 2027|2027-08-31",
            "aug-27|2027-08-31", "Feb 2028|2028-02-29", "Exp: Sep-26|2026-09-30", "Sept 2026|2026-09-30",
            // A day too, in any capitals (Tally's "30-Sep-26").
            "30-Sep-26|2026-09-30", "30-SEP-2026|2026-09-30", "5 jan 27|2027-01-05", "05-Jan-2027|2027-01-05",
            // Two-digit years with dots.
            "31.12.26|2026-12-31",
    })
    void datesAsBillsWriteThem(String raw, String kept) {
        assertThat(FirmColumnsService.normalize(col("date"), raw)).isEqualTo(kept);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"N/A", "not a date", "13/27", "Augst 2027", "31-Foo-27", "2027"})
    void notADate_isDropped(String raw) {
        assertThat(FirmColumnsService.normalize(col("date"), raw)).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"12.5%|12.5", "12.5 %|12.5", "₹1,250|1250", "5|5", "60.40|60.4"})
    void numbers_aPercentSignToo(String raw, String kept) {
        assertThat(FirmColumnsService.normalize(col("number"), raw)).isEqualTo(kept);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"हाँ|yes", "हां|yes", "Haan|yes", "Y|yes", "नहीं|no", "nahi|no", "No|no"})
    void yesOrNo_inHindiToo(String raw, String kept) {
        assertThat(FirmColumnsService.normalize(col("yesno"), raw)).isEqualTo(kept);
    }

    /**
     * Found reading a real bill with Sarvam (22 Nov 2026): an empty Batch cell came back as "?", its
     * "can't read" mark, and was kept as the batch. A value that only says there's nothing is no value,
     * in any column.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"?", "??", " ? ", "-", "--", "—", "–", ".", "N/A", "n/a", "nil", "None", "null"})
    void aMarkForNothing_isNoValue(String raw) {
        for (String kind : List.of("text", "number", "date", "yesno", "choice")) {
            assertThat(FirmColumnsService.normalize(col(kind), raw)).as(kind + " " + raw).isNull();
        }
    }

    /** "NA" is nothing, except in a Yes/No column, where "na" is Hindi for no (as before). */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"NA", "na"})
    void na_isNothing_butNoInAYesNoColumn(String raw) {
        for (String kind : List.of("text", "number", "date", "choice")) {
            assertThat(FirmColumnsService.normalize(col(kind), raw)).as(kind + " " + raw).isNull();
        }
        assertThat(FirmColumnsService.normalize(col("yesno"), raw)).isEqualTo("no");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"B-?1|B-?1", "NA-12|NA-12", "-5|-5", "Nil Batch 4|Nil Batch 4"})
    void aRealValueWithSuchCharacters_isKept(String raw, String kept) {
        String kind = raw.equals("-5") ? "number" : "text";
        assertThat(FirmColumnsService.normalize(col(kind), raw)).isEqualTo(kept);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"maybe", "-", "हो सकता है"})
    void notYesOrNo_isDropped(String raw) {
        assertThat(FirmColumnsService.normalize(col("yesno"), raw)).isNull();
    }
}
