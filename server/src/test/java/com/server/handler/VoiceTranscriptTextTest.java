package com.server.handler;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** How a transcript joins an utterance's text: Sarvam's stretches are added, OpenAI's whole text replaces it. */
class VoiceTranscriptTextTest {

    @Test
    void aWholeTranscriptReplacesWhatWasHeard() {
        StringBuilder text = new StringBuilder("do kilo ata");
        VoiceStreamHandler.takeTranscript(text, " do kilo aata aur ek maggi ", true);
        assertThat(text).hasToString("do kilo aata aur ek maggi");
    }

    @Test
    void aBlankWholeTranscriptKeepsWhatWasHeard() {
        StringBuilder text = new StringBuilder("do kilo aata");
        VoiceStreamHandler.takeTranscript(text, "  ", true);
        assertThat(text).hasToString("do kilo aata");
    }

    @Test
    void sarvamsStretchesAreAddedAsBefore() {
        StringBuilder text = new StringBuilder("do kilo aata");
        VoiceStreamHandler.takeTranscript(text, "ek maggi", false);
        assertThat(text).hasToString("do kilo aata ek maggi");
        VoiceStreamHandler.takeTranscript(text, "ek maggi", false);
        assertThat(text).as("a repeat isn't doubled").hasToString("do kilo aata ek maggi");
    }

    @Test
    void aWholeTranscriptIsKeptToWhatTheParserReads() {
        StringBuilder text = new StringBuilder();
        VoiceStreamHandler.takeTranscript(text, "maggi ".repeat(1000), true);
        assertThat(text.length()).isEqualTo(VoiceStreamHandler.MAX_UTTERANCE_CHARS);
    }
}
