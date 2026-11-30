package com.server.astra;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.service.CommandParserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AS-10: CommandParserService.normalizeHindiNumbers (line 449) replaces every whole word found
 * in HindiNumberMap, including "do" (= 2), so the imperative in "daal do" ("put it in")
 * becomes the standalone number 2, which extractQuantity then takes as the quantity.
 * <p>
 * Correct behaviour: "dairy milk daal do" (no quantity said) is 1 Dairy Milk.
 */
class Astra10DaalDoTest extends AstraTestBase {

    @Autowired private CommandParserService parser;

    private VoiceCommandResponse parse(String text) {
        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives(text, null, firmA.getId());
        assertThat(rs).hasSize(1);
        return rs.get(0);
    }

    @Test
    void daalDoWithoutAQuantityAddsOne() throws Exception {
        product(firmA, "Dairy Milk", new BigDecimal("40"), 50);
        VoiceCommandResponse r = parse("dairy milk daal do");
        log("AS-10", "\"dairy milk daal do\" -> " + Astra9WholesaleQuantityTest.show(r) + "  expected quantity 1");
        log("AS-10", "control \"dairy milk daal\" -> " + Astra9WholesaleQuantityTest.show(parse("dairy milk daal")));
        log("AS-10", "control \"dairy milk daalo\" -> " + Astra9WholesaleQuantityTest.show(parse("dairy milk daalo")));
        log("AS-10", "control \"do dairy milk daal do\" (2 meant) -> " + Astra9WholesaleQuantityTest.show(parse("do dairy milk daal do")));
        assertThat(r.isMatched()).isTrue();
        assertThat(r.getQuantity()).as("quantity for \"dairy milk daal do\"").isEqualByComparingTo("1");
    }
}
