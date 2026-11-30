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
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Orders as a speech service hears a trader (30 Nov 2026, from a real recording), on the live voice
 * socket: "Parle-G hata do" heard "Pale ji hata do", which the parsing model answers with nothing,
 * and "Maggi ki quantity teen karo" heard "Meggy quantity teen crore". The remove falls back to the
 * rule parser's match; an add the model found nothing in stays empty; the quantity change finds
 * Maggi and sets 3.
 */
class MisheardOrdersTest extends R2TestBase {

    @Autowired private SarvamLlmParserService llmBean;

    private List<JsonNode> sayAndPause(String words) throws Exception {
        Browser b = connect("misheard");
        Upstream u = attachUpstream(b);
        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");
        u.transcript(words);
        fromBrowser(b, "{\"type\":\"flush\"}");
        waitFor(b, "result", 6000);
        return b.ofType("result");
    }

    /** With the parsing model answering "[]" (it found no item). */
    private <T> T withEmptyLlm(Callable<T> run) throws Exception {
        String url = fakeChatEndpoint(req -> "[]", new ArrayList<>());
        SarvamLlmParserService target = AopTestUtils.getUltimateTargetObject(llmBean);
        Object oldKey = ReflectionTestUtils.getField(target, "apiKey");
        Object oldUrl = ReflectionTestUtils.getField(target, "apiUrl");
        try {
            ReflectionTestUtils.setField(target, "apiKey", "misheard-test-key");
            ReflectionTestUtils.setField(target, "apiUrl", url);
            return run.call();
        } finally {
            ReflectionTestUtils.setField(target, "apiKey", oldKey);
            ReflectionTestUtils.setField(target, "apiUrl", oldUrl);
        }
    }

    @Test
    void aRemoveTheModelFoundNothingIn_usesTheRuleParsersMatch() throws Exception {
        product(firmA, "Parle-G", new BigDecimal("50"), 100);
        List<JsonNode> r = withEmptyLlm(() -> sayAndPause("Pale ji hata do."));
        assertThat(r).isNotEmpty();
        JsonNode p = r.get(0).path("products").path(0);
        assertThat(p.path("action").asString()).isEqualTo("REMOVE");
        assertThat(p.path("matchedName").asString()).isEqualTo("Parle-G");
        assertThat(p.path("matched").asBoolean()).isTrue();
    }

    @Test
    void anAddTheModelFoundNothingIn_staysEmpty() throws Exception {
        product(firmA, "Maggi Noodles", new BigDecimal("1450"), 100);
        List<JsonNode> r = withEmptyLlm(() -> sayAndPause("Maggi do carton."));
        assertThat(r).isNotEmpty();
        for (JsonNode p : r.get(0).path("products")) {
            assertThat(p.path("matched").asBoolean()).as(p.toString()).isFalse();
        }
    }

    @Test
    void aQuantityChangeEndingInCrore_setsTheQuantityOfTheProductItSoundsLike() throws Exception {
        product(firmA, "Maggi Noodles", new BigDecimal("1450"), 100);
        product(firmA, "Tata Namak", new BigDecimal("25"), 100);
        List<JsonNode> r = sayAndPause("Meggy quantity teen crore.");
        assertThat(r).isNotEmpty();
        JsonNode p = r.get(0).path("products").path(0);
        assertThat(p.path("action").asString()).isEqualTo("EDIT_QTY");
        assertThat(p.path("matchedName").asString()).isEqualTo("Maggi Noodles");
        assertThat(p.path("quantity").decimalValue()).isEqualByComparingTo("3");
    }
}
