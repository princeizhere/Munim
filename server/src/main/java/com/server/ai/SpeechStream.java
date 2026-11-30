package com.server.ai;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * Live speech-to-text for voice billing: the service VoiceStreamHandler relays the microphone to,
 * over a WebSocket. The handler keeps the utterances and their order; this says where to connect,
 * how to put the browser's audio and flushes to the service, and how to read what it sends back.
 * <p>
 * The handler's model: each flush that reaches the service is answered by at most one transcript,
 * in flush order, and that answer is the next transcript after the flush. Transcripts while no
 * flush waits are more of the utterance being spoken. Whether every flush is answered is up to
 * the service ({@link #answersEveryFlush}).
 */
public interface SpeechStream {

    /** The service's name, for logs and messages to the browser ("Sarvam", "OpenAI"). */
    String name();

    /** Whether its key is set; without one, voice billing has no speech service. */
    boolean configured();

    URI url();

    /** Sent with the handshake (the key). */
    Map<String, String> headers();

    /**
     * How long the handler waits, after a flush, for the service's answer to it, before the
     * utterance ends unresolved. {@code heard}: some of the utterance was transcribed already.
     */
    long answerWaitMs(boolean heard);

    /**
     * Whether every flush gets an answer, if only an empty one (OpenAI answers each commit). False
     * when the service sends an utterance's words on its own end of speech, and so sends nothing
     * for a flush that comes after them (Sarvam): the handler then takes an utterance whose words
     * came as whole once its wait runs out, and never holds a place in line for a late answer
     * past the next flush (see VoiceStreamHandler#noAnswer).
     */
    boolean answersEveryFlush();

    /** A new browser socket's link to the service. */
    Link open();

    /**
     * One socket's translation both ways. {@link #audio}, {@link #flush} and {@link #flushUnsent}
     * are called in the order the browser sent its messages; {@link #receive} in the order the
     * service sent its own.
     */
    interface Link {

        /** Sent first, once connected, before any audio. */
        List<String> opening();

        /** The browser's audio message as the service takes it; null when there's nothing to send. */
        String audio(String browserMessage);

        /** The service's own flush message (never the browser's). */
        String flush();

        /** The last {@link #flush} wasn't sent after all: no answer will come for it. */
        void flushUnsent();

        /**
         * Whether the service has heard speech whose words it hasn't sent yet. Only a service that
         * doesn't answer every flush is asked (Sarvam, which says so): a flush made when this is
         * false, with nothing heard, is answered by nothing (see VoiceStreamHandler#noAnswer).
         */
        default boolean speechPending() {
            return true;
        }

        /** Reads one message from the service and tells {@code heard} what was in it. */
        void receive(String message, Heard heard);
    }

    /** What the service said. */
    interface Heard {

        /**
         * A transcript. {@code whole}: it's all of the utterance so far, and replaces what was
         * heard of it (a blank one leaves that as it is); otherwise it's the next stretch of
         * speech, or one that repeats or extends it.
         */
        void transcript(String text, boolean whole);

        void error(String message);
    }
}
