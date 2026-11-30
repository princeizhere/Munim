package com.server.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OpenAI's live speech-to-text link, driven with the Realtime API's events (no socket, no
 * network): the session it asks for, the audio it sends, and that every flush gets exactly one
 * answer, in flush order, whatever order OpenAI's events come in.
 */
class OpenAiSpeechStreamTest {

    private final ObjectMapper json = new ObjectMapper();
    private final OpenAiSpeechStream speech = stream("hi,en");

    private static OpenAiSpeechStream stream(String languages) {
        return new OpenAiSpeechStream(new OpenAiClient("test-only-key-0000", "https://api.openai.com/v1", "none"),
                "gpt-live-transcribe", languages, 3000);
    }

    /** Records what the link reports. */
    private static final class Heard implements SpeechStream.Heard {
        final List<String> said = new ArrayList<>();
        final List<Boolean> whole = new ArrayList<>();
        final List<String> errors = new ArrayList<>();

        @Override
        public void transcript(String text, boolean whole) {
            said.add(text);
            this.whole.add(whole);
        }

        @Override
        public void error(String message) {
            errors.add(message);
        }
    }

    private String event(Map<String, Object> fields) throws Exception {
        return json.writeValueAsString(fields);
    }

    private String delta(String item, String text) throws Exception {
        return event(Map.of("type", "conversation.item.input_audio_transcription.delta", "item_id", item,
                "content_index", 0, "delta", text));
    }

    private String committed(String item) throws Exception {
        return event(Map.of("type", "input_audio_buffer.committed", "item_id", item, "event_id", "evt_" + item));
    }

    private String completed(String item, String text) throws Exception {
        return event(Map.of("type", "conversation.item.input_audio_transcription.completed", "item_id", item,
                "content_index", 0, "transcript", text));
    }

    private String refused(String eventId) throws Exception {
        return event(Map.of("type", "error", "event_id", "evt_err", "error", Map.of(
                "type", "invalid_request_error", "code", "input_audio_buffer_commit_empty",
                "message", "Error committing input audio buffer: buffer too small.", "event_id", eventId)));
    }

    private static String browserAudio(short[] samples, int rate) {
        byte[] bytes = new byte[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            bytes[2 * i] = (byte) samples[i];
            bytes[2 * i + 1] = (byte) (samples[i] >> 8);
        }
        return "{\"audio\":{\"data\":\"" + Base64.getEncoder().encodeToString(bytes)
                + "\",\"sample_rate\":" + rate + ",\"encoding\":\"audio/wav\"}}";
    }

    private short[] appended(String message) throws Exception {
        JsonNode m = json.readTree(message);
        assertThat(m.path("type").asString()).isEqualTo("input_audio_buffer.append");
        byte[] bytes = Base64.getDecoder().decode(m.path("audio").asString());
        short[] out = new short[bytes.length / 2];
        for (int i = 0; i < out.length; i++) out[i] = (short) ((bytes[2 * i] & 0xff) | (bytes[2 * i + 1] << 8));
        return out;
    }

    @Test
    void connectsToTheRealtimeTranscriptionSocketWithTheKey() {
        assertThat(speech.name()).isEqualTo("OpenAI");
        assertThat(speech.configured()).isTrue();
        assertThat(speech.url()).hasToString("wss://api.openai.com/v1/realtime?intent=transcription");
        assertThat(speech.headers()).containsExactly(Map.entry("Authorization", "Bearer test-only-key-0000"));
        assertThat(speech.answerWaitMs(false)).isEqualTo(3000);
        assertThat(speech.answerWaitMs(true)).isEqualTo(3000);
        assertThat(new OpenAiSpeechStream(new OpenAiClient("", "", ""), "m", "", 3000).configured()).isFalse();
    }

    @Test
    void theSessionIsTranscriptionOnly_24kHzPcm_hinglishInRomanLetters_noTurnDetection() throws Exception {
        List<String> opening = speech.open().opening();
        assertThat(opening).hasSize(1);
        JsonNode m = json.readTree(opening.get(0));
        assertThat(m.path("type").asString()).isEqualTo("session.update");
        JsonNode session = m.path("session");
        assertThat(session.path("type").asString()).isEqualTo("transcription");
        JsonNode input = session.path("audio").path("input");
        assertThat(input.path("format").path("type").asString()).isEqualTo("audio/pcm");
        assertThat(input.path("format").path("rate").asInt()).isEqualTo(24000);
        assertThat(input.path("transcription").path("model").asString()).isEqualTo("gpt-live-transcribe");
        assertThat(input.path("transcription").path("prompt").asString()).isEqualTo(OpenAiClient.TRANSCRIBE_PROMPT);
        assertThat(input.path("transcription").path("languages")).hasSize(2);
        assertThat(input.path("transcription").path("languages").path(0).asString()).isEqualTo("hi");
        assertThat(input.path("transcription").path("languages").path(1).asString()).isEqualTo("en");
        assertThat(input.path("transcription").has("language")).as("never the singular field").isFalse();
        assertThat(input.has("turn_detection")).isTrue();
        assertThat(input.path("turn_detection").isNull()).as("the browser's flushes end turns").isTrue();

        JsonNode detected = json.readTree(stream("").open().opening().get(0));
        assertThat(detected.path("session").path("audio").path("input").path("transcription").has("languages")).isFalse();
    }

