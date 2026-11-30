package com.server.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * S-H5 and S-H7 (security review, 30 Oct 2026): nobody can send a body big enough to cost the
 * server much memory, signed in or not, and the webhooks still get theirs byte for byte.
 * <ul>
 *   <li>sign-in and the public routes: 64 KB, and no files;</li>
 *   <li>the webhooks: 3 MB;</li>
 *   <li>any other JSON: 1 MB;</li>
 *   <li>a body with no length (chunked) is counted as it's read;</li>
 *   <li>JSON nested 200 deep is refused as unreadable;</li>
 *   <li>a form of more parts than Tomcat allows is refused, never a 500.</li>
 * </ul>
 * The real server (a random port) answers the chunked and multipart cases, as Tomcat reads those
 * itself; MockMvc the rest.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RequestLimitsTest {

    @Autowired private MockMvc mvc;
    @LocalServerPort private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    /** A JSON object about {@code bytes} long: one long text field. */
    private static String jsonOf(int bytes) {
        return "{\"email\":\"a@b.co\",\"password\":\"x\",\"pad\":\"" + "a".repeat(bytes) + "\"}";
    }

    private static String error(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void aSignInBodyOver64KB_isRefusedBeforeItIsRead() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(jsonOf(70 * 1024))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(413);
        assertThat(error(r)).contains("The request is too large.");
    }

    @Test
    void aSmallSignInBody_stillReachesSignIn() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(jsonOf(1024))).andReturn();
        assertThat(r.getResponse().getStatus()).as("a wrong password, not a size refusal").isEqualTo(400);
        assertThat(error(r)).contains("Invalid email or password");
    }

    @Test
    void filesOnPublicRoutes_areRefused() throws Exception {
        MvcResult r = mvc.perform(multipart("/api/v1/public/access-requests")
                .file(new MockMultipartFile("file", "a.txt", "text/plain", new byte[10]))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(415);
    }

    @Test
    void aJsonBodyOver1MB_isRefused_evenBeforeSignIn() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/bills").contentType(MediaType.APPLICATION_JSON)
                .content(jsonOf(1024 * 1024 + 1))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(413);
    }

    @Test
    void jsonNested200Deep_isRefusedAsUnreadable() throws Exception {
        String deep = "[".repeat(200) + "]".repeat(200);
        MvcResult r = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"a@b.co\",\"password\":\"x\",\"pad\":" + deep + "}")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(error(r)).contains("couldn't be read");
    }

    @Test
    void aFormOfTooManyParts_isRefused_notA500() throws Exception {
        HttpResponse<String> fits = sendForm(20);
        assertThat(fits.statusCode()).as("read, then no such page").isEqualTo(404);
        HttpResponse<String> tooMany = sendForm(21);
        assertThat(tooMany.statusCode()).as(tooMany.body()).isEqualTo(413);
    }

    /** A form of {@code parts} small fields, to a path anyone reaches the dispatcher on (/ws/**), which reads a form on any route. */
    private HttpResponse<String> sendForm(int parts) throws Exception {
        String boundary = "munim-test-boundary";
        StringBuilder form = new StringBuilder();
        for (int i = 0; i < parts; i++) {
            form.append("--").append(boundary).append("\r\n")
                .append("Content-Disposition: form-data; name=\"f").append(i).append("\"\r\n\r\nx\r\n");
        }
        form.append("--").append(boundary).append("--\r\n");
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ws/limits-test"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
