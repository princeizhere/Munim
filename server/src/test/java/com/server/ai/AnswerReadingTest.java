package com.server.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.server.service.DuesPhotoReader;
import com.server.service.SarvamLlmParserService;
import com.server.service.SarvamLlmParserService.ParsedItem;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Reading the models' answers, whichever provider: Sarvam's bare array, OpenAI's {"items": [...]},
 * in a code fence or not. And the schemas OpenAI is held to are valid strict schemas.
 */
class AnswerReadingTest {

    private static final String BARE = "[{\"product\":\"Maggi\",\"quantity\":2.5,\"price\":12}]";

    private static List<String> read(String answer) throws Exception {
        return SarvamLlmParserService.items(answer).stream()
                .map(i -> i.getProduct() + " x" + i.getQuantity().stripTrailingZeros().toPlainString() + " @" + i.getPrice())
                .toList();
    }

    @Test
    void voiceAnswers_bareWrappedOrFenced() throws Exception {
        List<String> maggi = List.of("Maggi x2.5 @12");
        assertThat(read(BARE)).as("bare array (Sarvam)").isEqualTo(maggi);
        assertThat(read("{\"items\":" + BARE + "}")).as("wrapped (OpenAI)").isEqualTo(maggi);
        assertThat(read("```json\n" + BARE + "\n```")).as("fenced").isEqualTo(maggi);
        assertThat(read("```\n{\"items\":" + BARE + "}\n```")).as("fenced and wrapped").isEqualTo(maggi);
        assertThat(read("Here you go:\n```json\n" + BARE + "\n```\nAnything else?")).as("words around a fence").isEqualTo(maggi);
        assertThat(read("Sure! " + BARE)).as("words before it").isEqualTo(maggi);
        assertThat(read(BARE + "\nPrices are in [Rs].")).as("words after it").isEqualTo(maggi);
        assertThat(read("```json\n" + BARE)).as("an unclosed fence").isEqualTo(maggi);
    }

    @Test
    void voiceAnswers_emptyOrNone() throws Exception {
        assertThat(read("")).isEmpty();
        assertThat(read("  ")).isEmpty();
        assertThat(read("[]")).isEmpty();
        assertThat(read("{\"items\":[]}")).isEmpty();
        assertThat(read("```json\n[]\n```")).isEmpty();
        // No list: an exception, so the regex parser takes over.
        assertThatThrownBy(() -> read("Sorry, I can't help with that.")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> read("{\"product\":\"Maggi\"}")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void voiceAnswers_extraKeysAndStringNumbersAreTolerated_quantitiesTidied() throws Exception {
        List<ParsedItem> items = SarvamLlmParserService.items(
                "[{\"product\":\"Cheeni\",\"quantity\":\"2.5\",\"price\":null,\"unit\":\"kg\"},"
                        + "{\"product\":null,\"quantity\":0,\"price\":null}]");
        assertThat(items.get(0).getQuantity()).isEqualByComparingTo("2.5");
        assertThat(items.get(1).getProduct()).isNull();
        assertThat(items.get(1).getQuantity()).isEqualByComparingTo("1");
    }

    @Test
    void duesAnswers_bareWrappedOrFenced() {
        DuesPhotoReader reader = new DuesPhotoReader(mock(VisionModel.class));
        String line = "{\"name\":\"Sharma Kirana\",\"name_english\":\"Sharma Kirana\",\"mobile\":null,\"reference\":\"112\","
                + "\"date\":\"2026-10-12\",\"date_text\":\"12/10/26\",\"amount\":6000,\"readable\":true,\"text\":\"Sharma 112 6000\"}";
        for (String answer : List.of("[" + line + "]", "{\"lines\":[" + line + "]}", "```json\n{\"lines\":[" + line + "]}\n```")) {
            List<DuesPhotoReader.Line> lines = reader.parse(answer);
            assertThat(lines).as(answer).hasSize(1);
            assertThat(lines.get(0).name()).isEqualTo("Sharma Kirana");
            assertThat(lines.get(0).amount()).isEqualByComparingTo("6000");
            assertThat(lines.get(0).date()).hasToString("2026-10-12");
            assertThat(lines.get(0).readable()).isTrue();
        }
        assertThat(reader.parse("{\"lines\":[]}")).isEmpty();
        assertThat(reader.parse("")).isEmpty();
        assertThatThrownBy(() -> reader.parse("I can't read this photo."))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("couldn't be read");
    }

    @Test
    void duesAnswers_nullsForWhatCantBeRead_areMarkedUnreadable() {
        DuesPhotoReader reader = new DuesPhotoReader(mock(VisionModel.class));
        List<DuesPhotoReader.Line> lines = reader.parse("{\"lines\":[{\"name\":\"Gupta ?\",\"name_english\":\"Gupta ?\","
                + "\"mobile\":null,\"reference\":null,\"date\":null,\"date_text\":null,\"amount\":null,\"readable\":false,"
                + "\"text\":\"Gupta ??? 4?00\"}]}");
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).readable()).isFalse();
        assertThat(lines.get(0).amount()).isNull();
        assertThat(lines.get(0).text()).isEqualTo("Gupta ??? 4?00");
    }

