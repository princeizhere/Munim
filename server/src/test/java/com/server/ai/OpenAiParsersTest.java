package com.server.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.server.exception.BadRequestException;
import com.server.repository.ProductRepository;
import com.server.service.BillPhotoReader;
import com.server.service.DuesPhotoReader;
import com.server.service.SarvamLlmParserService;
import com.server.service.SarvamLlmParserService.ParsedItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The voice parser and the photo readers on OpenAI, against a local fake of its API: the same
 * prompts as Sarvam's go out, held to their JSON schemas (structured outputs), and the answers are
 * unwrapped and read into the same types. No network.
 */
class OpenAiParsersTest {

    private static final String KEY = "test-only-key-0000";
    private final ObjectMapper json = new ObjectMapper();
    private final ProductRepository products = mock(ProductRepository.class);
    private FakeOpenAi api;
    private OpenAiClient client;

    @BeforeEach
    void start() throws Exception {
        api = new FakeOpenAi();
        client = new OpenAiClient(KEY, api.baseUrl(), "none");
    }

    @AfterEach
    void stop() {
        api.close();
    }

    private OpenAiLlmParser parser(OpenAiClient c) {
        return new OpenAiLlmParser(c, products, "gpt-6-luna", 512, new ClassPathResource("prompts/voice-parser-prompt.txt"));
    }

    private JsonNode sent(int i) throws Exception {
        return json.readTree(api.requests.get(i).text());
    }

    /** The response_format sent: strict json_schema, its root an object with one array under {@code key}. */
    private static void heldTo(JsonNode body, String name, String key) {
        JsonNode format = body.path("response_format");
        assertThat(format.path("type").asString()).isEqualTo("json_schema");
        assertThat(format.path("json_schema").path("name").asString()).isEqualTo(name);
        assertThat(format.path("json_schema").path("strict").asBoolean()).isTrue();
        JsonNode schema = format.path("json_schema").path("schema");
        assertThat(schema.path("type").asString()).isEqualTo("object");
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(schema.path("required")).hasSize(1);
        assertThat(schema.path("required").path(0).asString()).isEqualTo(key);
        JsonNode item = schema.path("properties").path(key).path("items");
        assertThat(item.path("additionalProperties").asBoolean(true)).isFalse();
        // Strict mode: every property is required.
        List<String> required = new java.util.ArrayList<>();
        item.path("required").forEach(n -> required.add(n.asString()));
        List<String> properties = new java.util.ArrayList<>();
        item.path("properties").propertyNames().forEach(properties::add);
        assertThat(required).containsExactlyInAnyOrderElementsOf(properties);
    }

    @Test
    void voiceParser_sendsTheSharedPromptAndCatalogue_heldToItsSchema_andReadsDecimalQuantities() throws Exception {
        String said = "dhai kilo aata aur ek maggi barah wala";
        when(products.findCandidateNamesForTranscript(7L, said, 20)).thenReturn(List.of("Aata 1kg", "Maggi Masala"));
        api.response = FakeOpenAi.chatAnswer("{\"items\":[{\"product\":\"Aata 1kg\",\"quantity\":2.5,\"price\":null},"
                + "{\"product\":\"Maggi Masala\",\"quantity\":1,\"price\":12}]}");

        List<ParsedItem> items = parser(client).parse(said, 7L);

        assertThat(items).extracting(ParsedItem::getProduct).containsExactly("Aata 1kg", "Maggi Masala");
        assertThat(items.get(0).getQuantity()).isEqualByComparingTo("2.5");
        assertThat(items.get(0).getPrice()).isNull();
        assertThat(items.get(1).getQuantity()).isEqualByComparingTo("1");
        assertThat(items.get(1).getPrice()).isEqualByComparingTo("12");

        String prompt = new ClassPathResource("prompts/voice-parser-prompt.txt").getContentAsString(StandardCharsets.UTF_8);
        JsonNode body = sent(0);
        assertThat(body.path("model").asString()).isEqualTo("gpt-6-luna");
        assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(512);
        assertThat(body.path("messages").path(0).path("content").asString())
                .as("the same system prompt as Sarvam's, catalogue shortlist included, then the wrapping")
                .isEqualTo(prompt + SarvamLlmParserService.catalogSection(products, said, 7L) + AnswerSchema.VOICE_ORDER.wrapping())
                .contains("CATALOG").contains("- Aata 1kg").contains("- Maggi Masala").contains("{\"items\": [ ... ]}");
        assertThat(body.path("messages").path(1).path("content").asString()).isEqualTo(said);
        heldTo(body, "voice_order", "items");
    }

