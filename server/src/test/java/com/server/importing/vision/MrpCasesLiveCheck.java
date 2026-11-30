package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.OpenAiClient;
import com.server.ai.OpenAiTextModel;
import com.server.ai.OpenAiVisionModel;
import com.server.ai.SarvamTextModel;
import com.server.ai.TextModel;
import com.server.ai.VisionModel;
import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import com.server.importing.RawDocument;
import com.server.importing.VisionRead;
import com.server.importing.read.UniversalFileReader;
import com.server.importing.rows.LineRows;
import com.server.repository.AiReadRepository;
import com.server.service.BillImageParserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Not a test: a purchase line's MRP as AI_PROVIDER's real models read it today, on made bills covering
 * the MRP edge cases (imports/mrp-cases, expected MRP per line in expected.json). Each bill is read
 * twice through the PURCHASE_LINES target (Update Inventory's path): its text PDF (text read) and a
 * PNG of the same page (photo read), then LineRows. Nothing kept and no cache (ai_reads mocked
 * empty, so every read calls the model). Runs only with MRP_CASES_LIVE=1 and the dev env's AI keys;
 * writes one JSON line per read to MRP_CASES_OUT (default: the temp folder).
 */
@EnabledIfEnvironmentVariable(named = "MRP_CASES_LIVE", matches = "1")
class MrpCasesLiveCheck {

    @Test
    void read() throws Exception {
        String provider = System.getenv().getOrDefault("AI_PROVIDER", "sarvam");
        boolean openai = "openai".equalsIgnoreCase(provider);
        TextModel text = openai
                ? new OpenAiTextModel(new OpenAiClient(System.getenv("OPENAI_API_KEY"), "https://api.openai.com/v1", "none"),
                        env("OPENAI_CHAT_MODEL", "gpt-6-luna"), env("OPENAI_IMPORT_MODEL", "gpt-6-luna"), 12)
                : new SarvamTextModel(System.getenv("SARVAM_API_KEY"), "https://api.sarvam.ai/v1/chat/completions",
                        env("SARVAM_CHAT_MODEL", "sarvam-105b-conversations"), env("SARVAM_IMPORT_MODEL", "sarvam-105b-conversations"), 2);
        VisionModel vision;
        if (openai) {
            vision = new OpenAiVisionModel(new OpenAiClient(System.getenv("OPENAI_API_KEY"), "https://api.openai.com/v1", "none"),
                    env("OPENAI_VISION_MODEL", "gpt-6.1-terra"), env("OPENAI_VISION_REASONING_EFFORT", "low"), "high");
        } else {
            BillImageParserService s = new BillImageParserService();
            ReflectionTestUtils.setField(s, "apiKey", System.getenv("SARVAM_API_KEY"));
            ReflectionTestUtils.setField(s, "enabled", true);
            ReflectionTestUtils.setField(s, "apiUrl", env("SARVAM_VISION_URL", "https://api.sarvam.ai/v2/chat/completions"));
            ReflectionTestUtils.setField(s, "model", env("SARVAM_VISION_MODEL", "glm5.3-flash"));
            vision = s;
        }
        AiReadRepository reads = mock(AiReadRepository.class);
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenReturn(Optional.empty());
        AiUsage usage = mock(AiUsage.class);
        when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        VisionDocuments docs = new VisionDocuments(vision, reads, usage, 12000, 5, text, 40, 8, 8000, 5000);

        ObjectMapper json = new ObjectMapper();
        JsonNode expected = json.readTree(new ClassPathResource("imports/mrp-cases/expected.json").getContentAsByteArray());
        Path out = Path.of(env("MRP_CASES_OUT", Path.of(System.getProperty("java.io.tmpdir"), "mrp-cases-" + provider + ".jsonl").toString()));
        System.out.println("MRP provider=" + provider + " text model=" + text.importModel() + " vision=" + vision.setting() + " out=" + out);

        String only = env("MRP_CASES_ONLY", "");
        List<String[]> jobs = new ArrayList<>();
        for (JsonNode bill : expected.get("bills")) {
            for (String path : List.of("pdf", "photo")) {
                String file = bill.get(path).asText();
                if (!only.isBlank() && !only.contains(file)) continue;
                jobs.add(new String[]{bill.get("bill").asText(), path, file});
            }
        }
        ExecutorService pool = Executors.newFixedThreadPool(Integer.parseInt(env("MRP_CASES_THREADS", "6")));
        List<Future<String>> results = new ArrayList<>();
        for (String[] job : jobs) results.add(pool.submit(() -> readOne(docs, json, provider, job[0], job[1], job[2])));
        List<String> lines = new ArrayList<>();
        for (Future<String> f : results) lines.add(f.get());
        pool.shutdown();
        Files.write(out, lines);
        lines.forEach(l -> System.out.println("MRP " + l));
    }

    private static String readOne(VisionDocuments docs, ObjectMapper json, String provider, String bill, String path, String file) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("provider", provider);
        o.put("bill", bill);
        o.put("path", path);
        long t0 = System.nanoTime();
        try {
            byte[] bytes = new ClassPathResource("imports/mrp-cases/" + file).getContentAsByteArray();
            RawDocument doc = new UniversalFileReader().read(bytes, file, null);
            o.put("kind", String.valueOf(doc.kind()));
            VisionRead r = "photo".equals(path) ? docs.read(doc, ImportTarget.PURCHASE_LINES, 1L)
                    : docs.readText(doc, ImportTarget.PURCHASE_LINES, 1L);
            o.put("fields", r.mapping().columns().stream().map(c -> c.field()).toList());
            o.put("cells", r.table().cells());
            InterpretedRows in = new LineRows().rows(r.table(), r.mapping());
            List<Map<String, Object>> rows = new ArrayList<>();
            for (ImportRow row : in.rows()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", row.values().get("name"));
                m.put("mrp", row.values().get("mrp"));
                m.put("qty", row.values().get("qty"));
                m.put("cost_price", row.values().get("cost_price"));
                m.put("status", String.valueOf(row.status()));
                rows.add(m);
            }
            o.put("rows", rows);
            o.put("notes", r.notes());
        } catch (Exception e) {
            o.put("error", e + (e.getCause() == null ? "" : " cause=" + e.getCause()));
        }
        o.put("ms", (System.nanoTime() - t0) / 1_000_000);
        return json.writeValueAsString(o);
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
