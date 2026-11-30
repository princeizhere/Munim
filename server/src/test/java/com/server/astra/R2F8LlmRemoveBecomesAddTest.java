package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.service.SarvamLlmParserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R2-8: VoiceStreamHandler.parseWithLlmFallback (lines 507-517) passes any non-empty LLM answer to
 * CommandParserService.matchProducts, which hard-codes action "ADD" (lines 566-576). The LLM answer
 * has no action field (ParsedItem: product, quantity, price) and the prompt says "Every command is an
 * ADD operation". REMOVE is only detected by the regex parser, used when the LLM fails or returns [].
 * <p>
 * The LLM is faked (a local chat endpoint) answering "remove maggi" with the one item it names,
 * [{"product":"Maggi Masala","quantity":1,"price":null}], as the prompt's format asks. The speech
 * service is faked as in AS-11. Control: the same utterance with no LLM (regex fallback).
 * <p>
 * Correct behaviour: "remove maggi" gives a REMOVE of Maggi on both paths.
 */
class R2F8LlmRemoveBecomesAddTest extends R2TestBase {

    @Autowired private SarvamLlmParserService llmBean;

    private List<JsonNode> sayAndPause(String words) throws Exception {
        Browser b = connect("r2-8");
        Upstream u = attachUpstream(b);
        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");
        u.transcript(words);
        fromBrowser(b, "{\"type\":\"flush\"}");
        waitFor(b, "result", 6000);
        return b.ofType("result");
    }

    @Test
    void removeMaggiIsARemoveWhenTheLlmParsesIt() throws Exception {
        product(firmA, "Maggi Masala", new BigDecimal("12"), 100);

        // Control: no LLM key, so the regex parser runs.
        List<JsonNode> regex = sayAndPause("remove maggi");
        r2(8, "control (LLM off, regex fallback): \"remove maggi\" -> " + products(regex));

        List<String> seen = new ArrayList<>();
        String url = fakeChatEndpoint(req -> "[{\"product\":\"Maggi Masala\",\"quantity\":1,\"price\":null}]", seen);
        SarvamLlmParserService target = AopTestUtils.getUltimateTargetObject(llmBean);
        Object oldKey = ReflectionTestUtils.getField(target, "apiKey");
        Object oldUrl = ReflectionTestUtils.getField(target, "apiUrl");
        List<JsonNode> llm;
        try {
            ReflectionTestUtils.setField(target, "apiKey", "r2-test-key");
            ReflectionTestUtils.setField(target, "apiUrl", url);
            llm = sayAndPause("remove maggi");
        } finally {
            ReflectionTestUtils.setField(target, "apiKey", oldKey);
            ReflectionTestUtils.setField(target, "apiUrl", oldUrl);
        }
        String userMsg = seen.isEmpty() ? "(LLM not called)"
                : json.readTree(seen.get(0)).path("messages").path(1).path("content").asString();
        r2(8, "LLM path: the fake LLM was called " + seen.size() + "x with user text \"" + userMsg
                + "\" and answered [{product: Maggi Masala, quantity: 1, price: null}]");
        r2(8, "LLM path: \"remove maggi\" -> " + products(llm) + " | expected [u1:REMOVE Maggi Masala x1]");

        assertThat(regex).isNotEmpty();
        assertThat(regex.get(0).path("products").path(0).path("action").asString()).as("regex fallback action").isEqualTo("REMOVE");
        assertThat(llm).as("final result on the LLM path").isNotEmpty();
        assertThat(llm.get(0).path("products").path(0).path("action").asString())
                .as("action for \"remove maggi\" on the LLM-success path").isEqualTo("REMOVE");
    }
}
