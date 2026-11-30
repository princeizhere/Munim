package com.server.astra;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.service.CommandParserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AS-9: CommandParserService.extractQuantity's standalone-number pattern takes 1-2 digits
 * (line 325) and only values up to 50 (line 330); anything else falls through to "return 1".
 * Regex/fallback path (REST parse-command; socket when the LLM fails).
 * <p>
 * Correct behaviour: "60 Maggi" is 60 units, "100 Maggi" is 100 units.
 */
class Astra9WholesaleQuantityTest extends AstraTestBase {

    @Autowired private CommandParserService parser;

    static String show(VoiceCommandResponse r) {
        return "matched=" + r.isMatched() + " product=" + r.getMatchedName() + " (id " + r.getProductId() + ")"
                + " quantity=" + r.getQuantity() + " price=" + r.getPrice() + " action=" + r.getAction();
    }

    private VoiceCommandResponse parse(String text) {
        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives(text, null, firmA.getId());
        assertThat(rs).hasSize(1);
        return rs.get(0);
    }

    @Test
    void wholesaleQuantitiesAbove50AreKept() throws Exception {
        product(firmA, "Maggi Masala", new BigDecimal("12"), 500);
        int wrong = 0;
        List<Map.Entry<String, Integer>> cases = List.of(Map.entry("50 Maggi", 50), Map.entry("51 Maggi", 51),
                Map.entry("60 Maggi", 60), Map.entry("100 Maggi", 100), Map.entry("Maggi 60", 60),
                Map.entry("saath Maggi", 60), Map.entry("sau Maggi", 100), Map.entry("120 Maggi", 120));
        for (var c : cases) {
            VoiceCommandResponse r = parse(c.getKey());
            boolean ok = r.isMatched() && r.getQuantity() != null && r.getQuantity().compareTo(BigDecimal.valueOf(c.getValue())) == 0;
            if (!ok) wrong++;
            log("AS-9", "\"" + c.getKey() + "\" -> " + show(r) + "  expected quantity " + c.getValue() + (ok ? "" : "  <-- WRONG"));
        }
        log("AS-9", wrong + " of " + cases.size() + " phrases got the wrong quantity");
        assertThat(parse("60 Maggi").getQuantity()).as("\"60 Maggi\"").isEqualByComparingTo("60");
        assertThat(parse("100 Maggi").getQuantity()).as("\"100 Maggi\"").isEqualByComparingTo("100");
    }
}
