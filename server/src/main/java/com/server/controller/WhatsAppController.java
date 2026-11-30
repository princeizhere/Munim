package com.server.controller;

import com.server.dto.whatsapp.ConnectRequest;
import com.server.dto.whatsapp.WhatsAppView;
import com.server.security.UserPrincipal;
import com.server.service.WhatsAppConnectService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Settings → WhatsApp: the selected firm's own WhatsApp number. The Owner only (the OWNER role and
 * SETTINGS_MANAGE, SecurityConfig), like the rest of Settings; a Plan Expired firm is blocked.
 */
@RestController
@RequestMapping("/api/v1/whatsapp")
@RequiredArgsConstructor
public class WhatsAppController {

    private final WhatsAppConnectService service;

    /** The firm's number and what's set up. {@code check=true} reads the number's and the template's status from Meta first. */
    @GetMapping
    public ResponseEntity<WhatsAppView> get(@AuthenticationPrincipal UserPrincipal principal,
                                            @RequestParam(defaultValue = "false") boolean check) {
        return ResponseEntity.ok(service.view(principal.getShopId(), check));
    }

    /** After Meta's Embedded Signup popup: connects the firm's own number. */
    @PostMapping("/connect")
    public ResponseEntity<WhatsAppView> connect(@AuthenticationPrincipal UserPrincipal principal,
                                                @Valid @RequestBody ConnectRequest request) {
        return ResponseEntity.ok(service.connect(principal.getShopId(), principal.getUserId(), request));
    }

    /** Test mode: Meta's test number for this firm, when no other firm uses it. */
    @PostMapping("/connect-test")
    public ResponseEntity<WhatsAppView> connectTest(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(service.connectTest(principal.getShopId()));
    }

    @DeleteMapping("/connection")
    public ResponseEntity<WhatsAppView> disconnect(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(service.disconnect(principal.getShopId()));
    }

    /** {@code {"autoSend": true|false}}: send each bill when it's saved, to its customer's mobile (unless they replied STOP). */
    @PutMapping("/settings")
    public ResponseEntity<WhatsAppView> settings(@AuthenticationPrincipal UserPrincipal principal,
                                                 @RequestBody Map<String, Object> body) {
        if (!(body.get("autoSend") instanceof Boolean on)) {
            throw new com.server.exception.BadRequestException("autoSend must be true or false");
        }
        return ResponseEntity.ok(service.setAutoSend(principal.getShopId(), on));
    }

    /** Asks Meta for the bill template (and the QR code) again. */
    @PostMapping("/template")
    public ResponseEntity<WhatsAppView> template(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(service.retryTemplate(principal.getShopId()));
    }
}