    @Test
    void voiceParser_aFencedOrBareAnswerIsReadToo() throws Exception {
        api.response = FakeOpenAi.chatAnswer("```json\n{\"items\":[{\"product\":\"Maggi\",\"quantity\":2,\"price\":null}]}\n```");
        assertThat(parser(client).parse("do maggi", null)).extracting(ParsedItem::getProduct).containsExactly("Maggi");
        api.response = FakeOpenAi.chatAnswer("[{\"product\":\"Maggi\",\"quantity\":2,\"price\":null}]");
        assertThat(parser(client).parse("do maggi", null)).extracting(ParsedItem::getProduct).containsExactly("Maggi");
    }

    @Test
    void voiceParser_sendsDevanagariInEnglishLetters() throws Exception {
        api.response = FakeOpenAi.chatAnswer("{\"items\":[]}");
        parser(client).parse("दो किलो आटा और एक मैगी", null);
        assertThat(sent(0).path("messages").path(1).path("content").asString()).isEqualTo("do kilo aata aur ek maggi");
    }

    @Test
    void aRefusalFails_soTheRegexParserTakesOver() {
        api.response = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,"
                + "\"refusal\":\"I can't help with that.\"},\"finish_reason\":\"stop\"}]}";
        assertThatThrownBy(() -> parser(client).parse("ek maggi", null))
                .isInstanceOf(RuntimeException.class).hasMessage("OpenAI refused to answer");
    }

