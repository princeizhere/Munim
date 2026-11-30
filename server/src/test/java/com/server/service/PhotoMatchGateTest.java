package com.server.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The bill-photo matcher's gate (CommandParserService#photoMatchScore): a photo line keeps the
 * product it was matched to only when that product's name has enough of the line's. The pairs are
 * the speed scan's photo lines (30 Oct 2026) and products like a wholesale catalogue's.
 */
class PhotoMatchGateTest {

    private static boolean kept(String read, String product) {
        return CommandParserService.photoMatchKept(read, product);
    }

    @Test
    void theLinesOwnProduct_isKept() {
        assertThat(kept("Toor Dal 30 kg bag", "Toor Dal 30kg")).isTrue();
        assertThat(kept("Rajdhani Kabuli Chana 30 kg bag", "Rajdhani Kabuli Chana 30kg")).isTrue();
        assertThat(kept("Dhara Soyabean Oil 1 L pouch x 10", "Dhara Soyabean Oil 1L")).isTrue();
        assertThat(kept("Makhana Nutraj", "Nutraj Makhana 100g")).isTrue();
        assertThat(kept("Shakti Bhog Chakki Atta 25 kg", "Shaktibhog Atta 25kg")).isTrue();
        assertThat(kept("Red Label Gold 500 g", "Brooke Bond Red Label 500g")).isTrue();
        assertThat(kept("Cycle Camphor pack of 6", "Cycle Pure Camphor")).isTrue();
        assertThat(kept("Haldi Powder Loose", "Everest Haldi Powder 100g")).isTrue();
        assertThat(kept("Tata Slat", "Tata Salt")).as("a misspelt word").isTrue();
        assertThat(kept("Parle G", "Parle-G Biscuit 100g")).isTrue();
        assertThat(kept("cheeni 50 kg", "Chini (Sugar) 50kg")).as("spelt loosely").isTrue();
    }

    @Test
    void aProductSharingAWordOrTwo_isDropped() {
        assertThat(kept("Moong Dal Chilka", "Toor Dal 30kg")).isFalse();
        assertThat(kept("Kesar Badam Kulfi", "Badam Giri 250g")).isFalse();
        assertThat(kept("Basmati Chawal Premium", "India Gate Basmati Rice")).isFalse();
        assertThat(kept("Clinic Plus Body Lotion 100 ml", "Clinic Plus Shampoo")).isFalse();
        assertThat(kept("Sarson Tel Kachi", "Fortune Kachi Ghani Mustard Oil")).isFalse();
        assertThat(kept("Haldi Powder Loose", "Toor Dal 30kg")).isFalse();
    }

    @Test
    void nothingToCompare_scoresZero() {
        assertThat(CommandParserService.photoMatchScore(null, "Maggi")).isZero();
        assertThat(CommandParserService.photoMatchScore("—", "Maggi")).isZero();
    }

    /**
     * Live, 3 Nov 2026: a Plasto invoice's six fittings were all matched to the one product the firm
     * had, "PLASTO PVC ELBOW 110MM", and saved into its stock. A different item word or a different
     * size is another product: no match, never a near one.
     */
    @Test
    void anotherItemOrSize_isNeverTheSameProduct() {
        String elbow = "PLASTO PVC ELBOW 110MM";
        for (String other : List.of("PLASTO PVC TEE 110MM", "PLASTO SWR NANHI TRAP 110X75MM", "PLASTO PVC ELBOW 75MM",
                "PLASTO SWR COUPLER 110MM", "PLASTO SWR PLAIN TEE 110MM", "PLASTO SWR PLAIN TEE 75MM", "PLASTO PVC COUPLER 63MM",
                "PLASTO SWR PIPE 110MM (ISI)", "PLASTO PVC PIPE (4KG) 75MM")) {
            assertThat(kept(other, elbow)).as(other).isFalse();
        }
        assertThat(kept("PLASTO SWR PIPE 110MM (ISI)", "PLASTO SWR PIPE 75MM (ISI)")).as("another size").isFalse();
        assertThat(kept("PLASTO PVC PIPE (4KG) 75MM", "PLASTO PVC PIPE (6KG) 75MM")).as("another class").isFalse();
        assertThat(kept("PLASTO SWR PIPE 110MM (ISI)", "PLASTO SWR PIPE 110MM")).as("ISI or not").isFalse();
        assertThat(kept("PLASTO SWR NANHI TRAP 110X75MM", "PLASTO SWR NANHI TRAP 110X63MM")).isFalse();
        assertThat(kept("Amul Butter 500g", "Amul Ghee 500g")).isFalse();

        assertThat(kept("PLASTO PVC ELBOW 110MM", elbow)).as("the same").isTrue();
        assertThat(kept("Plasto PVC Elbow 110 mm", elbow)).as("the size written apart").isTrue();
        assertThat(kept("PLASTO PVC ELBOW 110MM 50 PC", elbow)).as("a count on the line").isTrue();
        assertThat(kept("PVC ELBOW 110MM", elbow)).as("no brand on the line").isTrue();
        assertThat(kept("PLASTO PVC PIPE (4KG) (SMART 2340) 110MM", "PLASTO PVC PIPE (4KG) 110MM")).isTrue();
    }

    @Test
    void aCodeInAName_isNoSize() {
        // CI, 22 Nov 2026 (ScanServerBugsTest failed now and then): a token of digits then letters that
        // aren't a unit ("1234abcd", a test's run id; "2340A", a catalogue code) was read as a size, so
        // "Toor Dal 30 kg bag" lost "Toor Dal 30kg 1234abcd": two sizes that differ. Only a real unit is a size.
        assertThat(kept("Toor Dal 30 kg bag", "Toor Dal 30kg 1234abcd 7")).isTrue();
        assertThat(kept("Toor Dal 30 kg bag", "Toor Dal 30kg 2340A")).isTrue();
        assertThat(kept("PLASTO PVC PIPE 2340A 110MM", "PLASTO PVC PIPE 110MM")).isTrue();
        // Real sizes still tell items apart, in any spelling of their unit.
        assertThat(kept("Toor Dal 30 kg bag", "Toor Dal 25kg 1234abcd")).isFalse();
        assertThat(kept("Toor Dal 500 gm", "Toor Dal 1kg")).isFalse();
        assertThat(kept("PLASTO PVC TEE 110X75MM", "PLASTO PVC TEE 110X63MM")).isFalse();
    }
}
