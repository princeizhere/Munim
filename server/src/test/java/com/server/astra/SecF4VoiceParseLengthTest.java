package com.server.astra;

import com.server.service.CommandParserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * S-4 (security review 25 Oct): VoiceCommandRequest.text (lines 7-9) has no size limit and
 * VoiceController.parseCommand (lines 25-31) hands it to CommandParserService. splitVariants
 * (line 142) runs VARIANT_PATTERN (line 124-125, {@code (\d+(?:\.\d+)?)\s*(?:wala|wali|wale)...})
 * with find(): on a run of n digits and no "wala", every start position scans the rest of the run
 * and backtracks, so the time grows with n squared.
 * <p>
 * Scaled down (never 100,000 digits): the request at 2,000 vs 10,000 digits, and the regex step
 * alone (splitVariants, by reflection) at 2,000 vs 20,000 digits, each under a hard timeout.
 * Correct behaviour: an over-long command is refused (4xx) quickly, or parsing stays linear and fast.
 */
class SecF4VoiceParseLengthTest extends R2TestBase {

    @Autowired private CommandParserService parserBean;

    static void sec(String line) {
        System.out.println("[SEC S-4] " + line);
    }

    private record Outcome(int status, long ms) {}

    private Outcome parse(int digits) throws Exception {
        long t0 = System.nanoTime();
        MvcResult r = call(cashier, firmA, post("/api/v1/voice/parse-command"), Map.of("text", "1".repeat(digits)));
        return new Outcome(status(r), (System.nanoTime() - t0) / 1_000_000);
    }

    private long splitVariantsMs(int digits) throws Exception {
        CommandParserService target = AopTestUtils.getUltimateTargetObject(parserBean);
        Method m = CommandParserService.class.getDeclaredMethod("splitVariants", String.class);
        m.setAccessible(true);
        String text = "1".repeat(digits);
        long t0 = System.nanoTime();
        m.invoke(target, text);
        return (System.nanoTime() - t0) / 1_000_000;
    }

    @Test
    void anOverlongDigitRunIsRefusedOrParsedInLinearTime() throws Exception {
        product(firmA, "Maggi Masala", 12, 10);
        parse(200);           // warm-up
        splitVariantsMs(500); // warm-up

        long r2k = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> splitVariantsMs(2_000));
        long r20k = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> splitVariantsMs(20_000));
        Outcome h2k = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> parse(2_000));
        Outcome h10k = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> parse(10_000));

        sec("actor = cashier of firm A (BILLING_CREATE); text = a run of '1' digits, no 'wala'");
        sec("splitVariants regex alone: 2,000 digits " + r2k + " ms, 20,000 digits " + r20k + " ms (x"
                + String.format("%.0f", r20k / (double) Math.max(1, r2k)) + " for x10 input; linear would be ~x10)");
        sec("POST /api/v1/voice/parse-command: 2,000 digits HTTP " + h2k.status() + " in " + h2k.ms()
                + " ms; 10,000 digits HTTP " + h10k.status() + " in " + h10k.ms() + " ms (x"
                + String.format("%.0f", h10k.ms() / (double) Math.max(1, h2k.ms())) + " for x5 input)");
        sec("expected: the 10,000-digit command refused (4xx) quickly, or parsed in well under 1 s");

        assertSoftly(s -> s.assertThat(h10k.status() >= 400 || h10k.ms() < 1_000)
                .as("10,000-digit command refused or parsed fast (HTTP " + h10k.status() + ", " + h10k.ms() + " ms)")
                .isTrue());
    }
}
