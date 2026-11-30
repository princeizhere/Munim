package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.AnswerSchema;
import com.server.ai.OpenAiClient;
import com.server.ai.OpenAiTextModel;
import com.server.ai.SarvamTextModel;
import com.server.ai.TextModel;
import com.server.ai.VisionModel;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.VisionRead;
import com.server.importing.read.UniversalFileReader;
import com.server.repository.AiReadRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Not a test: a big generated products CSV (as tests/e2e/c31 builds it) read by AI_PROVIDER's real
 * import model, nothing kept. Prints rows read, time, calls and 429s. Runs only with BIG_IMPORT_LIVE=1
 * and the dev env sourced; BIG_IMPORT_ROWS (1000), BIG_IMPORT_AT_ONCE (the provider's default),
 * BIG_IMPORT_PER_CALL (40).
 */
@EnabledIfEnvironmentVariable(named = "BIG_IMPORT_LIVE", matches = "1")
class BigImportLiveCheck {

    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

    @Test
    void read() throws Exception {
        String provider = System.getenv().getOrDefault("AI_PROVIDER", "sarvam");
        int n = Integer.parseInt(env("BIG_IMPORT_ROWS", "1000"));
        int perCall = Integer.parseInt(env("BIG_IMPORT_PER_CALL", "40"));
        boolean openai = "openai".equalsIgnoreCase(provider);
        int atOnce = Integer.parseInt(env("BIG_IMPORT_AT_ONCE", openai ? "12" : "6"));
        TextModel real = openai
                ? new OpenAiTextModel(new OpenAiClient(System.getenv("OPENAI_API_KEY"), "https://api.openai.com/v1", "none"),
                        env("OPENAI_CHAT_MODEL", "gpt-6-luna"), env("OPENAI_IMPORT_MODEL", "gpt-6-luna"), atOnce)
                : new SarvamTextModel(System.getenv("SARVAM_API_KEY"), "https://api.sarvam.ai/v1/chat/completions",
                        env("SARVAM_CHAT_MODEL", "sarvam-105b-conversations"), env("SARVAM_IMPORT_MODEL", "sarvam-105b-conversations"), atOnce);
        AtomicInteger calls = new AtomicInteger(), busy = new AtomicInteger(), failed = new AtomicInteger();
        AtomicLong callMs = new AtomicLong();
        boolean drop = "1".equals(System.getenv("BIG_IMPORT_DROP"));
        java.util.concurrent.atomic.AtomicBoolean dropped = new java.util.concurrent.atomic.AtomicBoolean();
        TextModel text = new TextModel() {
            public String name() { return real.name(); }
            public String model() { return real.model(); }
            public boolean configured() { return real.configured(); }
            public String importModel() { return real.importModel(); }
            public int importCallsAtOnce() { return real.importCallsAtOnce(); }
            public String chat(String s, String u, int m, Duration t, AnswerSchema a) throws Exception { return real.chat(s, u, m, t, a); }
            public String importChat(String s, String u, int m, Duration t, AnswerSchema a) throws Exception {
                calls.incrementAndGet();
                long t0 = System.nanoTime();
                try {
                    String answer = real.importChat(s, u, m, t, a);
                    // BIG_IMPORT_DROP=1: the first answer for the chunk with row 0081 loses its last row, as a short answer would.
                    if (drop && u.contains("Imported 0081 ") && u.contains("Imported 0120 ") && dropped.compareAndSet(false, true)) {
                        var root = (tools.jackson.databind.node.ObjectNode) JSON.readTree(answer);
                        var rows = (tools.jackson.databind.node.ArrayNode) root.get("rows");
                        rows.remove(rows.size() - 1);
                        System.out.println("BIG dropped one row from an answer (" + rows.size() + " left)");
                        return JSON.writeValueAsString(root);
                    }
                    return answer;
                } catch (Exception e) {
                    if (e.getMessage() != null && e.getMessage().endsWith("returned 429")) busy.incrementAndGet();
                    else failed.incrementAndGet();
                    throw e;
                } finally {
                    callMs.addAndGet((System.nanoTime() - t0) / 1_000_000);
                }
            }
        };
        AiReadRepository reads = mock(AiReadRepository.class);
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenReturn(Optional.empty());
        AiUsage usage = mock(AiUsage.class);
        when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        VisionDocuments docs = new VisionDocuments(mock(VisionModel.class), reads, usage, 12000, 5, text, perCall, 8, 8000, 5000);

        String tag = "r" + (System.currentTimeMillis() % 100000);
        StringBuilder csv = new StringBuilder("name,company,unit,price,costPrice,barcode\n");
        for (int i = 1; i <= n; i++) {
            csv.append("C31 Imported ").append(String.format("%04d", i)).append(' ').append(tag).append(",Acme ").append(i % 40)
                    .append(",PC,").append(20 + (i % 30)).append(',').append(15 + (i % 20)).append(",\n");
        }
        RawDocument doc = new UniversalFileReader().read(csv.toString().getBytes(StandardCharsets.UTF_8), "products-" + n + ".csv", null);
        long t0 = System.nanoTime();
        VisionRead r;
        try {
            r = docs.readText(doc, ImportTarget.PRODUCTS, 1L);
        } catch (RuntimeException e) {
            System.out.println("BIG " + provider + " FAILED after " + (System.nanoTime() - t0) / 1_000_000 + " ms, calls=" + calls
                    + " 429s=" + busy + " other failures=" + failed + ": " + e);
            return;
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        java.util.Set<String> names = new java.util.HashSet<>();
        for (var row : r.table().cells()) if (!row.isEmpty() && row.get(0) != null) names.add(row.get(0).trim());
        java.util.List<String> lost = new java.util.ArrayList<>();
        for (int i = 1; i <= n; i++) {
            String name = "C31 Imported " + String.format("%04d", i) + " " + tag;
            if (!names.contains(name)) lost.add(String.format("%04d", i));
        }
        java.util.Set<String> expected = new java.util.HashSet<>();
        for (int i = 1; i <= n; i++) expected.add("C31 Imported " + String.format("%04d", i) + " " + tag);
        java.util.List<String> extra = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (var row : r.table().cells()) {
            String name = row.isEmpty() || row.get(0) == null ? "" : row.get(0).trim();
            if (!expected.contains(name) || !seen.add(name)) extra.add(name);
        }
        System.out.println("BIG extra or repeated names: " + extra);
        System.out.println("BIG " + provider + " model=" + text.importModel() + " rows=" + n + " perCall=" + perCall + " atOnce=" + atOnce
                + ": read " + r.table().cells().size() + " rows in " + ms + " ms; calls=" + calls + " (avg "
                + (calls.get() == 0 ? 0 : callMs.get() / calls.get()) + " ms) 429s=" + busy + " other failures=" + failed
                + " checks=" + r.rowChecks().size() + " lost=" + lost + " notes=" + r.notes());
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
