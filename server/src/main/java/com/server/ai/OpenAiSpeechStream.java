package com.server.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.server.handler.VoiceStreamHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI's Realtime API as the live speech-to-text: a transcription session with no turn
 * detection, so the browser's flushes decide where utterances end.
 * <ul>
 *   <li>Audio: the browser's 16 kHz 16-bit PCM is resampled to the 24 kHz the session takes and
 *       appended ({@code input_audio_buffer.append}).</li>
 *   <li>Flush: the buffer is committed ({@code input_audio_buffer.commit}); the commit's
 *       {@code ...transcription.completed} transcript is the flush's answer, and replaces the
 *       interim text (it is all of the utterance). Answers go out in commit order, matched by item
 *       (completions of different commits can come out of order). A commit OpenAI refuses (nothing
 *       new heard since the last) or fails to transcribe is answered by an empty transcript, so
 *       every flush still gets exactly one answer, in turn.</li>
 *   <li>Interim: {@code ...transcription.delta} text of the audio not yet committed goes out as
 *       the utterance so far, only while no answer is awaited (else it could be taken for one).</li>
 * </ul>
 */
@Component
@ConditionalOnAiProvider(value = AiProvider.OPENAI, job = AiJob.VOICE)
@Slf4j
public class OpenAiSpeechStream implements SpeechStream {

    /** The rate the session is set to take: OpenAI's documented PCM rate. */
    static final int RATE = 24000;
    /**
     * The microphone rates taken: 8 to 48 kHz, as real ones run. A frame naming another is dropped:
     * resampling 1 Hz to 24 kHz would make 24,000 samples of each one (a 64 KB message, about 1 GB).
     */
    public static final int MIN_RATE = 8000;
    public static final int MAX_RATE = 48000;

    private final OpenAiClient openAi;
    private final String model;
    private final List<String> languages;
    private final long answerWaitMs;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OpenAiSpeechStream(OpenAiClient openAi,
                              @Value("${openai.transcribe.model}") String model,
                              @Value("${openai.transcribe.languages:hi,en}") String languages,
                              @Value("${openai.transcribe.answer-wait-ms:3000}") long answerWaitMs) {
        this.openAi = openAi;
        this.model = model;
        this.languages = OpenAiClient.list(languages);
        this.answerWaitMs = answerWaitMs;
    }

    @Override
    public String name() {
        return "OpenAI";
    }

    @Override
    public boolean configured() {
        return openAi.configured();
    }

    @Override
    public URI url() {
        return openAi.realtimeUrl();
    }

    @Override
    public Map<String, String> headers() {
        return openAi.authorization();
    }

    /**
     * Nothing of the utterance is final before its commit is transcribed, whether or not interim
     * text came: the same wait either way.
     */
    @Override
    public long answerWaitMs(boolean heard) {
        return answerWaitMs;
    }

    /** Yes: every commit is answered by its transcript, or an empty one when refused or failed (see OpenAiLink). */
    @Override
    public boolean answersEveryFlush() {
        return true;
    }

    @Override
    public Link open() {
        return new OpenAiLink(sessionUpdate(), objectMapper);
    }

    /** The session: transcription only, 24 kHz PCM, this model, Hinglish in Roman letters, flushes end turns. */
    String sessionUpdate() {
        ObjectNode msg = objectMapper.createObjectNode().put("type", "session.update");
        ObjectNode session = msg.putObject("session").put("type", "transcription");
        ObjectNode input = session.putObject("audio").putObject("input");
        input.putObject("format").put("type", "audio/pcm").put("rate", RATE);
        ObjectNode transcription = input.putObject("transcription")
                .put("model", model)
                .put("prompt", OpenAiClient.TRANSCRIBE_PROMPT);
        if (!languages.isEmpty()) {
            ArrayNode codes = transcription.putArray("languages");
            languages.forEach(codes::add);
        }
        input.putNull("turn_detection");
        return msg.toString();
    }

    /** One socket's link. Its state is guarded by itself; {@code heard} is told outside that lock. */
    static final class OpenAiLink implements Link {

        /** The event id of every commit starts with this, so a refusal can be told apart. */
        static final String COMMIT_ID = "flush-";
        /** Transcripts of items not (yet) known as committed, kept at most. */
        private static final int MAX_EARLY = 32;

