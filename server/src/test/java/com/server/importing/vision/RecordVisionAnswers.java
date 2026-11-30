package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.AnswerSchema;
import com.server.ai.OpenAiClient;
import com.server.ai.OpenAiVisionModel;
import com.server.ai.VisionModel;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.repository.AiReadRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Not a test: records the live vision model's answers to the self-made pictures in
 * resources/imports/universal/vision (the ones {@link VisionDocumentsTest} replays), through the real
 * prompts and schemas. Runs only when RECORD_IMPORT_VISION names the folder to write to (the source
 * tree's recorded/ folder) and OPENAI_API_KEY is set; every normal run skips it, so tests never call
 * OpenAI. RECORD_ONLY=name1,name2 records just those.
 */
@EnabledIfEnvironmentVariable(named = "RECORD_IMPORT_VISION", matches = ".+")
class RecordVisionAnswers {

    /** Picture, target, recorded answer's name. */
    static final List<String[]> PICTURES = List.of(
            new String[]{"whatsapp-bill.jpg", "PURCHASE_LINES", "whatsapp-bill"},
            new String[]{"price-list-photo.jpg", "PRODUCTS", "price-list-photo"},
            new String[]{"party-list-photo.jpg", "CUSTOMERS", "party-list-photo"},
            new String[]{"scanned-outstanding-page1.jpg", "DUES", "scanned-outstanding"},
            new String[]{"injection-rate-list.jpg", "PRODUCTS", "injection-rate-list"});

    @Test
    void record() throws Exception {
        Path out = Path.of(System.getenv("RECORD_IMPORT_VISION"));
        String only = System.getenv().getOrDefault("RECORD_ONLY", "");
        OpenAiClient client = new OpenAiClient(System.getenv("OPENAI_API_KEY"), "https://api.openai.com/v1", "none");
        String model = System.getenv().getOrDefault("OPENAI_VISION_MODEL", "gpt-6.1-terra");
        OpenAiVisionModel live = new OpenAiVisionModel(client, model, "low");
        String[] last = new String[1];
        VisionModel recording = new VisionModel() {
            public String name() { return live.name(); }
            public boolean configured() { return live.configured(); }
            public String read(byte[] image, String type, String prompt, String instruction, int tokens, AnswerSchema schema)
                    throws Exception {
                last[0] = live.read(image, type, prompt, instruction, tokens, schema);
                return last[0];
            }
        };
        AiReadRepository reads = mock(AiReadRepository.class);
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenReturn(Optional.empty());
        AiUsage usage = mock(AiUsage.class);
        when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        VisionDocuments vision = new VisionDocuments(recording, reads, usage, 12000);
        ObjectMapper pretty = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

        for (String[] p : PICTURES) {
            if (!only.isBlank() && !List.of(only.split(",")).contains(p[2])) continue;
            byte[] bytes = new ClassPathResource("imports/universal/vision/" + p[0]).getContentAsByteArray();
            RawDocument doc = new RawDocument(p[0], "record-" + p[2], RawDocument.Format.JPEG, RawDocument.Kind.IMAGE, 1,
                    List.of(), "", List.of(new RawDocument.PageImage(1, bytes, "image/jpeg", 0, 0)), List.of());
            vision.read(doc, ImportTarget.valueOf(p[1]), 1L);
            Files.writeString(out.resolve(p[2] + ".json"),
                    pretty.writeValueAsString(pretty.readTree(last[0])) + "\n", StandardCharsets.UTF_8);
        }
    }
}