    @Test
    void voiceParser_tidiesQuantitiesAsForSarvam() throws Exception {
        api.response = FakeOpenAi.chatAnswer("[{\"product\":\"Cheeni\",\"quantity\":0,\"price\":null},"
                + "{\"product\":\"Tel\",\"quantity\":1.23456,\"price\":null}]");

        List<ParsedItem> items = parser(client).parse("cheeni aur tel", null);

        assertThat(items.get(0).getQuantity()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(items.get(1).getQuantity()).isEqualByComparingTo("1.235");
        assertThat(sent(0).path("messages").path(0).path("content").asString()).doesNotContain("CATALOG");
    }

    @Test
    void voiceParser_failsLikeSarvams_soTheRegexParserTakesOver() throws Exception {
        assertThatThrownBy(() -> parser(new OpenAiClient("", api.baseUrl(), "none")).parse("ek maggi", 7L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("OpenAI API key not configured");
        assertThat(parser(client).parse("  ", 7L)).isEmpty();
        assertThat(api.requests).isEmpty();

        api.status = 500;
        assertThatThrownBy(() -> parser(client).parse("ek maggi", null)).isInstanceOf(RuntimeException.class);

        api.status = 200;
        api.response = FakeOpenAi.chatAnswer("Sorry, I can't help with that.");
        assertThatThrownBy(() -> parser(client).parse("ek maggi", null)).isInstanceOf(Exception.class);

        api.response = FakeOpenAi.chatAnswer("");
        assertThat(parser(client).parse("ek maggi", null)).isEmpty();
    }

    @Test
    void voiceParser_aFailedCatalogueLookupParsesUngrounded() throws Exception {
        when(products.findCandidateNamesForTranscript(anyLong(), anyString(), anyInt())).thenThrow(new RuntimeException("db down"));
        api.response = FakeOpenAi.chatAnswer("[]");
        assertThat(parser(client).parse("ek maggi", 7L)).isEmpty();
        assertThat(sent(0).path("messages").path(0).path("content").asString()).doesNotContain("CATALOG");
    }

    @Test
    void vision_sendsTheImageThenTheInstruction_heldToTheSchema_andUnwrapsTheAnswer() throws Exception {
        api.response = FakeOpenAi.chatAnswer("{\"lines\":[{\"name\":\"Sharma Kirana\",\"amount\":6000}]}");
        OpenAiVisionModel vision = new OpenAiVisionModel(client, "gpt-6.1-terra");

        String answer = vision.read(new byte[]{1, 2, 3}, "image/png", "DUES PROMPT", "Read every bill.", 4096,
                AnswerSchema.DUES_PHOTO);

        assertThat(answer).isEqualTo("[{\"name\":\"Sharma Kirana\",\"amount\":6000}]");
        assertThat(vision.name()).isEqualTo("OpenAI");
        assertThat(vision.configured()).isTrue();
        JsonNode body = sent(0);
        assertThat(body.path("model").asString()).isEqualTo("gpt-6.1-terra");
        assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(4096);
        assertThat(body.path("messages").path(0).path("content").asString())
                .isEqualTo("DUES PROMPT" + AnswerSchema.DUES_PHOTO.wrapping());
        heldTo(body, "dues_photo", "lines");
        JsonNode parts = body.path("messages").path(1).path("content");
        assertThat(parts).hasSize(2);
        assertThat(parts.path(0).path("type").asString()).isEqualTo("image_url");
        assertThat(parts.path(0).path("image_url").path("url").asString()).isEqualTo("data:image/png;base64,AQID");
        assertThat(parts.path(0).path("image_url").path("detail").asString()).isEqualTo("high");
        assertThat(parts.path(1).path("type").asString()).isEqualTo("text");
        assertThat(parts.path(1).path("text").asString()).isEqualTo("Read every bill.");
    }

    /**
     * Photos think at their own effort (OPENAI_VISION_REASONING_EFFORT, low; 30 Oct 2026), sent as
     * reasoning_effort just as voice's is, with room in the answer for the thinking; voice keeps its
     * own (OPENAI_REASONING_EFFORT, none) and its answer size.
     */
    @Test
    void photos_sendTheirOwnReasoningEffort_andVoiceKeepsItsOwn() throws Exception {
        api.response = FakeOpenAi.chatAnswer("{\"items\":[]}");
        OpenAiVisionModel vision = new OpenAiVisionModel(client, "gpt-6.1-terra", "low");

        vision.read(new byte[]{1, 2, 3}, "image/jpeg", "BILL PROMPT", "Read the bill.", 1024, AnswerSchema.BILL_PHOTO);
        parser(client).parse("ek maggi", null);

        JsonNode photo = sent(0);
        assertThat(photo.path("model").asString()).isEqualTo("gpt-6.1-terra");
        assertThat(photo.path("reasoning_effort").asString()).isEqualTo("low");
        assertThat(photo.path("max_completion_tokens").asInt()).as("room for the thinking")
                .isEqualTo(1024 + OpenAiVisionModel.REASONING_ROOM);
        assertThat(photo.has("temperature")).isFalse();
        heldTo(photo, "bill_photo", "items");
        assertThat(photo.path("messages").path(1).path("content").path(0).path("type").asString()).isEqualTo("image_url");
        JsonNode voice = sent(1);
        assertThat(voice.path("model").asString()).isEqualTo("gpt-6-luna");
        assertThat(voice.path("reasoning_effort").asString()).as("voice as before").isEqualTo("none");
        assertThat(voice.path("max_completion_tokens").asInt()).isEqualTo(512);
        assertThat(vision.setting()).isEqualTo("gpt-6.1-terra, reasoning effort low");

        // none: as photos were before; blank: not sent (the model's default), with the room.
        new OpenAiVisionModel(client, "gpt-6.1-terra", "none").read(new byte[]{1}, "image/png", "P", "I", 1024, AnswerSchema.BILL_PHOTO);
        assertThat(sent(2).path("reasoning_effort").asString()).isEqualTo("none");
        assertThat(sent(2).path("max_completion_tokens").asInt()).isEqualTo(1024);
        OpenAiVisionModel modelDefault = new OpenAiVisionModel(client, "gpt-6.1-terra", " ");
        modelDefault.read(new byte[]{1}, "image/png", "P", "I", 1024, AnswerSchema.BILL_PHOTO);
        assertThat(sent(3).has("reasoning_effort")).isFalse();
        assertThat(sent(3).path("max_completion_tokens").asInt()).isEqualTo(1024 + OpenAiVisionModel.REASONING_ROOM);
        assertThat(modelDefault.setting()).isEqualTo("gpt-6.1-terra, reasoning effort not sent (the model's default)");
    }

    @Test
    void billPhoto_onOpenAi_usesTheBillPromptAndSchema_andReadsItems() throws Exception {
        api.response = FakeOpenAi.chatAnswer("{\"items\":[{\"product\":\"Basmati Rice\",\"quantity\":2.5,\"price\":90}]}");
        BillPhotoReader reader = new BillPhotoReader(new OpenAiVisionModel(client, "gpt-6.1-terra"));
        ReflectionTestUtils.setField(reader, "maxTokens", 1024);
        ReflectionTestUtils.setField(reader, "promptResource", new ClassPathResource("prompts/bill-image-prompt.txt"));
        reader.init();

        List<ParsedItem> items = reader.parse(new MockMultipartFile("file", "bill.png", "image/png",
                new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}));

        assertThat(items).hasSize(1);
        assertThat(items.get(0).getProduct()).isEqualTo("Basmati Rice");
        assertThat(items.get(0).getQuantity()).isEqualByComparingTo("2.5");
        assertThat(items.get(0).getPrice()).isEqualByComparingTo("90");
        JsonNode body = sent(0);
        assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(1024);
        assertThat(body.path("messages").path(0).path("content").asString())
                .isEqualTo(new ClassPathResource("prompts/bill-image-prompt.txt").getContentAsString(StandardCharsets.UTF_8)
                        + AnswerSchema.BILL_PHOTO.wrapping());
        assertThat(body.path("messages").path(1).path("content").path(1).path("text").asString())
                .isEqualTo("Extract every product line item from this bill. Return only the JSON array.");
        heldTo(body, "bill_photo", "items");
    }

    @Test
    void billPhoto_withoutTheKey_saysPhotoReadingIsntSetUp() {
        BillPhotoReader reader = new BillPhotoReader(new OpenAiVisionModel(new OpenAiClient("", api.baseUrl(), "none"), "m"));
        assertThatThrownBy(() -> reader.parse(new MockMultipartFile("file", "bill.png", "image/png", new byte[]{1})))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(com.server.ai.VisionModel.NOT_SET_UP);
        assertThat(api.requests).isEmpty();
    }

    @Test
    void duesPhoto_onOpenAi_readsTheSameLines() throws Exception {
        api.response = FakeOpenAi.chatAnswer("{\"lines\":[{\"name\":\"Sharma Kirana\",\"name_english\":\"Sharma Kirana\","
                + "\"mobile\":\"+91 98765 00001\",\"reference\":\"112\",\"date\":null,\"date_text\":null,"
                + "\"amount\":6000,\"readable\":true,\"text\":\"Sharma Kirana 112 6000\"}]}");
        DuesPhotoReader reader = new DuesPhotoReader(new OpenAiVisionModel(client, "gpt-6.1-terra"));
        ReflectionTestUtils.setField(reader, "maxTokens", 4096);
        ReflectionTestUtils.setField(reader, "prompt", "DUES PROMPT");

        List<DuesPhotoReader.Line> lines = reader.read(new byte[]{(byte) 0xFF, (byte) 0xD8}, "image/jpeg");

        assertThat(reader.available()).isTrue();
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).name()).isEqualTo("Sharma Kirana");
        assertThat(lines.get(0).mobile()).isEqualTo("9876500001");
        assertThat(lines.get(0).amount()).isEqualByComparingTo("6000");
        assertThat(lines.get(0).readable()).isTrue();
        assertThat(sent(0).path("messages").path(1).path("content").path(1).path("text").asString())
                .isEqualTo("Read every bill or entry a customer still owes on. Return only the JSON array.");
    }

