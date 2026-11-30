package com.server.controller;

import com.server.service.WhatsAppWebhookService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * WhatsApp's webhook for every firm's number. Public (no sign-in, no firm: under /api/v1/public,
 * SecurityConfig), so it's trusted only through Meta's signature: the raw body is read as bytes and
 * checked before anything in it is used; a bad signature is 400. Meta sends again until it gets 200.
 */
@RestController
@RequestMapping("/api/v1/public/whatsapp")
@RequiredArgsConstructor
public class WhatsAppWebhookController {

    private final WhatsAppWebhookService webhooks;

    /** Meta's verification: {@code hub.challenge} back when {@code hub.verify_token} matches. */
    @GetMapping(value = "/webhook", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> verify(@RequestParam(value = "hub.mode", required = false) String mode,
                                         @RequestParam(value = "hub.verify_token", required = false) String token,
                                         @RequestParam(value = "hub.challenge", required = false) String challenge) {
        return ResponseEntity.ok(webhooks.challenge(mode, token, challenge));
    }

    @PostMapping("/webhook")
    public ResponseEntity<Map<String, String>> webhook(@RequestBody(required = false) byte[] body,
                                                       @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature) {
        WhatsAppWebhookService.Outcome outcome = webhooks.handle(body != null ? body : new byte[0], signature);
        // Part of it couldn't be handled yet: Meta sends the batch again, and what was handled is skipped then.
        return ResponseEntity.status(outcome.retry() ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.OK)
                .body(Map.of("status", outcome.summary()));
    }
}
