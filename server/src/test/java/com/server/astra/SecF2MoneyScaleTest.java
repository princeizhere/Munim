package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * S-2 (security review 25 Oct): CreateBillRequest.paidAmount (line 22) is an unbounded BigDecimal.
 * BillService.create only checks its sign and size (lines 185-195), then computes
 * {@code totalAmount.subtract(paidAmount)} (line 196): with a paid amount like 1e-N the exact
 * result has N decimal places, and the "Select a customer to keep Rs <due> as due" message
 * (line 199) prints all of them.
 * <p>
 * Scaled down (never the 1e-100000000 of the report): 1e-100000 and 1e-1000000, each under a hard
 * timeout. Correct behaviour: the request is refused at validation (money has at most 2 decimals),
 * so no work or response grows with the exponent.
 */
class SecF2MoneyScaleTest extends R2TestBase {

    static void sec(String line) {
        System.out.println("[SEC S-2] " + line);
    }

    private record Outcome(int status, long ms, int bodyChars, String head) {}

    private Outcome send(String paid) throws Exception {
        String body = "{\"items\":[{\"customName\":\"x\",\"quantity\":1,\"unitPrice\":1}],\"paidAmount\":" + paid + "}";
        long t0 = System.nanoTime();
        MvcResult r = mvc.perform(as(cashier, firmA, post("/api/v1/bills")).content(body)).andReturn();
        long ms = (System.nanoTime() - t0) / 1_000_000;
        String s = r.getResponse().getContentAsString();
        return new Outcome(status(r), ms, s.length(), s.substring(0, Math.min(90, s.length())));
    }

    @Test
    void aTinyPaidAmountIsRefusedBeforeExactArithmetic() throws Exception {
        send("0"); // warm-up (same path, plain value)
        Outcome small = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> send("1e-100000"));
        Outcome big = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> send("1e-1000000"));

        sec("paidAmount 1e-100000  -> HTTP " + small.status() + " in " + small.ms() + " ms, response " + small.bodyChars()
                + " chars: " + small.head() + "...");
        sec("paidAmount 1e-1000000 -> HTTP " + big.status() + " in " + big.ms() + " ms, response " + big.bodyChars()
                + " chars: " + big.head() + "...");
        sec("growth x10 exponent: time x" + String.format("%.1f", big.ms() / (double) Math.max(1, small.ms()))
                + ", response x" + String.format("%.1f", big.bodyChars() / (double) Math.max(1, small.bodyChars())));
        sec("expected: refused at validation (400, short message), no growth with the exponent");

        assertSoftly(s -> {
            s.assertThat(big.status()).as("status for 1e-1000000").isEqualTo(400);
            s.assertThat(big.bodyChars()).as("response size for 1e-1000000 (the due was computed and printed)")
                    .isLessThan(2_000);
            s.assertThat(big.head()).as("refused before the due was computed").doesNotContain("Select a customer");
        });
    }
}