    @Test
    void duesPhoto_onOpenAi_readsTheFirmsOwnColumns_askedForByNameAndKind() throws Exception {
        // The firm's own Customers columns (owner, 22 Nov 2026): said after the instruction, read into each line's "own".
        api.response = FakeOpenAi.chatAnswer("{\"lines\":[{\"name\":\"Sharma Kirana\",\"name_english\":\"Sharma Kirana\","
                + "\"mobile\":null,\"reference\":\"112\",\"date\":null,\"date_text\":null,\"amount\":6000,\"readable\":true,"
                + "\"text\":\"Sharma Kirana 112 6000 North-2\",\"own\":[{\"column\":\"Route\",\"value\":\"North-2\"},"
                + "{\"column\":\"Route\",\"value\":\"again\"},{\"column\":\"Grade\",\"value\":\" \"}]}]}");
        DuesPhotoReader reader = new DuesPhotoReader(new OpenAiVisionModel(client, "gpt-6.1-terra"));
        ReflectionTestUtils.setField(reader, "maxTokens", 4096);
        ReflectionTestUtils.setField(reader, "prompt", "DUES PROMPT");
        String note = com.server.importing.vision.VisionDocuments.ownColumnsNote(List.of(
                new com.server.dto.columns.ColumnDef("c1", "Route", "text", null, null, null)), "customers");

        List<DuesPhotoReader.Line> lines = reader.read(new byte[]{(byte) 0xFF, (byte) 0xD8}, "image/jpeg", note);

        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).own()).as("the first value of a column; an empty one left out").containsOnly(java.util.Map.entry("Route", "North-2"));
        assertThat(sent(0).path("messages").path(1).path("content").path(1).path("text").asString())
                .startsWith("Read every bill or entry a customer still owes on. Return only the JSON array. This firm keeps its own columns for each customer: \"Route\" (text).");
    }
}