    @Test
    void audioIsResampledTo24kHz_withoutAJumpBetweenChunks() throws Exception {
        SpeechStream.Link link = speech.open();
        // A ramp of 3 per sample at 16 kHz is a ramp of 2 per sample at 24 kHz.
        short[] first = new short[4096], second = new short[4096];
        for (int i = 0; i < 4096; i++) {
            first[i] = (short) (3 * i);
            second[i] = (short) (3 * (4096 + i));
        }
        short[] a = appended(link.audio(browserAudio(first, 16000)));
        short[] b = appended(link.audio(browserAudio(second, 16000)));

        assertThat(a.length + b.length).isBetween(12286, 12290); // 1.5 x 8192
        for (int k = 0; k < a.length; k++) assertThat(a[k]).as("sample %d", k).isEqualTo((short) (2 * k));
        for (int k = 0; k < b.length; k++) assertThat(b[k]).as("sample %d after the join", a.length + k).isEqualTo((short) (2 * (a.length + k)));
    }

    @Test
    void audioAlreadyAt24kHzGoesThrough_andUnreadableAudioIsDropped() throws Exception {
        SpeechStream.Link link = speech.open();
        short[] samples = {1, -2, 300, -32768, 32767};
        assertThat(appended(link.audio(browserAudio(samples, 24000)))).containsExactly(samples);
        assertThat(link.audio("{\"audio\":{\"data\":\"\",\"sample_rate\":16000}}")).isNull();
        assertThat(link.audio("{\"audio\":{\"data\":\"***not base64***\",\"sample_rate\":16000}}")).isNull();
        assertThat(link.audio("not json")).isNull();
    }

    @Test
    void aFlushIsACommit_andItsTranscriptAnswersIt_inPlaceOfTheInterimText() throws Exception {
        SpeechStream.Link link = speech.open();
        Heard h = new Heard();

        link.receive(delta("item_1", "do kilo"), h);
        link.receive(delta("item_1", " ata"), h);
        assertThat(h.said).containsExactly("do kilo", "do kilo ata");

        JsonNode commit = json.readTree(link.flush());
        assertThat(commit.path("type").asString()).isEqualTo("input_audio_buffer.commit");
        assertThat(commit.path("event_id").asString()).isEqualTo("flush-1");

        link.receive(delta("item_1", " aur"), h);              // more of the committed audio
        link.receive(committed("item_1"), h);
        link.receive(delta("item_2", "ek"), h);                // the next utterance, while item_1 is awaited
        assertThat(h.said).as("nothing that could be taken for the answer").hasSize(2);

        link.receive(completed("item_1", "do kilo aata aur ek maggi"), h);
        assertThat(h.said).containsExactly("do kilo", "do kilo ata", "do kilo aata aur ek maggi", "ek");
        assertThat(h.whole).containsOnly(true);
        assertThat(h.errors).isEmpty();
    }

    @Test
    void answersGoOutInFlushOrder_whateverOrderTheyComeIn() throws Exception {
        SpeechStream.Link link = speech.open();
        Heard h = new Heard();
        link.flush();
        link.flush();
        link.receive(committed("a"), h);
        link.receive(committed("b"), h);
        link.receive(completed("b", "paanch parle-g"), h);
        assertThat(h.said).isEmpty();
        link.receive(completed("a", "do kilo aata"), h);
        assertThat(h.said).containsExactly("do kilo aata", "paanch parle-g");
    }

    @Test
    void aTranscriptBeforeItsCommitIsAcknowledgedIsKept() throws Exception {
        SpeechStream.Link link = speech.open();
        Heard h = new Heard();
        link.flush();
        link.receive(completed("a", "ek maggi"), h);
        assertThat(h.said).isEmpty();
        link.receive(committed("a"), h);
        assertThat(h.said).containsExactly("ek maggi");
    }

    @Test
    void aRefusedCommitIsAnsweredEmpty_inTurn() throws Exception {
        SpeechStream.Link link = speech.open();
        Heard h = new Heard();
        link.flush();                                          // flush-1: audio
        String second = json.readTree(link.flush()).path("event_id").asString();
        assertThat(second).isEqualTo("flush-2");               // nothing new since flush-1
        link.receive(committed("a"), h);
        link.receive(refused(second), h);
        assertThat(h.said).as("flush-1's answer comes first").isEmpty();
        link.receive(completed("a", "teen sau bees"), h);
        assertThat(h.said).containsExactly("teen sau bees", "");
        assertThat(h.errors).isEmpty();
    }

    @Test
    void aFailedTranscriptionIsAnsweredEmpty() throws Exception {
        SpeechStream.Link link = speech.open();
        Heard h = new Heard();
        link.flush();
        link.receive(committed("a"), h);
        link.receive(event(Map.of("type", "conversation.item.input_audio_transcription.failed", "item_id", "a",
                "content_index", 0, "error", Map.of("type", "transcription_error", "code", "audio_unintelligible"))), h);
        assertThat(h.said).containsExactly("");
    }

    @Test
    void otherErrorsAreReported_andOtherEventsIgnored() throws Exception {
        SpeechStream.Link link = speech.open();
        Heard h = new Heard();
        link.receive(event(Map.of("type", "error", "error", Map.of("type", "invalid_request_error",
                "code", "invalid_value", "message", "Invalid value for languages"))), h);
        link.receive(event(Map.of("type", "session.updated", "session", Map.of())), h);
        link.receive("not json", h);
        assertThat(h.errors).containsExactly("Invalid value for languages");
        assertThat(h.said).isEmpty();
    }

    @Test
    void aFlushThatWasNeverSentIsNotWaitedFor() throws Exception {
        SpeechStream.Link link = speech.open();
        Heard h = new Heard();
        link.flush();
        link.flushUnsent();
        link.receive(delta("a", "ek"), h);
        assertThat(h.said).containsExactly("ek");
    }

    @Test
    void eachSocketHasItsOwnLink() {
        assertThat(speech.open()).isNotSameAs(speech.open());
    }
}
