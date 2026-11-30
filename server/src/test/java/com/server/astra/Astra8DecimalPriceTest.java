package com.server.astra;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.service.CommandParserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AS-8: CommandParserService.parseCommand strips [,.!?] (line 216) before extractPrice runs, so
 * "10.50" becomes "1050". This is the regex path used by REST /api/v1/voice/parse-command and
 * by the voice socket when the LLM fails (VoiceStreamHandler.parseWithLlmFallback).
 * <p>
 * Correct behaviour: "Maggi 10.50 rupaye 2" is 2 x the Rs 10.50 Maggi.
 */
class Astra8DecimalPriceTest extends AstraTestBase {

    @Autowired private CommandParserService parser;

    @Test
    void aDecimalPriceIsReadAsADecimal() throws Exception {
        long cheap = product(firmA, "Maggi Masala", new BigDecimal("10.50"), 50);
        long dear = product(firmA, "Maggi Atta", new BigDecimal("14.00"), 50);

        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives("Maggi 10.50 rupaye 2", null, firmA.getId());
        assertThat(rs).hasSize(1);
        VoiceCommandResponse r = rs.get(0);
        MvcResult rest = call(owner, firmA, post("/api/v1/voice/parse-command"), Map.of("text", "Maggi 10.50 rupaye 2"));
        assertStatus(rest, 200);
        var viaRest = body(rest).get(0);

        log("AS-8", "catalogue: Maggi Masala Rs 10.50 (id " + cheap + "), Maggi Atta Rs 14.00 (id " + dear + ")");
        log("AS-8", "parser(\"Maggi 10.50 rupaye 2\") -> " + Astra9WholesaleQuantityTest.show(r));
        log("AS-8", "REST /voice/parse-command -> quantity=" + viaRest.path("quantity") + " price=" + viaRest.path("price")
                + " product=" + viaRest.path("matchedName") + " (id " + viaRest.path("productId") + ")");

        assertThat(r.getPrice()).as("price heard").isEqualByComparingTo("10.50");
        assertThat(r.getQuantity()).as("quantity").isEqualByComparingTo("2");
        assertThat(r.getProductId()).as("variant chosen by price (the Rs 10.50 one)").isEqualTo(cheap);
    }
}