        private final String sessionUpdate;
        private final ObjectMapper objectMapper;
        private final Resampler resampler = new Resampler(RATE);

        private int commits;
        /** Commits sent whose acknowledgement (committed, or refused) hasn't come. */
        private int inFlight;
        /** Committed items waiting for their transcript, in commit order. */
        private final Deque<Answer> answers = new ArrayDeque<>();
        /** Transcripts that came before their item's commit was acknowledged. */
        private final Map<String, String> early = new HashMap<>();
        /** Interim text of the audio not yet committed, and its item. */
        private final StringBuilder running = new StringBuilder();
        private String runningItem;

        private static final class Answer {
            final String item;
            String text;
            boolean done;

            Answer(String item) {
                this.item = item;
            }
        }

        /** One thing to tell {@code heard}. */
        private record Said(String text, boolean error) {}

        OpenAiLink(String sessionUpdate, ObjectMapper objectMapper) {
            this.sessionUpdate = sessionUpdate;
            this.objectMapper = objectMapper;
        }

        @Override
        public List<String> opening() {
            return List.of(sessionUpdate);
        }

        @Override
        public synchronized String audio(String browserMessage) {
            try {
                JsonNode audio = objectMapper.readTree(browserMessage).path("audio");
                String data = audio.path("data").asString("");
                int rate = audio.path("sample_rate").asInt(16000);
                // An absurd rate, or more than one socket message can hold: dropped before anything is made of it.
                if (data.isEmpty() || rate < MIN_RATE || rate > MAX_RATE
                        || data.length() > VoiceStreamHandler.MAX_MESSAGE_CHARS) {
                    return null;
                }
                byte[] pcm = resampler.resample(Base64.getDecoder().decode(data), rate);
                if (pcm.length == 0) return null;
                return objectMapper.createObjectNode()
                        .put("type", "input_audio_buffer.append")
                        .put("audio", Base64.getEncoder().encodeToString(pcm))
                        .toString();
            } catch (Exception e) {
                log.warn("[VoiceWS/OpenAI] Unreadable audio from the browser: {}", e.getMessage());
                return null;
            }
        }

        @Override
        public synchronized String flush() {
            inFlight++;
            return objectMapper.createObjectNode()
                    .put("type", "input_audio_buffer.commit")
                    .put("event_id", COMMIT_ID + (++commits))
                    .toString();
        }

        @Override
        public synchronized void flushUnsent() {
            if (inFlight > 0) inFlight--;
        }

        @Override
        public void receive(String message, Heard heard) {
            List<Said> out = new ArrayList<>();
            synchronized (this) {
                try {
                    read(message, out);
                } catch (Exception e) {
                    log.error("[VoiceWS/OpenAI] Error parsing message: {}", e.getMessage());
                }
            }
            for (Said s : out) {
                try {
                    if (s.error()) heard.error(s.text());
                    else heard.transcript(s.text(), true);
                } catch (Exception e) {
                    log.error("[VoiceWS/OpenAI] Error handling a transcript: {}", e.getMessage());
                }
            }
        }

