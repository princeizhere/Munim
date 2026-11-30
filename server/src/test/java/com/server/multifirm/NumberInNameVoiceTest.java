package com.server.multifirm;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.service.CommandParserService;
import com.server.service.SarvamLlmParserService.ParsedItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A number in a product's name (31 Oct 2026, live): with "5 Star" (Rs 5) and "5 Star Rs 10" in the
 * catalogue, "Five star paanch wala 10." added one 5 Star, not ten. The model read the 10 as the
 * other product's "Rs 10" (the prompt now says a number after wala with no product after it is the
 * quantity); the regex parser, its fallback, took the 5 of "five star" for the quantity. Now a number
 * said as part of the matched product's name is neither its quantity nor its price.
 */
class NumberInNameVoiceTest extends VerifyFixtures {

    @Autowired private CommandParserService parser;

    @BeforeEach
    void catalogue() throws Exception {
        product(firmA, "5 Star", 5, 100, null);
        product(firmA, "5 Star Rs 10", 10, 100, null);
        product(firmA, "Maggi Noodles", 14, 100, null);
    }

    /** "Name x quantity @ price" for each item, the name without the fixture's suffix. */
    private static List<String> items(List<VoiceCommandResponse> rs) {
        return rs.stream().map(r -> (r.isMatched() ? base(r.getMatchedName()) : "unmatched " + r.getProductName())
                + " x" + r.getQuantity().stripTrailingZeros().toPlainString()
                + (r.getPrice() == null ? "" : " @ " + r.getPrice().stripTrailingZeros().toPlainString())).toList();
    }

    private static String base(String name) {
        // "5 Star Rs 10 1a2b3c4d 3" -> "5 Star Rs 10"
        return name.replaceAll(" \\w{8} \\d+$", "");
    }

    private List<String> heard(String text) {
        return items(parser.parseCommandWithAlternatives(text, null, firmA.getId()));
    }

    @Test
    void theLivePhrases() {
        assertThat(heard("Five star paanch wala 10.")).containsExactly("5 Star x10 @ 5");
        assertThat(heard("Five star 10 wala paanch.")).containsExactly("5 Star Rs 10 x5 @ 10");
        assertThat(heard("Five star paanch wala do.")).containsExactly("5 Star x2 @ 5");
    }

    @Test
    void hindiNumberWords() {
        assertThat(heard("five star paanch wala dus")).containsExactly("5 Star x10 @ 5");
        assertThat(heard("paanch rupaye wala five star das")).containsExactly("5 Star x10 @ 5");
        assertThat(heard("panch rupaye wale five star dus")).containsExactly("5 Star x10 @ 5");
        assertThat(heard("5 star ke paanch wale das")).containsExactly("5 Star x10 @ 5");
        assertThat(heard("das five star paanch wale")).containsExactly("5 Star x10 @ 5");
        assertThat(heard("five star das wala")).containsExactly("5 Star Rs 10 x1 @ 10");
        assertThat(heard("५ स्टार पाँच वाला १०")).as("in Devanagari").containsExactly("5 Star x10 @ 5");
    }

    @Test
    void englishWords() {
        assertThat(heard("five star five rupees ten")).containsExactly("5 Star x10 @ 5");
        assertThat(heard("ten five star of five rupees")).containsExactly("5 Star x10 @ 5");
        assertThat(heard("five star ten rupees five")).containsExactly("5 Star Rs 10 x5 @ 10");
    }

    @Test
    void theNameAlone_isOne_andANumberBeforeIt_theQuantity() {
        assertThat(heard("five star")).containsExactly("5 Star x1");
        assertThat(heard("do five star")).containsExactly("5 Star x2");
        assertThat(heard("five star paanch wala")).containsExactly("5 Star x1 @ 5");
    }

    @Test
    void theOtherWalaPatterns_readAsBefore() {
        assertThat(heard("five star paanch wala do das wala teen"))
                .containsExactly("5 Star x2 @ 5", "5 Star Rs 10 x3 @ 10");
        assertThat(heard("maggi chaudah wala do")).containsExactly("Maggi Noodles x2 @ 14");
        assertThat(heard("teen maggi chaudah wale")).containsExactly("Maggi Noodles x3 @ 14");
        assertThat(heard("five star paanch wala dus aur do maggi")).containsExactly("5 Star x10 @ 5", "Maggi Noodles x2");
    }

    @Test
    void aChange_neverTakesTheNamesNumber() {
        VoiceCommandResponse qty = parser.parseCommandWithAlternatives("five star ki quantity das karo", null, firmA.getId()).get(0);
        assertThat(qty.getAction()).isEqualTo("EDIT_QTY");
        assertThat(qty.getQuantity()).isEqualByComparingTo("10");
        VoiceCommandResponse noNumber = parser.parseCommandWithAlternatives("five star ka rate badlo", null, firmA.getId()).get(0);
        assertThat(noNumber.isMatched()).as("no new rate was said: the 5 is the name's").isFalse();
        assertThat(noNumber.getMessage()).isEqualTo("Say the new rate");
    }

    /** As the model now answers these: the spoken price picks the variant whichever name it gives. */
    @Test
    void theModelsAnswers_matchByPrice() {
        assertThat(items(parser.matchProducts(List.of(item("5 Star", "10", "5")), firmA.getId())))
                .containsExactly("5 Star x10 @ 5");
        assertThat(items(parser.matchProducts(List.of(item("5 Star", "5", "10")), firmA.getId())))
                .containsExactly("5 Star Rs 10 x5 @ 10");
    }

    private static ParsedItem item(String product, String quantity, String price) {
        ParsedItem i = new ParsedItem();
        i.setProduct(product);
        i.setQuantity(new BigDecimal(quantity));
        i.setPrice(new BigDecimal(price));
        return i;
    }
}
