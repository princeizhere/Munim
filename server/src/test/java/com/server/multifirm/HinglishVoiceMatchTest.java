package com.server.multifirm;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.repository.ProductRepository;
import com.server.service.CommandParserService;
import com.server.service.SarvamLlmParserService.ParsedItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Voice in Devanagari and Hinglish spellings against a catalogue in English letters (27 Oct 2026):
 * OpenAI transcribed "दो किलो आटा, एक मैगी और ढाई किलो चीनी।" and nothing matched. Now the text is
 * put in English letters first, and names are matched spelt loosely ("aata" is Atta, "cheeni"
 * Chini), before the looser steps that took "aata" for Tata Salt and "cheeni" for Cheese Slices.
 */
class HinglishVoiceMatchTest extends VerifyFixtures {

    @Autowired private CommandParserService parser;
    @Autowired private ProductRepository products;

    @BeforeEach
    void catalogue() throws Exception {
        product(firmA, "Aashirvaad Atta 10kg", 430, 100, null);
        product(firmA, "Maggi Noodles", 14, 100, null);
        product(firmA, "Chini (Sugar)", 45, 100, null);
        // Decoys: the similarity and 3-letter steps prefer these for "aata" and "cheeni".
        product(firmA, "Tata Salt 1kg", 28, 100, null);
        product(firmA, "Cheese Slices", 120, 100, null);
    }

    /** "Name × quantity" for each item, the name without the fixture's suffix. */
    private static List<String> items(List<VoiceCommandResponse> rs) {
        return rs.stream().map(r -> (r.isMatched() ? base(r.getMatchedName()) : "unmatched " + r.getProductName())
                + " x" + r.getQuantity().stripTrailingZeros().toPlainString()).toList();
    }

    private static String base(String name) {
        // "Chini (Sugar) 1a2b3c4d 3" -> "Chini (Sugar)"
        return name.replaceAll(" \\w{8} \\d+$", "");
    }

    private List<String> heard(String text) {
        return items(parser.parseCommandWithAlternatives(text, null, firmA.getId()));
    }

    @Test
    void openAisDevanagariOrder_matchesTheEnglishCatalogue() {
        assertThat(heard("दो किलो आटा, एक मैगी और ढाई किलो चीनी।"))
                .containsExactly("Aashirvaad Atta 10kg x2", "Maggi Noodles x1", "Chini (Sugar) x2.5");
    }

    @Test
    void theSameOrder_inEnglishLettersWithCommas_orDigits() {
        assertThat(heard("do kilo aata, ek maggi aur dhaai kilo cheeni."))
                .containsExactly("Aashirvaad Atta 10kg x2", "Maggi Noodles x1", "Chini (Sugar) x2.5");
        assertThat(heard("2 kilo aata, 1 Maggi aur 2.5 kilo cheeni"))
                .containsExactly("Aashirvaad Atta 10kg x2", "Maggi Noodles x1", "Chini (Sugar) x2.5");
    }

    @Test
    void spellingVariants_findTheRightProduct_notTheDecoys() {
        assertThat(heard("do kilo aata")).containsExactly("Aashirvaad Atta 10kg x2");
        assertThat(heard("dhai kilo chini")).containsExactly("Chini (Sugar) x2.5");
        assertThat(heard("dhaai kilo cheeni")).containsExactly("Chini (Sugar) x2.5");
        assertThat(heard("ek maggi")).containsExactly("Maggi Noodles x1");
        assertThat(heard("cheese")).as("the real word still finds it").containsExactly("Cheese Slices x1");
    }

    /**
     * A product is billed in its own unit (29 Oct 2026): "do bag aata" is 2 of Atta, whatever unit
     * Atta has. A unit said is never refused and never converted; only the number counts.
     */
    @Test
    void aSpokenUnit_givesTheQuantity_inTheProductsOwnUnit() {
        assertThat(heard("do bag aata")).containsExactly("Aashirvaad Atta 10kg x2");
        assertThat(heard("do packet aata")).containsExactly("Aashirvaad Atta 10kg x2");
        assertThat(heard("teen box maggi")).containsExactly("Maggi Noodles x3");
    }

    @Test
    void aCommaBeforeAPrice_staysOneItem() {
        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives("maggi, 14 wala", null, firmA.getId());
        assertThat(items(rs)).containsExactly("Maggi Noodles x1");
        assertThat(rs.get(0).getPrice()).isEqualByComparingTo("14");
    }

    @Test
    void theLlmsItems_inDevanagariOrHinglish_matchToo() {
        List<ParsedItem> said = List.of(item("चीनी", "2.5"), item("aata", "2"), item("Maggi", "1"));
        assertThat(items(parser.matchProducts(said, firmA.getId())))
                .containsExactly("Chini (Sugar) x2.5", "Aashirvaad Atta 10kg x2", "Maggi Noodles x1");
    }

    @Test
    void theLiveMatchWhileSpeaking_readsDevanagariToo() {
        assertThat(items(parser.interimMatch("दो किलो आटा", firmA.getId())).get(0)).startsWith("Aashirvaad Atta 10kg");
    }

    @Test
    void theLlmsShortlist_hasTheSpellingVariants() {
        List<String> names = products.findCandidateNamesForTranscript(firmA.getId(),
                "do kilo aata ek maggi aur dhaai kilo cheeni", 20).stream().map(HinglishVoiceMatchTest::base).toList();
        assertThat(names).contains("Aashirvaad Atta 10kg", "Maggi Noodles", "Chini (Sugar)").doesNotContain("Tata Salt 1kg");
    }

    private static ParsedItem item(String product, String quantity) {
        ParsedItem i = new ParsedItem();
        i.setProduct(product);
        i.setQuantity(new BigDecimal(quantity));
        return i;
    }
}
