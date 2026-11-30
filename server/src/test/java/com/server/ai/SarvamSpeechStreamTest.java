package com.server.ai;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Sarvam's live speech-to-text is as it was before the provider switch: address, key header, messages, waits. */
class SarvamSpeechStreamTest {

    private static SarvamSpeechStream stream(String key) {
        SarvamSpeechStream s = new SarvamSpeechStream();
        ReflectionTestUtils.setField(s, "apiKey", key);
        // The model comes from the config file in the app (sarvam.stt.model): set as it is there.
        ReflectionTestUtils.setField(s, "model", "saaras:v3");
        return s;
    }

    @Test
    void sameAddressKeyHeaderAndMessagesAsBefore() {
        SarvamSpeechStream speech = stream("sarvam-test-key-0000");
        assertThat(speech.name()).isEqualTo("Sarvam");
        assertThat(speech.configured()).isTrue();
        assertThat(stream("").configured()).isFalse();
        assertThat(stream(null).configured()).isFalse();
        assertThat(speech.url()).hasToString("wss://api.sarvam.ai/speech-to-text/ws?language-code=hi-IN"
                + "&model=saaras:v3&mode=translit&sample_rate=16000&input_audio_codec=pcm_s16le&flush_signal=true"
                + "&vad_signals=true");
        assertThat(speech.headers()).isEqualTo(Map.of("Api-Subscription-Key", "sarvam-test-key-0000"));

        SpeechStream.Link link = speech.open();
        String audio = "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}";
        assertThat(link.opening()).isEmpty();
        assertThat(link.audio(audio)).isSameAs(audio);
        assertThat(link.flush()).isEqualTo("{\"type\":\"flush\"}");
        assertThat(speech.answerWaitMs(false)).isEqualTo(2000);
        assertThat(speech.answerWaitMs(true)).isEqualTo(600);
    }

    @Test
    void readsTranscriptsAndErrorsAsBefore() {
        List<String> said = new ArrayList<>();
        List<Boolean> whole = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        SpeechStream.Heard heard = new SpeechStream.Heard() {
            @Override
            public void transcript(String text, boolean w) {
                said.add(text);
                whole.add(w);
            }

            @Override
            public void error(String message) {
                errors.add(message);
            }
        };
        SpeechStream.Link link = stream("k").open();

        link.receive("{\"type\":\"data\",\"data\":{\"transcript\":\"do kilo aata\"}}", heard);
        link.receive("{\"type\":\"data\",\"data\":{}}", heard);
        link.receive("{\"type\":\"error\",\"data\":{\"message\":\"Rate limit\"}}", heard);
        link.receive("{\"type\":\"error\"}", heard);
        link.receive("{\"type\":\"events\",\"data\":{\"signal_type\":\"START_SPEECH\"}}", heard);
        link.receive("not json", heard);

        assertThat(said).containsExactly("do kilo aata", "");
        assertThat(whole).as("Sarvam sends stretches of speech, added as before").containsOnly(false);
        assertThat(errors).containsExactly("Rate limit", "Unknown Sarvam error");
    }

    /** Speech signalled and not yet transcribed is pending, per socket; its words end that. */
    @Test
    void speechSignals_sayWhetherWordsAreStillToCome() {
        SpeechStream.Heard ignore = new SpeechStream.Heard() {
            @Override public void transcript(String text, boolean whole) { }
            @Override public void error(String message) { }
        };
        SarvamSpeechStream speech = stream("k");
        SpeechStream.Link link = speech.open();
        SpeechStream.Link other = speech.open();
        assertThat(link.speechPending()).as("nothing heard yet").isFalse();

        link.receive("{\"type\":\"events\",\"data\":{\"signal_type\":\"START_SPEECH\"}}", ignore);
        assertThat(link.speechPending()).isTrue();
        assertThat(other.speechPending()).as("another socket's").isFalse();
        link.receive("{\"type\":\"events\",\"data\":{\"signal_type\":\"END_SPEECH\"}}", ignore);
        assertThat(link.speechPending()).as("ended, its words not here yet").isTrue();
        link.receive("{\"type\":\"data\",\"data\":{\"transcript\":\"do maggi\"}}", ignore);
        assertThat(link.speechPending()).isFalse();
    }
}