    @Test
    void unwrap_onlyTheSchemasOwnShape() {
        assertThat(AnswerSchema.VOICE_ORDER.unwrap("{\"items\":[{\"a\":1}]}")).isEqualTo("[{\"a\":1}]");
        assertThat(AnswerSchema.DUES_PHOTO.unwrap("{\"lines\":[]}")).isEqualTo("[]");
        assertThat(AnswerSchema.VOICE_ORDER.unwrap(BARE)).isEqualTo(BARE);
        assertThat(AnswerSchema.VOICE_ORDER.unwrap("not json")).isEqualTo("not json");
        assertThat(AnswerSchema.VOICE_ORDER.key()).isEqualTo("items");
        assertThat(AnswerSchema.BILL_PHOTO.key()).isEqualTo("items");
        assertThat(AnswerSchema.DUES_PHOTO.key()).isEqualTo("lines");
        // The universal import's answers are read whole: the list and what's beside it (doc_kind, header_row).
        String whole = "{\"rows\":[],\"doc_kind\":\"price_list\",\"headings_seen\":[]}";
        assertThat(AnswerSchema.IMPORT_PRODUCTS_PHOTO.unwrap(whole)).isEqualTo(whole);
        assertThat(AnswerSchema.IMPORT_PARTIES_PHOTO.keepsObject()).isTrue();
        assertThat(AnswerSchema.DUES_PHOTO.keepsObject()).isFalse();
    }

    /** OpenAI's strict mode: an object root, every object closed and every property required. */
    @Test
    void theSchemaFilesAreStrictSchemas() throws Exception {
        for (String file : List.of("voice-parser-schema.json", "bill-image-schema.json", "dues-photo-schema.json",
                "import-products-photo-schema.json", "import-parties-photo-schema.json")) {
            JsonNode schema = new ObjectMapper().readTree(new ClassPathResource("prompts/" + file).getInputStream()).path("schema");
            assertThat(schema.path("type").asString()).as(file).isEqualTo("object");
            assertThat(schema.has("anyOf")).as(file).isFalse();
            closedAndRequired(file, schema);
        }
    }

    private static void closedAndRequired(String file, JsonNode node) {
        if (node.path("type").asString("").equals("object")) {
            assertThat(node.path("additionalProperties").isBoolean() && !node.path("additionalProperties").asBoolean())
                    .as(file + ": additionalProperties false").isTrue();
            List<String> properties = new ArrayList<>(), required = new ArrayList<>();
            node.path("properties").propertyNames().forEach(properties::add);
            node.path("required").forEach(r -> required.add(r.asString()));
            assertThat(required).as(file + ": every property required").containsExactlyInAnyOrderElementsOf(properties);
            node.path("properties").forEach(p -> closedAndRequired(file, p));
        }
        if (node.has("items")) closedAndRequired(file, node.path("items"));
    }
}
