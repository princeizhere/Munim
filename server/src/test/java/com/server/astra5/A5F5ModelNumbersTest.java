package com.server.astra5;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.service.CommandParserService;
import com.server.service.DuesPhotoReader;
import com.server.service.SarvamLlmParserService;
import com.server.util.Amounts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A5-5 (unconfirmed in the review): a model's answer (a spoken order, a bill photo's lines, a dues
 * page) is read with its own JSON mapper, without the bounds every request's amounts get
 * (JacksonConfig, Amounts#withinBounds). A number written as text, "1e-600000000" or
 * "1e600000000", reads as a tiny BigDecimal; then the quantity is rounded to 3 places (working
 * out 10 to the 600-millionth power) and printed in full in the item's message (600 million
 * digits). Whether a person can make a model answer that is not shown here; what the server does
 * with such an answer is.
 * <p>
 * Safe here: exponents of 100,000 to 400,000 (milliseconds, a few MB); larger ones are projected.
 * <p>
 * Correct behaviour: a model's number outside what a request may hold is not used (a quantity
 * reads as missing, so 1; a price or amount as none), so nothing rounds or prints it; the item's
 * message stays short.
 */
class A5F5ModelNumbersTest extends A5TestBase {

    @Autowired private CommandParserService parser;
    @Autowired private DuesPhotoReader duesReader;

    private static boolean bounded(BigDecimal v) {
        return v == null || Amounts.withinBounds(v);
    }

    @Test
    void a5_5_extremeNumbersInAModelAnswer_areNotUsed() throws Exception {
        boolean allBounded = true;
        double firstMs = 0;
        for (int n : new int[]{100_000, 200_000, 400_000}) {
            String answer = "[{\"product\":\"Maggi\",\"quantity\":\"1e-" + n + "\",\"price\":\"1e-" + n + "\"},"
                    + "{\"product\":\"Atta\",\"quantity\":\"1e" + (5 * n) + "\",\"price\":\"1e" + (5 * n) + "\"}]";
            long a0 = allocated();
            long t0 = System.nanoTime();
            List<SarvamLlmParserService.ParsedItem> items = SarvamLlmParserService.items(answer);
            List<VoiceCommandResponse> rs = parser.matchProducts(items, firmA.getId());
            double ms = (System.nanoTime() - t0) / 1e6;
            long alloc = allocated() - a0;
            if (firstMs == 0) firstMs = ms;
            int longest = rs.stream().mapToInt(r -> r.getMessage() == null ? 0 : r.getMessage().length()).max().orElse(0);
            for (VoiceCommandResponse r : rs) {
                allBounded &= bounded(r.getQuantity()) && bounded(r.getPrice()) && longest < 300;
            }
            log("A5-5", String.format("answer with quantity/price \"1e-%d\" and \"1e%d\" (%d chars): read in %.0f ms"
                            + " (x%.1f of the first), allocated %,d B; quantities %s, prices %s; longest message %,d chars",
                    n, 5 * n, answer.length(), ms, ms / firstMs, alloc,
                    rs.stream().map(r -> r.getQuantity() == null ? "null" : "scale " + r.getQuantity().scale()
                            + "/precision " + r.getQuantity().precision()).toList(),
                    rs.stream().map(r -> r.getPrice() == null ? "null" : "scale " + r.getPrice().scale()
                            + "/precision " + r.getPrice().precision()).toList(),
                    longest));
        }
        log("A5-5", "projected for \"1e-600000000\": rounding works out 10^599999997 (~250 MB, minutes of CPU);"
                + " for \"1e600000000\": a 600-million-character message");

        // A dues photo's amount, read the same way.
        long t0 = System.nanoTime();
        List<DuesPhotoReader.Line> lines = duesReader.parse("[{\"name\":\"Gupta\",\"amount\":\"1e-400000\",\"readable\":true}]");
        double ms = (System.nanoTime() - t0) / 1e6;
        log("A5-5", String.format("dues photo line with amount \"1e-400000\": amount %s, readable %s, %.0f ms",
                lines.get(0).amount(), lines.get(0).readable(), ms));
        allBounded &= bounded(lines.get(0).amount());

        assertThat(allBounded).as("every number taken from a model's answer is within a request's bounds").isTrue();
    }

    @Test
    void a5_5_ordinaryModelNumbers_stillRoundAsBefore() throws Exception {
        List<SarvamLlmParserService.ParsedItem> items = SarvamLlmParserService.items(
                "[{\"product\":\"Tel\",\"quantity\":1.23456,\"price\":\"45.678\"},{\"product\":\"Cheeni\",\"quantity\":\"2.5\",\"price\":40}]");
        List<VoiceCommandResponse> rs = parser.matchProducts(items, firmA.getId());
        assertThat(rs.get(0).getQuantity()).isEqualByComparingTo("1.235");
        assertThat(rs.get(0).getPrice()).isEqualByComparingTo("45.68");
        assertThat(rs.get(1).getQuantity()).isEqualByComparingTo("2.5");
        assertThat(rs.get(1).getPrice()).isEqualByComparingTo("40");
        List<DuesPhotoReader.Line> lines = duesReader.parse("[{\"name\":\"Gupta\",\"amount\":\"1,250.505\"}]");
        assertThat(lines.get(0).amount()).isEqualByComparingTo("1250.51");
    }
}