        private void read(String message, List<Said> out) throws Exception {
            JsonNode json = objectMapper.readTree(message);
            String type = json.path("type").asString("");
            String item = json.path("item_id").asString("");
            boolean interim = false;
            switch (type) {
                case "input_audio_buffer.committed" -> {
                    if (inFlight > 0) inFlight--;
                    Answer a = new Answer(item);
                    String text = early.remove(item);
                    if (text != null) {
                        a.text = text;
                        a.done = true;
                    }
                    answers.addLast(a);
                    // What was heard so far belongs to that item now: the next words start afresh.
                    running.setLength(0);
                    runningItem = null;
                }
                case "conversation.item.input_audio_transcription.delta" -> {
                    if (awaited(item)) return; // more of a committed item: its completed transcript has it all
                    if (runningItem != null && !runningItem.equals(item)) running.setLength(0);
                    runningItem = item;
                    running.append(json.path("delta").asString(""));
                    interim = true;
                }
                case "conversation.item.input_audio_transcription.completed" -> {
                    String text = json.path("transcript").asString("");
                    log.info("[VoiceWS/OpenAI] Transcript of {}: {} chars", item, text.length()); // never the words
                    answer(item, text);
                }
                case "conversation.item.input_audio_transcription.failed" -> {
                    log.warn("[VoiceWS/OpenAI] Transcription of {} failed: {}", item,
                            json.path("error").path("code").asString(json.path("error").path("type").asString("")));
                    answer(item, "");
                }
                case "error" -> {
                    JsonNode error = json.path("error");
                    String code = error.path("code").asString("");
                    if (error.path("event_id").asString("").startsWith(COMMIT_ID)
                            || "input_audio_buffer_commit_empty".equals(code)) {
                        // A refused commit (most often nothing new was heard): its flush is answered, empty, in turn.
                        log.info("[VoiceWS/OpenAI] Commit refused ({}): answered empty", code);
                        if (inFlight > 0) inFlight--;
                        Answer a = new Answer(null);
                        a.text = "";
                        a.done = true;
                        answers.addLast(a);
                    } else {
                        String errMsg = error.path("message").asString("Unknown OpenAI error");
                        log.error("[VoiceWS/OpenAI] Error from OpenAI ({}): {}", code, errMsg);
                        out.add(new Said(errMsg, true));
                    }
                }
                default -> log.debug("[VoiceWS/OpenAI] {}", type);
            }

            // Answers go out in commit order; then, if nothing more is awaited, what is being said now.
            boolean answered = false;
            while (!answers.isEmpty() && answers.peekFirst().done) {
                out.add(new Said(answers.pollFirst().text, false));
                answered = true;
            }
            if ((interim || answered) && answers.isEmpty() && inFlight == 0 && !running.isEmpty()) {
                out.add(new Said(running.toString(), false));
            }
        }

        private boolean awaited(String item) {
            if (item.isEmpty()) return false;
            for (Answer a : answers) if (item.equals(a.item)) return true;
            return false;
        }

        private void answer(String item, String text) {
            for (Answer a : answers) {
                if (!a.done && item.equals(a.item)) {
                    a.text = text;
                    a.done = true;
                    return;
                }
            }
            if (early.size() >= MAX_EARLY) early.clear();
            early.put(item, text);
        }
    }

    /**
     * 16-bit little-endian mono PCM to another rate by linear interpolation, keeping its place
     * between chunks so the joins don't click. A chunk already at the target rate goes through.
     */
    static final class Resampler {

        private final int outRate;
        private int inRate;
        /** Where the next output sample falls, in input samples, counted from the previous chunk's last one. */
        private double pos;
        private short last;
        private boolean primed;

        Resampler(int outRate) {
            this.outRate = outRate;
        }

        byte[] resample(byte[] pcm, int rate) {
            int n = pcm.length / 2;
            // At most MAX_RATE / MIN_RATE times the samples either way: anything else isn't resampled.
            if (n == 0 || rate > 0 && (rate < MIN_RATE || rate > MAX_RATE)) return new byte[0];
            if (rate <= 0 || rate == outRate) {
                primed = false;
                return pcm.length % 2 == 0 ? pcm : java.util.Arrays.copyOf(pcm, n * 2);
            }
            if (rate != inRate) {
                inRate = rate;
                primed = false;
            }
            short[] in = new short[n];
            for (int i = 0; i < n; i++) in[i] = (short) ((pcm[2 * i] & 0xff) | (pcm[2 * i + 1] << 8));

            double step = (double) rate / outRate;
            // Sample k of the joined signal: k = 0 is the previous chunk's last, 1..n this chunk's.
            double t = primed ? pos : 1.0;
            short[] out = new short[(int) Math.ceil((n + 1) / step) + 1];
            int count = 0;
            while (t <= n) {
                int i = (int) t;
                double frac = t - i;
                double a = i == 0 ? last : in[i - 1];
                double b = i < n ? in[i] : a;
                long v = Math.round(a + (b - a) * frac);
                out[count++] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, v));
                t += step;
            }
            pos = t - n;
            last = in[n - 1];
            primed = true;

            byte[] bytes = new byte[count * 2];
            for (int i = 0; i < count; i++) {
                bytes[2 * i] = (byte) out[i];
                bytes[2 * i + 1] = (byte) (out[i] >> 8);
            }
            return bytes;
        }
    }
}
