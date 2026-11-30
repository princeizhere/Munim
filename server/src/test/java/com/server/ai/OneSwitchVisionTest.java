package com.server.ai;

import com.server.importing.ImportTarget;
import com.server.service.BillImageParserService;
import com.server.service.BillPhotoReader;
import com.server.service.DuesPhotoReader;
import com.server.service.SarvamLlmParserService.ParsedItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AI_PROVIDER=sarvam reads photos and maps columns too (3 Nov 2026), against a local fake of the
 * OpenAI-compatible chat API (no network): the model setting is sent, the answer is held to the
 * reader's schema (json_schema), checked, asked for once more on a miss, and comes back in the same
 * shapes OpenAI's does, so the bill, dues and import readers work alike under either provider.
 */
class OneSwitchVisionTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private final ObjectMapper json = new ObjectMapper();
    private FakeOpenAi api;

    @BeforeEach
    void start() throws Exception {
        api = new FakeOpenAi();
    }

    @AfterEach
    void stop() {
        api.close();
    }

    private BillImageParserService sarvamVision(String model) {
        BillImageParserService vision = new BillImageParserService();
        ReflectionTestUtils.setField(vision, "apiKey", "sarvam-test-key");
        ReflectionTestUtils.setField(vision, "apiUrl", api.baseUrl() + "/chat/completions");
        ReflectionTestUtils.setField(vision, "model", model);
        ReflectionTestUtils.setField(vision, "enabled", true);
        return vision;
    }

    private OpenAiVisionModel openAiVision() {
        return new OpenAiVisionModel(new OpenAiClient("test-only-key-0000", api.baseUrl(), "none"), "gpt-6-luna", "low", "high");
    }

    private JsonNode sent(int i) throws Exception {
        return json.readTree(api.requests.get(i).text());
    }

    private static BillPhotoReader billReader(VisionModel vision) throws Exception {
        BillPhotoReader reader = new BillPhotoReader(vision);
        ReflectionTestUtils.setField(reader, "maxTokens", 2048);
        ReflectionTestUtils.setField(reader, "promptResource", new ClassPathResource("prompts/bill-image-prompt.txt"));
        reader.init();
        return reader;
    }

    @Test
    void billPhoto_onSarvam_sendsTheModelImageAndSchema_andReadsTheSameItemsAsOpenAi() throws Exception {
        String lines = "[{\"product\":\"Basmati Rice\",\"quantity\":2.5,\"price\":90}]";
        api.response = FakeOpenAi.chatAnswer("{\"items\":" + lines + "}");
        List<ParsedItem> sarvam = billReader(sarvamVision("glm5.3-flash")).parse(new MockMultipartFile("file", "bill.png", "image/png", PNG));
        List<ParsedItem> openAi = billReader(openAiVision()).parse(new MockMultipartFile("file", "bill.png", "image/png", PNG));

        assertThat(sarvam).usingRecursiveComparison().isEqualTo(openAi);
        assertThat(sarvam.get(0).getProduct()).isEqualTo("Basmati Rice");
        assertThat(sarvam.get(0).getQuantity()).isEqualByComparingTo("2.5");

        JsonNode body = sent(0);
        assertThat(api.requests.get(0).path()).isEqualTo("/v1/chat/completions");
        assertThat(api.requests.get(0).header("Authorization")).isEqualTo("Bearer sarvam-test-key");
        assertThat(body.path("model").asString()).isEqualTo("glm5.3-flash");
        assertThat(body.path("max_tokens").asInt()).as("the answer plus room to think").isEqualTo(2048 + 2048);
        assertThat(body.path("response_format").path("type").asString()).isEqualTo("json_schema");
        assertThat(body.path("response_format").path("json_schema").path("name").asString()).isEqualTo("bill_photo");
        assertThat(body.path("response_format").path("json_schema").path("strict").asBoolean()).isTrue();
        assertThat(body.path("messages").path(0).path("content").asString()).endsWith(AnswerSchema.BILL_PHOTO.wrapping());
        assertThat(body.path("messages").path(1).path("content").path(0).path("image_url").path("url").asString())
                .startsWith("data:image/png;base64,");
        assertThat(sent(1).path("model").asString()).isEqualTo("gpt-6-luna");
    }

    @Test
    void sarvamVision_offSchemaOnce_isAskedOnceMore() throws Exception {
        api.queued.add(FakeOpenAi.chatAnswer("Sorry, here are the lines: none"));
        api.response = FakeOpenAi.chatAnswer("[{\"product\":\"Maggi\",\"quantity\":3,\"price\":12}]");
        List<ParsedItem> items = billReader(sarvamVision("glm5.3-flash")).parse(new MockMultipartFile("file", "bill.png", "image/png", PNG));
        assertThat(api.requests).hasSize(2);
        assertThat(items).extracting(ParsedItem::getProduct).containsExactly("Maggi");
    }

    @Test
    void sarvamVision_offSchemaTwice_fails_noThirdCall() throws Exception {
        api.response = FakeOpenAi.chatAnswer("not json at all");
        assertThatThrownBy(() -> sarvamVision("glm5.3-flash").read(PNG, "image/png", "P", "I", 512, AnswerSchema.BILL_PHOTO))
                .isInstanceOf(IllegalStateException.class);
        assertThat(api.requests).hasSize(2);
    }

    @Test
    void sarvamVision_withoutItsKey_isntSetUp() throws Exception {
        BillImageParserService vision = sarvamVision("glm5.3-flash");
        ReflectionTestUtils.setField(vision, "apiKey", "");
        assertThat(vision.configured()).isFalse();
        assertThat(new DuesPhotoReader(vision).available()).isFalse();
        assertThat(api.requests).isEmpty();
    }

    @Test
    void duesPhoto_onSarvam_readsTheSameLinesAsOpenAi() throws Exception {
        api.response = FakeOpenAi.chatAnswer("{\"lines\":[{\"name\":\"Sharma Kirana\",\"name_english\":\"Sharma Kirana\","
                + "\"mobile\":null,\"reference\":\"112\",\"date\":null,\"date_text\":null,"
                + "\"amount\":6000,\"readable\":true,\"text\":\"Sharma Kirana 112 6000\"}]}");
        DuesPhotoReader sarvam = duesReader(sarvamVision("glm5.3-flash"));
        DuesPhotoReader openAi = duesReader(openAiVision());
        var a = sarvam.read(PNG, "image/png");
        var b = openAi.read(PNG, "image/png");
        assertThat(a).usingRecursiveComparison().isEqualTo(b);
        assertThat(a).hasSize(1);
        assertThat(sent(0).path("response_format").path("json_schema").path("name").asString()).isEqualTo("dues_photo");
    }

    private static DuesPhotoReader duesReader(VisionModel vision) throws Exception {
        DuesPhotoReader reader = new DuesPhotoReader(vision);
        ReflectionTestUtils.setField(reader, "maxTokens", 4096);
        ReflectionTestUtils.setField(reader, "promptResource", new ClassPathResource("prompts/dues-photo-prompt.txt"));
        ReflectionTestUtils.invokeMethod(reader, "init");
        return reader;
    }

    /** An import photo's whole object ({rows, doc_kind, headings_seen}) comes back the same from both. */
    @Test
    void importPhoto_wholeObject_sameFromBothProviders() throws Exception {
        String object = "{\"rows\":[],\"doc_kind\":\"price_list\",\"headings_seen\":[]}";
        api.response = FakeOpenAi.chatAnswer(object);
        String sarvam = sarvamVision("glm5.3-flash").read(PNG, "image/png", "P", "I", 512, AnswerSchema.IMPORT_PRODUCTS_PHOTO);
        String openAi = openAiVision().read(PNG, "image/png", "P", "I", 512, AnswerSchema.IMPORT_PRODUCTS_PHOTO);
        assertThat(sarvam).isEqualTo(openAi).isEqualTo(object);
        // A bare list isn't the object the import asks for: asked once more.
        api.queued.add(FakeOpenAi.chatAnswer("[]"));
        api.response = FakeOpenAi.chatAnswer(object);
        int before = api.requests.size();
        assertThat(sarvamVision("glm5.3-flash").read(PNG, "image/png", "P", "I", 512, AnswerSchema.IMPORT_PRODUCTS_PHOTO)).isEqualTo(object);
        assertThat(api.requests.size() - before).isEqualTo(2);
    }

    @Test
    void textModel_onSarvam_usesItsChatModel_andRetriesOnce() throws Exception {
        SarvamTextModel text = new SarvamTextModel("sarvam-test-key", api.baseUrl() + "/chat/completions", "sarvam-105b-conversations");
        assertThat(text.configured()).isTrue();
        String object = "{\"rows\":[],\"doc_kind\":\"PRICE_LIST\",\"headings_seen\":[]}";
        api.queued.add(FakeOpenAi.chatAnswer("I think it's a price list."));
        api.response = FakeOpenAi.chatAnswer(object);
        assertThat(text.chat("S", "U", 512, java.time.Duration.ofSeconds(5), AnswerSchema.IMPORT_PRODUCTS_PHOTO)).isNotBlank();
        assertThat(api.requests).hasSize(2);
        assertThat(sent(1).path("model").asString()).isEqualTo("sarvam-105b-conversations");

        assertThat(new SarvamTextModel("", api.baseUrl(), "m").configured()).isFalse();
    }
}
