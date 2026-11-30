package com.server.service;

import com.server.exception.BadRequestException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Security checklist 31 Oct 2026, item 11 (debug off): the two small leaks. A PDF that can't be read
 * answers in fixed words (PDFBox's own go to the log only), and a refused voice-parser call logs the
 * provider's status and the answer's size, never the answer (it can echo the transcript). Plain unit
 * tests: no server, no database.
 */
@ExtendWith(OutputCaptureExtension.class)
class ErrorLeaksTest {

    @Test
    void anUnreadablePdf_isRefusedInFixedWords_andTheLibrarysWordsStayInTheLog(CapturedOutput output) {
        MockMultipartFile notAPdf = new MockMultipartFile("file", "list.pdf", "application/pdf",
                "%PDF-1.7 this is not really a PDF".getBytes(StandardCharsets.US_ASCII));
        assertThatThrownBy(() -> PdfImportText.lines(notAPdf))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(PdfImportText.UNREADABLE);
        assertThat(output.getOut() + output.getErr()).contains("[Import] A PDF couldn't be read");
    }

    @Test
    void aRefusedVoiceParse_logsTheStatusAndSize_neverTheAnswer(CapturedOutput output) throws Exception {
        String echoed = "{\"error\":\"bad input: Sharma Kirana ko 6000 ka maal\"}";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = echoed.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            SarvamLlmParserService parser = new SarvamLlmParserService(null);
            ReflectionTestUtils.setField(parser, "apiKey", "test-key");
            ReflectionTestUtils.setField(parser, "apiUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/");
            ReflectionTestUtils.setField(parser, "model", "m");
            ReflectionTestUtils.setField(parser, "maxTokens", 16);
            ReflectionTestUtils.setField(parser, "systemPrompt", "");

            assertThatThrownBy(() -> parser.parse("Sharma Kirana ko 6000 ka maal"))
                    .hasMessage("Sarvam LLM API returned 500");
        } finally {
            server.stop(0);
        }
        String log = output.getOut() + output.getErr();
        assertThat(log).contains("[Sarvam-LLM] API error 500 (" + echoed.length() + " chars)");
        assertThat(log).doesNotContain("Sharma Kirana");
    }
}
